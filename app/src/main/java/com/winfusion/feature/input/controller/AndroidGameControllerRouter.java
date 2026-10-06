package com.winfusion.feature.input.controller;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.driver.GameControllerDriver;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.ControllerState;
import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.key.StandardButton;

import java.util.HashMap;
import java.util.Map;

public class AndroidGameControllerRouter implements InputManager.InputDeviceListener {

    private static final String TAG = "GameControllerRouter";
    public static final int VirtualControllerId = 0;
    public static final int FirstPhysicalControllerId = 1;
    public static final int LastPhysicalControllerId = 3;
    private static final float StickDeadZone = 0.15f;
    private static final float TriggerDeadZone = 0.05f;
    private static final int MaxRumbleDurationMs = 10000;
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
    private final Handler inputHandler = new Handler(Looper.getMainLooper());
    private final Object stateLock = new Object();
    private final Map<Integer, PhysicalController> byDeviceId = new HashMap<>();
    private final Map<Integer, PhysicalController> byControllerId = new HashMap<>();
    private final Snapshot virtualState = new Snapshot();
    private GameControllerDriver driver;
    private boolean started;

    public AndroidGameControllerRouter(@NonNull Context context) {
        inputManager = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
    }

    public void start() {
        synchronized (stateLock) {
            if (started)
                return;
            started = true;
            inputManager.registerInputDeviceListener(this, inputHandler);
            for (int deviceId : InputDevice.getDeviceIds())
                addDeviceLocked(deviceId);
            virtualState.connected = 0;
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
            if (controller == null || event.getAction() == KeyEvent.ACTION_MULTIPLE)
                return false;
            boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN;
            if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP)
                return true;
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
                state.leftX = toSigned(event.getX());
                state.leftY = toSigned(event.getY());
            } else if (event.getState() == ControllerState.LeftThumbHorizontal) {
                state.leftX = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.LeftThumbVertical) {
                state.leftY = toSigned(event.getValue());
            } else if (event.getState() == ControllerState.RightThumbStick) {
                state.rightX = toSigned(event.getX());
                state.rightY = toSigned(event.getY());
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
            PhysicalController controller = byControllerId.get(controllerId);
            if (controller == null)
                return;
            Vibrator vibrator = controller.vibrator;
            if (vibrator == null || !vibrator.hasVibrator())
                return;
            int level = Math.max(Math.max(lowFrequency, highFrequency),
                    Math.max(leftTrigger, rightTrigger));
            if (durationMs <= 0 || level <= 0) {
                vibrator.cancel();
                return;
            }
            int amplitude = clamp((int) ((long) level * 255L / 65535L), 1, 255);
            vibrator.vibrate(VibrationEffect.createOneShot(
                    Math.min(durationMs, MaxRumbleDurationMs), amplitude));
        }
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
                controller.vibrator = device.getVibrator();
            }
        }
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
        state.leftX = toSigned(readStickAxis(event, MotionEvent.AXIS_X, -1, state.leftX / 32767f));
        state.leftY = toSigned(readStickAxis(event, MotionEvent.AXIS_Y, -1, state.leftY / 32767f));
        state.rightX = toSigned(readStickAxis(event, MotionEvent.AXIS_Z, MotionEvent.AXIS_RX,
                state.rightX / 32767f));
        state.rightY = toSigned(readStickAxis(event, MotionEvent.AXIS_RZ, MotionEvent.AXIS_RY,
                state.rightY / 32767f));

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

    private float readStickAxis(MotionEvent event, int axis, int fallback, float previous) {
        int selected = hasAxis(event.getDevice(), axis) ? axis : fallback;
        if (selected < 0 || !hasAxis(event.getDevice(), selected))
            return previous;
        InputDevice.MotionRange range = getRange(event.getDevice(), selected, event.getSource());
        float value = event.getAxisValue(selected);
        float flat = range == null ? StickDeadZone : Math.max(StickDeadZone, range.getFlat());
        return applyDeadZone(value, flat);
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
        return hasAxis(event.getDevice(), axis) ? event.getAxisValue(axis) : previous;
    }

    private static float applyDeadZone(float value, float deadZone) {
        value = clamp(value, -1, 1);
        float magnitude = Math.abs(value);
        if (magnitude <= deadZone)
            return 0;
        return Math.signum(value) * clamp((magnitude - deadZone) / (1 - deadZone), 0, 1);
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

    private static void cancelVibration(PhysicalController controller) {
        if (controller.vibrator != null)
            controller.vibrator.cancel();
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
        private Vibrator vibrator;
        private final Snapshot state = new Snapshot();

        private PhysicalController(int controllerId, InputDevice device) {
            this.controllerId = controllerId;
            this.device = device;
            vibrator = device.getVibrator();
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
