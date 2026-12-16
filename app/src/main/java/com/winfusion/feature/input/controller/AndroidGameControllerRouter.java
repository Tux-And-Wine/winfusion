package com.winfusion.feature.input.controller;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shm.driver.GameControllerDriver;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.ControllerState;
import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.key.StandardButton;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

public class AndroidGameControllerRouter implements InputManager.InputDeviceListener {

    private static final String TAG = "GameControllerRouter";
    public static final int VirtualControllerId = 0;
    public static final int FirstPhysicalControllerId = 1;
    public static final int LastPhysicalControllerId = 3;
    private static final float StickDeadZone = 0.15f;
    private static final float TriggerDeadZone = 0.05f;
    /**
     * 满量程校准的放大上限。
     *
     * <p>手柄满推只到 0.85 以上时，把它拉到 1.0（放大最多约 1.18 倍）是合理的；
     * 再低就不是"留了点余量"，而是摇杆结构/磨损真有问题，硬拉会把噪声和抖动一起放大，
     * 手感反而更差。所以低于这个比例不拉伸。
     * </p>
     */
    private static final float StickCalibrationMaxGain = 1f / 0.85f;
    /**
     * 参与"最大幅度"统计的下限。
     *
     * <p>校准要记录的是"推到底能到多少"，不能把随手的小幅度操作也当成观测。只有超过这个
     * 模长才允许抬高 {@code stickRange}，免得刚开始玩、只轻推了两下就把量程学成 0.3。
     * </p>
     */
    private static final float StickCalibrationMinObservation = 0.5f;
    /** 校准结果写回设置的节流间隔（ms）：每帧都写 SharedPreferences 会把主线程拖住。 */
    private static final long StickCalibrationPersistMs = 1000;
    private static final int MaxRumbleDurationMs = 10000;
    /**
     * 同一强度重复落地的最小间隔（ms）。
     *
     * <p>游戏是每帧调 {@code XInputSetState} 的，而多数帧的值与上一帧完全相同
     * （不震动时恒为 0，持续震动时恒为同一强度）。每帧都翻译成一次
     * {@code vibrate()} / {@code cancel()} 就是每帧一次跨进程调用，跑的还都是
     * system_server 的振动服务与 haptics HAL：整机（包括容器里的游戏）都会被
     * 它拖慢，而症状看起来像"游戏变卡"，与图形完全无关。所以相同的值要合并，
     * 只有真的变了才下发；持续震动按这个间隔续一次，保证不比 one-shot 的时长
     * 先断。
     * </p>
     */
    private static final long RumbleReapplyMs = 200;
    /** 续发时在 {@link #RumbleReapplyMs} 之外多留的余量，保证两次之间不断。 */
    private static final long RumbleSlackMs = 50;
    private static final int ButtonA = 0;
    private static final int ButtonB = 1;
    private static final int ButtonX = 2;
    private static final int ButtonY = 3;
    private static final int ButtonL1 = 4;
    private static final int ButtonR1 = 5;
    private static final int ButtonSelect = 6;
    private static final int ButtonStart = 7;
    private static final int ButtonL3 = 8;
    private static final int ButtonR3 = 9;
    private static final int ButtonL2 = 10;
    private static final int ButtonR2 = 11;

    private final InputManager inputManager;
    /**
     * 手机自己的振动器，给虚拟手柄（{@link #VirtualControllerId}）用。
     * <p>
     * 虚拟手柄没有实体设备（它就是一个槽位），所以它的震动只能震手机；
     * 物理手柄走各自 {@code device.getVibrator()}。之前这张表里查不到 slot 0，
     * 于是容器里 {@code XInputSetState} 写进来的震动被静默丢掉——手柄永远不震。
     */
    @Nullable
    private final Vibrator deviceVibrator;
    private final Handler inputHandler = new Handler(Looper.getMainLooper());
    private final Object stateLock = new Object();
    private final Map<Integer, PhysicalController> byDeviceId = new HashMap<>();
    private final Map<Integer, PhysicalController> byControllerId = new HashMap<>();
    private final Snapshot virtualState = new Snapshot();
    /** 每个振动器上一次落地的震动状态，见 {@link #RumbleReapplyMs}。 */
    private final IdentityHashMap<Vibrator, RumbleState> rumbleStates = new IdentityHashMap<>();
    private GameControllerDriver driver;
    private boolean started;
    /**
     * 是否启用摇杆满量程校准（对应设置项 {@code ContainerInputStickCalibration}）。
     *
     * <p>只在构造时从设置读一次：路由随 {@code Launcher} 一起建，所以改完设置下次进入容器
     * 就生效，不必（也不该）每帧去翻配置。
     * </p>
     */
    private boolean stickCalibration;
    /**
     * 观测到的摇杆最大模长（1.0 = 无需拉伸）。
     *
     * <p>由 {@link #observeStickRange(float)} 在学习过程中抬高，并在节流后写回设置，
     * 所以下一轮容器启动时直接沿用，不用重新学一遍。
     * </p>
     *
     * <p>左右摇杆共用这一份：同一只手柄的两个摇杆通常来自同一批电位器，量程接近；共用还能
     * 保证两只摇杆的放大倍数一致，不会出现"左边灵敏右边钝"。代价是某一侧先推满时另一侧
     * 也按这个倍数放大，最多放大到 {@link #StickCalibrationMaxGain} 并在满量程处饱和。
     * </p>
     */
    private float stickRange = 1f;
    /** 上一次把 {@link #stickRange} 写回设置的时间，用于节流。 */
    private long stickRangePersistedAt;
    /** 校准结果写回设置的出口，为空时只学不存（例如没有容器设置的场合）。 */
    @Nullable
    private final SettingWrapper settings;
    /**
     * 把设置落盘的回调。
     *
     * <p>{@link SettingWrapper} 只改内存里的 {@code Config}，写文件要由容器自己做
     * （{@code Container.saveConfig()}）。少了这一步，学到的量程活不过这一次会话。
     * 不为空时每次写回都会落后跟着调一次——但只在"学到的值更大"时才触发，收敛后就
     * 不再触发，所以实际不会频繁写盘。
     * </p>
     */
    @Nullable
    private final Runnable persistRequest;

    /**
     * @param settings 容器设置，用于读满量程校准的开关与已学到的量程；为 {@code null} 时
     *                 只做死区处理（等价于校准关闭）。只有一个构造器：校准开关必须显式
     *                 传进来，免得以后新增调用点拿到一个永远不读设置的路由。
     * @param persistRequest 把设置写进磁盘的回调；为 {@code null} 时只在本次会话内有效
     */
    public AndroidGameControllerRouter(@NonNull Context context, @Nullable SettingWrapper settings,
                                       @Nullable Runnable persistRequest) {
        inputManager = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
        deviceVibrator = defaultVibrator(context);
        this.settings = settings;
        this.persistRequest = persistRequest;
        if (settings != null) {
            stickCalibration = settings.getContainerInputStickCalibration();
            stickRange = settings.getContainerInputStickRange();
        }
    }

    public void start() {
        synchronized (stateLock) {
            if (started)
                return;
            started = true;
            inputManager.registerInputDeviceListener(this, inputHandler);
            for (int deviceId : InputDevice.getDeviceIds())
                addDeviceLocked(deviceId);
            /*
             * 虚拟手柄一启动就算"已连接"，不要等第一次触摸。
             *
             * 它就摆在屏幕上（overlay 的摇杆控件），从一开始就可用，触摸只改变摇杆的值、
             * 不改变"有没有这只手柄"。以前这里发布 0，于是容器刚起来的十几秒里 Windows
             * 侧枚举不到任何手柄（joy.cpl 的 XInput 页因此是空的），而多数引擎只在开局
             * 枚举一次，之后就再也接不上。
             */
            virtualState.connected = 1;
            publishLocked(VirtualControllerId, virtualState);
        }
    }

    public void stop() {
        synchronized (stateLock) {
            if (!started)
                return;
            started = false;
            inputManager.unregisterInputDeviceListener(this);
            for (PhysicalController controller : byControllerId.values()) {
                cancelVibration(controller);
                controller.state.clear();
                controller.state.connected = 0;
                publishLocked(controller.controllerId, controller.state);
            }
            byDeviceId.clear();
            byControllerId.clear();
            virtualState.clear();
            virtualState.connected = 0;
            publishLocked(VirtualControllerId, virtualState);
        }
    }

    /**
     * 把所有手柄输入归中，但不改变任何手柄的连接状态。
     *
     * <p>页面退后台 / 失焦时只该松开按住的键与摇杆，不能让手柄在容器里"断开"。容器里的
     * 游戏还在跑，而引擎多半只在开局枚举一次手柄，看到设备消失后不会因为设备回来再重新
     * 接上——所以切一次屏回来，虚拟手柄控件就整个失效。物理手柄同理：它并没有被拔掉，
     * 只是宿主暂时收不到按键。
     */
    public void releaseInputs() {
        synchronized (stateLock) {
            for (PhysicalController controller : byControllerId.values()) {
                cancelVibration(controller);
                controller.resetInputState();
                publishLocked(controller.controllerId, controller.state);
            }
            virtualState.clear();
            publishLocked(VirtualControllerId, virtualState);
        }
    }

    public void setDriver(GameControllerDriver driver) {
        synchronized (stateLock) {
            this.driver = driver;
            if (driver == null) {
                for (PhysicalController controller : byControllerId.values())
                    cancelVibration(controller);
                return;
            }
            publishLocked(VirtualControllerId, virtualState);
            for (PhysicalController controller : byControllerId.values())
                publishLocked(controller.controllerId, controller.state);
        }
    }

    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        synchronized (stateLock) {
            PhysicalController controller = byDeviceId.get(event.getDeviceId());
            if (controller == null)
                return false;
            int action = event.getAction();
            /* 只认按下与抬起。ACTION_MULTIPLE 自 API 29 起不再产生，也不再逐个列出了，
             * 这里把其它非按下/抬起的 action 一并当作不归本路由处理。 */
            if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP)
                return false;
            boolean pressed = action == KeyEvent.ACTION_DOWN;
            if (event.getRepeatCount() != 0 && pressed)
                return true;
            if (!updateButtonLocked(controller, event.getKeyCode(), pressed))
                return false;
            publishLocked(controller.controllerId, controller.state);
            return true;
        }
    }

    public boolean dispatchGenericMotionEvent(@NonNull MotionEvent event) {
        synchronized (stateLock) {
            PhysicalController controller = byDeviceId.get(event.getDeviceId());
            if (controller == null || event.getActionMasked() != MotionEvent.ACTION_MOVE ||
                    !isJoystickEvent(event))
                return false;
            updateMotionLocked(controller, event);
            publishLocked(controller.controllerId, controller.state);
            return true;
        }
    }

    public void onControllerAxisEvent(@NonNull ControllerAxisEvent event) {
        synchronized (stateLock) {
            Snapshot state = event.getId() == VirtualControllerId ? virtualState :
                    getSnapshotLocked(event.getId());
            if (state == null)
                return;
            if (event.getId() == VirtualControllerId)
                state.connected = 1;
            if (event.getState() == ControllerState.LeftThumbStick) {
                float scale = radialScale(event.getX(), event.getY());
                state.leftX = toSigned(event.getX() * scale);
                state.leftY = toSigned(event.getY() * scale);
            } else if (event.getState() == ControllerState.LeftThumbHorizontal) {
                state.leftX = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.LeftThumbVertical) {
                state.leftY = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.RightThumbStick) {
                float scale = radialScale(event.getX(), event.getY());
                state.rightX = toSigned(event.getX() * scale);
                state.rightY = toSigned(event.getY() * scale);
            } else if (event.getState() == ControllerState.RightThumbHorizontal) {
                state.rightX = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.RightThumbVertical) {
                state.rightY = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.LeftTrigger) {
                state.leftTrigger = toUnsigned(event.getValue());
                setButton(state, ButtonL2, state.leftTrigger >= 32768);
            } else if (event.getState() == ControllerState.RightTrigger) {
                state.rightTrigger = toUnsigned(event.getValue());
                setButton(state, ButtonR2, state.rightTrigger >= 32768);
            }
            publishLocked(event.getId(), state);
        }
    }

    public void onControllerButtonEvent(@NonNull ControllerButtonEvent event) {
        synchronized (stateLock) {
            Snapshot state = event.getId() == VirtualControllerId ? virtualState :
                    getSnapshotLocked(event.getId());
            if (state == null)
                return;
            if (event.getId() == VirtualControllerId)
                state.connected = 1;
            boolean pressed = event.getState() == KeyState.Pressed;
            switch (event.getButton()) {
                case BtnA -> setButton(state, ButtonA, pressed);
                case BtnB -> setButton(state, ButtonB, pressed);
                case BtnX -> setButton(state, ButtonX, pressed);
                case BtnY -> setButton(state, ButtonY, pressed);
                case BtnL1 -> setButton(state, ButtonL1, pressed);
                case BtnR1 -> setButton(state, ButtonR1, pressed);
                case BtnL2 -> {
                    setButton(state, ButtonL2, pressed);
                    state.leftTrigger = pressed ? 65535 : 0;
                }
                case BtnR2 -> {
                    setButton(state, ButtonR2, pressed);
                    state.rightTrigger = pressed ? 65535 : 0;
                }
                case BtnL3 -> setButton(state, ButtonL3, pressed);
                case BtnR3 -> setButton(state, ButtonR3, pressed);
                case BtnSelect -> setButton(state, ButtonSelect, pressed);
                case BtnStart -> setButton(state, ButtonStart, pressed);
                case BtnDPadUp -> state.up = pressed;
                case BtnDPadDown -> state.down = pressed;
                case BtnDPadLeft -> state.left = pressed;
                case BtnDPadRight -> state.right = pressed;
                default -> {
                    return;
                }
            }
            state.hat = toHat(state.up, state.right, state.down, state.left);
            publishLocked(event.getId(), state);
        }
    }

    public void onRumble(@NonNull GameControllerDriver sourceDriver, int controllerId,
                         int lowFrequency, int highFrequency, int leftTrigger, int rightTrigger,
                         int durationMs) {
        synchronized (stateLock) {
            if (driver != sourceDriver)
                return;

            // slot 0 是虚拟手柄：它不在 byControllerId 里（那张表只装物理设备），
            // 震动对象就是手机自己。少了这一支，容器里写进来的震动会在这里被丢掉。
            if (controllerId == VirtualControllerId) {
                rumble(deviceVibrator, lowFrequency, highFrequency, leftTrigger, rightTrigger,
                        durationMs);
                return;
            }

            PhysicalController controller = byControllerId.get(controllerId);
            if (controller == null)
                return;
            rumble(controller.vibrator, lowFrequency, highFrequency, leftTrigger, rightTrigger,
                    durationMs);
        }
    }

    /**
     * 把一次震动请求落到某个振动器上。
     *
     * <p>振幅取四路激励的最大值（与父类 native 路径的口径一致），
     * {@code duration <= 0} 或振幅为 0 当"停"处理。
     * </p>
     *
     * <p>下发前先与这个振动器上一次的状态比：值没变就不发，见
     * {@link #RumbleReapplyMs}。本来就没在震时连 {@code cancel()} 都不发——
     * 一次空 cancel 同样是一次跨进程调用，而"不震动"是游戏的常态。
     * </p>
     */
    private void rumble(@Nullable Vibrator vibrator, int lowFrequency, int highFrequency,
                        int leftTrigger, int rightTrigger, int durationMs) {
        if (vibrator == null || !vibrator.hasVibrator())
            return;
        int level = Math.max(Math.max(lowFrequency, highFrequency),
                Math.max(leftTrigger, rightTrigger));
        boolean want = durationMs > 0 && level > 0;
        int amplitude = want ? clamp((int) ((long) level * 255L / 65535L), 1, 255) : 0;

        RumbleState state = rumbleStates.get(vibrator);
        if (state == null)
        {
            state = new RumbleState();
            rumbleStates.put(vibrator, state);
        }

        long now = SystemClock.uptimeMillis();
        /* 状态没变，且还没到该续期的时候：什么都不做。持续震动靠这个分支按
         * RumbleReapplyMs 续，不震动时它把每帧的 0 全部吃掉。 */
        if (state.amplitude == amplitude && now - state.tickMs < RumbleReapplyMs)
            return;
        /* 要停，而上一次已经是停：没有东西在震，cancel 是空操作，不发。 */
        if (!want && state.amplitude == 0)
            return;

        if (!want)
        {
            vibrator.cancel();
        }
        else
        {
            /* 游戏要的一次性震动短于续期间隔时，按"续"的长度发：否则每 200ms
             * 补一次 100ms 的震动，听起来是断续的。要得长的（>= 间隔）照原样发
             * 一次就够了，去重会挡住后续相同的值，不会变成频繁重发。 */
            long duration = durationMs < RumbleReapplyMs
                    ? RumbleReapplyMs + RumbleSlackMs : durationMs;
            vibrator.vibrate(VibrationEffect.createOneShot(
                    Math.min(duration, MaxRumbleDurationMs), amplitude));
        }

        state.amplitude = amplitude;
        state.tickMs = now;
    }

    /** 单个振动器的震动落地状态：上次振幅（0 表示停）与落地时刻。 */
    private static final class RumbleState {
        int amplitude;
        long tickMs;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        // 手柄之外的输入设备（外接键盘、鼠标）不归这里管，但它们的接入要在日志里留一行。
        // 「接上键盘没反应」第一件要回答的事就是 Android 到底有没有把这个设备报给应用，
        // 而这里已经注册了 InputDeviceListener，是唯一能看到全部设备的地方。
        InputDevice added = InputDevice.getDevice(deviceId);
        if (added != null && !added.isVirtual() && !isGameController(added))
            Log.i(TAG, "Input device added: id=" + deviceId + " name=" + added.getName()
                    + " sources=0x" + Integer.toHexString(added.getSources()));

        synchronized (stateLock) {
            if (started)
                addDeviceLocked(deviceId);
        }
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        synchronized (stateLock) {
            if (!started)
                return;
            PhysicalController controller = byDeviceId.remove(deviceId);
            if (controller == null)
                return;
            cancelVibration(controller);
            controller.state.clear();
            controller.state.connected = 0;
            publishLocked(controller.controllerId, controller.state);
            byControllerId.remove(controller.controllerId);
        }
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        synchronized (stateLock) {
            if (!started)
                return;
            PhysicalController controller = byDeviceId.get(deviceId);
            InputDevice device = InputDevice.getDevice(deviceId);
            if (controller == null) {
                addDeviceLocked(deviceId);
            } else if (device == null || !isGameController(device)) {
                byDeviceId.remove(deviceId);
                byControllerId.remove(controller.controllerId);
                cancelVibration(controller);
                controller.state.clear();
                controller.state.connected = 0;
                publishLocked(controller.controllerId, controller.state);
            } else {
                cancelVibration(controller);
                controller.device = device;
                controller.vibrator = vibratorOf(device);
            }
        }
    }

    /**
     * 手机自己的默认振动器（虚拟手柄用它震手机）。
     * <p>
     * API 31 起振动器统一由 {@code VibratorManager} 管，{@code Context.VIBRATOR_SERVICE}
     * 那一套已过时；而本工程 minSdk 是 28，旧路径必须留着。
     * </p>
     */
    @Nullable
    private static Vibrator defaultVibrator(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager manager =
                    (VibratorManager) context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            if (manager != null)
                return manager.getDefaultVibrator();
        }
        return legacyDefaultVibrator(context);
    }

    @SuppressWarnings("deprecation")
    @Nullable
    private static Vibrator legacyDefaultVibrator(@NonNull Context context) {
        return (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    }

    /**
     * 某个手柄自己的振动器。
     * <p>
     * API 31 起 {@code InputDevice.getVibrator()} 过时，改走设备自己的
     * {@code VibratorManager}。没有振动器的手柄返回 null，等于不震。
     * </p>
     */
    @Nullable
    private static Vibrator vibratorOf(@Nullable InputDevice device) {
        if (device == null)
            return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager manager = device.getVibratorManager();
            if (manager != null) {
                int[] ids = manager.getVibratorIds();
                if (ids.length > 0)
                    return manager.getVibrator(ids[0]);
            }
            return null;
        }
        return legacyVibratorOf(device);
    }

    @SuppressWarnings("deprecation")
    @Nullable
    private static Vibrator legacyVibratorOf(@NonNull InputDevice device) {
        return device.getVibrator();
    }

    public static boolean isGameController(InputDevice device) {
        if (device == null || device.isVirtual())
            return false;
        int sources = device.getSources();
        return (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    private void addDeviceLocked(int deviceId) {
        if (byDeviceId.containsKey(deviceId))
            return;
        InputDevice device = InputDevice.getDevice(deviceId);
        if (!isGameController(device))
            return;
        int controllerId = findFreeControllerIdLocked();
        if (controllerId < 0) {
            Log.w(TAG, "No free controller slot for device: " + device.getName());
            return;
        }
        PhysicalController controller = new PhysicalController(controllerId, device);
        controller.state.connected = 1;
        byDeviceId.put(deviceId, controller);
        byControllerId.put(controllerId, controller);
        publishLocked(controllerId, controller.state);
    }

    private int findFreeControllerIdLocked() {
        for (int id = FirstPhysicalControllerId; id <= LastPhysicalControllerId; id++) {
            if (!byControllerId.containsKey(id))
                return id;
        }
        return -1;
    }

    private Snapshot getSnapshotLocked(int controllerId) {
        PhysicalController controller = byControllerId.get(controllerId);
        return controller == null ? null : controller.state;
    }

    private boolean updateButtonLocked(PhysicalController controller, int keyCode, boolean pressed) {
        Snapshot state = controller.state;
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2 && hasTriggerAxis(controller.device,
                MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE))
            return true;
        if (keyCode == KeyEvent.KEYCODE_BUTTON_R2 && hasTriggerAxis(controller.device,
                MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS))
            return true;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A -> setButton(state, ButtonA, pressed);
            case KeyEvent.KEYCODE_BUTTON_B -> setButton(state, ButtonB, pressed);
            case KeyEvent.KEYCODE_BUTTON_X -> setButton(state, ButtonX, pressed);
            case KeyEvent.KEYCODE_BUTTON_Y -> setButton(state, ButtonY, pressed);
            case KeyEvent.KEYCODE_BUTTON_L1 -> setButton(state, ButtonL1, pressed);
            case KeyEvent.KEYCODE_BUTTON_R1 -> setButton(state, ButtonR1, pressed);
            case KeyEvent.KEYCODE_BUTTON_SELECT -> setButton(state, ButtonSelect, pressed);
            case KeyEvent.KEYCODE_BUTTON_START -> setButton(state, ButtonStart, pressed);
            case KeyEvent.KEYCODE_BUTTON_THUMBL -> setButton(state, ButtonL3, pressed);
            case KeyEvent.KEYCODE_BUTTON_THUMBR -> setButton(state, ButtonR3, pressed);
            case KeyEvent.KEYCODE_BUTTON_L2 -> {
                setButton(state, ButtonL2, pressed);
                state.leftTrigger = pressed ? 65535 : 0;
            }
            case KeyEvent.KEYCODE_BUTTON_R2 -> {
                setButton(state, ButtonR2, pressed);
                state.rightTrigger = pressed ? 65535 : 0;
            }
            case KeyEvent.KEYCODE_DPAD_UP -> state.up = pressed;
            case KeyEvent.KEYCODE_DPAD_DOWN -> state.down = pressed;
            case KeyEvent.KEYCODE_DPAD_LEFT -> state.left = pressed;
            case KeyEvent.KEYCODE_DPAD_RIGHT -> state.right = pressed;
            default -> {
                return false;
            }
        }
        state.hat = toHat(state.up, state.right, state.down, state.left);
        return true;
    }

    private void updateMotionLocked(PhysicalController controller, MotionEvent event) {
        Snapshot state = controller.state;
        float[] left = readStickPair(event, MotionEvent.AXIS_X, -1, MotionEvent.AXIS_Y, -1,
                controller.rawLeft, controller.shapedLeft);
        state.leftX = toSigned(left[0]);
        state.leftY = toSigned(left[1]);
        float[] right = readStickPair(event, MotionEvent.AXIS_Z, MotionEvent.AXIS_RX,
                MotionEvent.AXIS_RZ, MotionEvent.AXIS_RY,
                controller.rawRight, controller.shapedRight);
        state.rightX = toSigned(right[0]);
        state.rightY = toSigned(right[1]);

        float leftTrigger = readTriggerAxis(event, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE,
                state.leftTrigger / 65535f);
        float rightTrigger = readTriggerAxis(event, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,
                state.rightTrigger / 65535f);
        state.leftTrigger = toUnsigned(leftTrigger);
        state.rightTrigger = toUnsigned(rightTrigger);
        setButton(state, ButtonL2, state.leftTrigger >= 32768);
        setButton(state, ButtonR2, state.rightTrigger >= 32768);

        float hatX = readHatAxis(event, MotionEvent.AXIS_HAT_X, 0);
        float hatY = readHatAxis(event, MotionEvent.AXIS_HAT_Y, 0);
        if (hasAxis(event.getDevice(), MotionEvent.AXIS_HAT_X)) {
            state.left = hatX < -0.5f;
            state.right = hatX > 0.5f;
        }
        if (hasAxis(event.getDevice(), MotionEvent.AXIS_HAT_Y)) {
            state.up = hatY < -0.5f;
            state.down = hatY > 0.5f;
        }
        state.hat = toHat(state.up, state.right, state.down, state.left);
    }

    /**
     * 读一个摇杆的两轴，做径向死区（可选满量程校准），返回处理后的归一化 {@code (x, y)}。
     *
     * <p><b>为什么死区必须是径向的。</b>逐轴判死区（原来那版）的死区区域是一个方：沿轴推
     * 到 {@code StickDeadZone} 就出中心，斜着要推到 {@code StickDeadZone * √2} 才出，
     * 于是小幅度斜推会被"吸"回中心，而刚出中心时方向还会被掰向 45°。真机摇杆的限位是圆的，
     * 死区也该是圆的——按模长判、按模长回缩，方向保持不变。只有一轴存在时（模长等于该轴
     * 绝对值）这个公式自动退化成逐轴死区，不需要另写一条路。
     * </p>
     *
     * <p><b>满量程校准为什么在死区之后做。</b>死区重标定已经把 {@code (0.15, 1.0]}
     * 映射成 {@code (0, 1]}，摇杆"推到底能到多少"在这条曲线上是个可直接比较的比例；
     * 先校准再扣死区会把两件事混在一起，学到的值也没法和 1.0 对齐。
     * </p>
     *
     * @param raw    该摇杆上一帧的原始归一化值（两元素，读写），缺轴时用它兜底
     * @param shaped 该摇杆上一帧的处理后值（两元素，仅读），两轴都缺时原样返回
     * @return {@code shaped}，即处理后的归一化值
     */
    private float[] readStickPair(MotionEvent event, int axisX, int fallbackX,
                                  int axisY, int fallbackY, float[] raw, float[] shaped) {
        InputDevice device = event.getDevice();
        int selectedX = selectAxis(device, axisX, fallbackX);
        int selectedY = selectAxis(device, axisY, fallbackY);

        if (selectedX < 0 && selectedY < 0)
            return shaped;

        /* 缺失的那一轴沿用上一帧的原始值：拿处理后的值兜底会被死区二次压缩，
         * 摇杆会随着事件流一路偏向中心。 */
        if (selectedX >= 0) raw[0] = readNormalizedAxis(event, selectedX);
        if (selectedY >= 0) raw[1] = readNormalizedAxis(event, selectedY);

        float x = raw[0];
        float y = raw[1];
        float flat = Math.max(StickDeadZone,
                Math.max(axisFlat(device, selectedX, event.getSource()),
                        axisFlat(device, selectedY, event.getSource())));
        /* 设备报的 flat 理论上远小于 1；真报了个离谱值时退回默认死区，
         * 免得下面除零把整条摇杆算成 NaN。 */
        if (flat >= 0.9f)
            flat = StickDeadZone;

        float magnitude = (float) Math.hypot(x, y);
        if (magnitude <= flat) {
            shaped[0] = 0;
            shaped[1] = 0;
            return shaped;
        }

        float scaled = (magnitude - flat) / (1f - flat);
        if (stickCalibration)
            scaled = calibrateStick(scaled);

        /* 按同一个比例回缩两轴：模长变成 scaled，方向不变。 */
        float factor = scaled / magnitude;
        shaped[0] = clamp(x * factor, -1, 1);
        shaped[1] = clamp(y * factor, -1, 1);
        return shaped;
    }

    /**
     * 把死区重标定后的模长按校准结果拉伸。
     *
     * <p>拉伸比例是 {@code 1 / stickRange}（{@code stickRange} 越小说明手柄越推不满，
     * 需要拉得越多），但不超过 {@link #StickCalibrationMaxGain}：低于 0.85 的满推幅度
     * 多半不是余量而是故障或严重磨损，硬拉只会把抖动一起放大。
     * </p>
     */
    private float calibrateStick(float magnitude) {
        observeStickRange(magnitude);
        float gain = Math.min(1f / stickRange, StickCalibrationMaxGain);
        /* 不改变方向、也不越过满量程：校准是"补足余量"，不是"允许超调"。 */
        return Math.min(magnitude * gain, 1f);
    }

    /**
     * 学习摇杆推到底能到多少：只往上抬、只认足够大的幅度。
     *
     * <p>模长在死区后是 {@code (0, 1]}，推到底的那个值就是这只手柄的实际量程。窄于
     * {@link #StickCalibrationMinObservation} 的观测不计（用户轻推一下不算校准），
     * 并且只在真的更大时才更新——所以校准是单调收敛的，玩得越多越准，不会来回抖。
     * </p>
     */
    private void observeStickRange(float magnitude) {
        if (magnitude < StickCalibrationMinObservation)
            return;

        float observed;
        synchronized (stateLock) {
            if (!stickCalibration || magnitude <= stickRange)
                return;
            stickRange = Math.min(magnitude, 1f);
            observed = stickRange;
        }

        /* 写回设置要节流：这一帧学到的值马上就会用在下一帧，落盘可以慢一点。 */
        long now = SystemClock.uptimeMillis();
        if (settings == null || now - stickRangePersistedAt < StickCalibrationPersistMs)
            return;
        stickRangePersistedAt = now;
        inputHandler.post(() -> {
            settings.setContainerInputStickRange(observed);
            if (persistRequest != null)
                persistRequest.run();
        });
    }

    /**
     * 该轴的设备死区比例（设备自己报的 flat），取不到时为 0。
     */
    private float axisFlat(InputDevice device, int axis, int source) {
        if (axis < 0 || device == null)
            return 0f;
        InputDevice.MotionRange range = getRange(device, axis, source);
        return range == null ? 0f : Math.max(0f, range.getFlat());
    }

    /**
     * 选出这个摇杆实际可用的轴：首选轴不存在时用备用轴（不同手柄的右摇杆轴名不一样）。
     */
    private int selectAxis(InputDevice device, int axis, int fallback) {
        if (device == null)
            return -1;
        if (hasAxis(device, axis))
            return axis;
        if (fallback >= 0 && hasAxis(device, fallback))
            return fallback;
        return -1;
    }

    private float readTriggerAxis(MotionEvent event, int axis, int fallback, float previous) {
        int selected = hasAxis(event.getDevice(), axis) ? axis : fallback;
        if (selected == axis && event.getAxisValue(axis) == 0 && hasAxis(event.getDevice(), fallback))
            selected = fallback;
        if (selected < 0 || !hasAxis(event.getDevice(), selected))
            return previous;
        InputDevice.MotionRange range = getRange(event.getDevice(), selected, event.getSource());
        float value = event.getAxisValue(selected);
        if (range != null && range.getMin() < 0)
            value = (value - range.getMin()) / (range.getMax() - range.getMin());
        else if (range != null && range.getMax() > 0)
            value /= range.getMax();
        float flat = range == null ? TriggerDeadZone : Math.max(TriggerDeadZone, range.getFlat());
        return clamp(value <= flat ? 0 : (value - flat) / (1 - flat), 0, 1);
    }

    private float readHatAxis(MotionEvent event, int axis, float previous) {
        return hasAxis(event.getDevice(), axis) ? readNormalizedAxis(event, axis) : previous;
    }

    /**
     * 按设备的 MotionRange 把一个轴读成 [-1,1] 的归一化值。
     *
     * <p>不能直接拿 {@code getAxisValue} 当归一化值用：标准手柄 HAL 确实把摇杆报成
     * -1..1，但不少蓝牙手柄和手机自带的手柄映射直接透传 HID 原始量程——双极性是
     * -32768..32767，单极性（常见于走 DInput 报文的老映射）是 0..65535、静止在 32768。
     * 后者照字面 clamp 之后静止就是满舵（X 满右、Y 满下），表现出来是"没碰按键
     * 方向却被按死"。这里与 {@link #readTriggerAxis} 同一个口径：先按 range 把值
     * 映射回 [-1,1]，range 本身就是 [-1,1] 时公式退化为原样透传。
     */
    private static float readNormalizedAxis(MotionEvent event, int axis) {
        InputDevice.MotionRange range = getRange(event.getDevice(), axis, event.getSource());
        float value = event.getAxisValue(axis);
        if (range == null)
            return clamp(value, -1, 1);
        float min = range.getMin();
        float max = range.getMax();
        if (min >= -1f && max <= 1f)
            return clamp(value, -1, 1);
        float center = (min + max) / 2f;
        float half = (max - min) / 2f;
        return half <= 0f ? 0f : clamp((value - center) / half, -1, 1);
    }

    private static boolean hasTriggerAxis(InputDevice device, int preferred, int fallback) {
        return hasAxis(device, preferred) || hasAxis(device, fallback);
    }

    private static boolean hasAxis(InputDevice device, int axis) {
        return device != null && getRange(device, axis, device.getSources()) != null;
    }

    private static InputDevice.MotionRange getRange(InputDevice device, int axis, int source) {
        if (device == null)
            return null;
        InputDevice.MotionRange range = device.getMotionRange(axis, source);
        return range != null ? range : device.getMotionRange(axis);
    }

    private void publishLocked(int controllerId, Snapshot state) {
        state.sequence++;
        if (driver != null)
            driver.publishState(controllerId, state.connected, state.sequence, state.buttons,
                    state.hat, state.leftX, state.leftY, state.rightX, state.rightY,
                    state.leftTrigger, state.rightTrigger);
    }

    private void cancelVibration(PhysicalController controller) {
        if (controller.vibrator == null)
            return;
        controller.vibrator.cancel();
        /* 记录也要一起清：设备拔掉后手柄状态归零，下次插上若震动强度恰好与
         * 退役前相同，没有这一清就会被"状态没变"挡掉而不震。 */
        RumbleState state = rumbleStates.get(controller.vibrator);
        if (state != null)
            state.amplitude = 0;
    }

    private static void setButton(Snapshot state, int button, boolean pressed) {
        if (pressed)
            state.buttons |= 1 << button;
        else
            state.buttons &= ~(1 << button);
    }

    private static int toHat(boolean up, boolean right, boolean down, boolean left) {
        if (up && right)
            return 2;
        if (right && down)
            return 4;
        if (down && left)
            return 6;
        if (left && up)
            return 8;
        if (up)
            return 1;
        if (right)
            return 3;
        if (down)
            return 5;
        if (left)
            return 7;
        return 0;
    }

    /**
     * 二维摇杆的圆形约束：返回把 (x, y) 缩回单位圆所需的系数。
     *
     * <p>物理摇杆有圆形机械限位，对角推到底时两轴都是约 0.707；虚拟摇杆送来的 x、y 却是
     * 各自独立归一化、各自饱和到 1 的（overlay 的 ThumbStickWidget 与 {@link #toSigned} 都是
     * 逐轴 clamp）。手指绕圈时两轴会先后打满，于是 joy.cpl 这类显示轨迹的地方画出来是贴着
     * 正方形边走的折线，斜向速度还会比真机多出根号二倍。按半径收一次，形状就和真机一致。
     * </p>
     *
     * <p>只用在二维（stick）事件上：单轴事件没有方向可言，逐轴 clamp 已经够了。
     * </p>
     *
     * @return 圆内（含边界）返回 1；圆外返回 {@code 1 / 向量模长}
     */
    private static float radialScale(float x, float y) {
        float magnitude = (float) Math.hypot(x, y);
        return magnitude > 1f ? 1f / magnitude : 1f;
    }

    private static short toSigned(float value) {
        value = clamp(value, -1, 1);
        if (value <= -1)
            return Short.MIN_VALUE;
        return (short) Math.round(value * Short.MAX_VALUE);
    }

    private static int toUnsigned(float value) {
        return clamp(Math.round(clamp(value, 0, 1) * 65535f), 0, 65535);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isJoystickEvent(MotionEvent event) {
        int source = event.getSource();
        return (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
                (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
    }

    private static class PhysicalController {

        private final int controllerId;
        private InputDevice device;
        /** 这只手柄的振动器；没有振动器的手柄为 null。 */
        @Nullable
        private Vibrator vibrator;
        private final Snapshot state = new Snapshot();
        /**
         * 两个摇杆上一帧的原始归一化值（未扣死区、未校准）。
         *
         * <p>事件里缺某个轴时用它兜底。不能拿 {@link #shapedLeft} 兜底：那是已经扣过死区、
         * 拉过量程的值，再走一遍 {@code (v - dz) / (1 - dz)} 会被二次压缩，摇杆会一路漂向中心。
         * </p>
         */
        private final float[] rawLeft = new float[2];
        private final float[] rawRight = new float[2];
        /** 两个摇杆上一帧的处理后值，只在两轴都读不到时原样返回。 */
        private final float[] shapedLeft = new float[2];
        private final float[] shapedRight = new float[2];

        private PhysicalController(int controllerId, InputDevice device) {
            this.controllerId = controllerId;
            this.device = device;
            vibrator = vibratorOf(device);
        }

        /** 松开当前输入并清掉轴缓存，下一次事件从真实值重新开始算。 */
        private void resetInputState() {
            state.clear();
            for (int i = 0; i < 2; i++) {
                rawLeft[i] = 0f;
                shapedLeft[i] = 0f;
                rawRight[i] = 0f;
                shapedRight[i] = 0f;
            }
        }
    }

    private static class Snapshot {

        private int connected;
        private long sequence;
        private int buttons;
        private int hat;
        private short leftX;
        private short leftY;
        private short rightX;
        private short rightY;
        private int leftTrigger;
        private int rightTrigger;
        private boolean up;
        private boolean right;
        private boolean down;
        private boolean left;

        private void clear() {
            buttons = 0;
            hat = 0;
            leftX = 0;
            leftY = 0;
            rightX = 0;
            rightY = 0;
            leftTrigger = 0;
            rightTrigger = 0;
            up = false;
            right = false;
            down = false;
            left = false;
        }
    }
}
