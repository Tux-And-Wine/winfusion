package com.winfusion.feature.input.controller.shm;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.driver.DriverRuntimeCallback;
import com.winfusion.core.shm.driver.GameControllerDriver;
import com.winfusion.core.shm.exception.SHMDriverException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;

/**
 * 把 {@code AndroidGameControllerRouter} 的状态写进「共享文件映射」，让容器里顶替来的
 * {@code xinput1_3.dll} / {@code xinput1_4.dll} / {@code xinput9_1_0.dll} 直接读。
 *
 * <p>为什么继承 {@link GameControllerDriver}：路由器的 {@code setDriver()} 收的是这个具体类型，
 * 继承之后 {@code AndroidGameControllerRouter} <b>一行都不用改</b>——它照旧调
 * {@code driver.publishState(...)}，只是这次那 11 个参数被翻译成 ABI 写进映射，而不是走
 * socket + fd 那条老路。{@code attach()} / {@code detach()} 同样被接管，父类的 native 通道
 * 一处都不会被碰到（{@code jniHandle} 始终是 0）。
 *
 * <p>震动是反方向：容器里 {@code XInputSetState} 把左右马达值写进映射的 rumble 槽，
 * 这里 ~16ms 轮询一次，跳变时经 {@link RumbleCallback} 交回路由器——也就是复用
 * {@code AndroidGameControllerRouter.onRumble()} 里既有的 Vibrator 逻辑
 * （它会拿 {@code max(左,右)} 当振幅、{@code durationMs<=0} 时 cancel）。
 *
 * <p>用法（在 {@code Launcher} 里，与 {@code controllerRouter.start()} 同一段生命周期）：
 * <pre>
 *   controllerShmDriver = new WfControllerDriver(executor,
 *           (driver, e) -&gt; emit(cb -&gt; cb.onRunningFatal(e.toString())),
 *           controllerRouter::onRumble,
 *           profile.getContainer().getWinePrefixDir()
 *                   .resolve(WfControllerDriver.SHM_DIR_IN_PREFIX)
 *                   .resolve(WfControllerDriver.SHM_FILE_NAME));
 *   controllerRouter.setDriver(controllerShmDriver);   // 映射懒建，见 attach()
 * </pre>
 *
 * <p>不要每帧 new：映射与轮询线程都挂在实例上，跟着 Launcher 的生命周期走。
 */
public final class WfControllerDriver extends GameControllerDriver {

    private static final String TAG = "WfControllerDriver";

    /** 映射文件在 wine 前缀里的位置；容器里看到的就是 {@code C:\winfusion\controller.shm}。 */
    public static final String SHM_DIR_IN_PREFIX = "drive_c/winfusion";

    /** 与 PE 侧 {@code wf_shm_port.c} 的默认路径最后一段保持一致。 */
    public static final String SHM_FILE_NAME = "controller.shm";

    /** 震动轮询间隔。16ms ≈ 一帧，比这更密没有意义（Vibrator 本身有下限）。 */
    private static final long RUMBLE_POLL_INTERVAL_MS = 16L;

    /**
     * 兜底时长：写进 shm 的 {@code durationMs<=0} 时拿它续一次。
     * 路由器拿到 {@code durationMs<=0} 会直接 cancel，所以这里不能传 0。
     * （现版 PE 侧给 XInputSetState 显式传了时长，正常走不到这个兜底。）
     */
    private static final int DEFAULT_RUMBLE_DURATION_MS = 100;

    /* 路由器的 12 位按键掩码下标（AndroidGameControllerRouter 的 ButtonA..ButtonR2）。
       L2/R2 不在这里出现——它们由模拟扳机承载，见 publishState()。 */
    private static final int IDX_A = 0;
    private static final int IDX_B = 1;
    private static final int IDX_X = 2;
    private static final int IDX_Y = 3;
    private static final int IDX_L1 = 4;
    private static final int IDX_R1 = 5;
    private static final int IDX_SELECT = 6;
    private static final int IDX_START = 7;
    private static final int IDX_L3 = 8;
    private static final int IDX_R3 = 9;

    private final Path mappingPath;
    private final ExecutorService callbackExecutor;
    private final RumbleCallback rumbleCallback;
    private final Object lock = new Object();
    /** 复用同一个实例，避免每 16ms 分配一次。只在轮询线程上碰。 */
    private final WfControllerShm.Rumble rumble = new WfControllerShm.Rumble();

    private WfControllerShm mapping;
    private Thread rumbleThread;
    private volatile boolean running;
    /** 映射建立失败只啰嗦一次，别在每帧的 publish 里刷屏。 */
    private boolean attachFailureLogged;

    public WfControllerDriver(@NonNull ExecutorService callbackExecutor,
                              @NonNull DriverRuntimeCallback callback,
                              @NonNull RumbleCallback rumbleCallback,
                              @NonNull Path mappingPath) {
        super(callbackExecutor, callback, rumbleCallback);
        this.callbackExecutor = callbackExecutor;
        this.rumbleCallback = rumbleCallback;
        this.mappingPath = mappingPath;
    }

    @NonNull
    @Override
    public String name() {
        return "WinfusionControllerShmDriver";
    }

    /**
     * 建映射 + 起震动轮询线程。幂等：已经附着过就直接返回 true。
     *
     * <p>映射必须由宿主先建（PE 侧是 {@code OPEN_EXISTING}，它不会自建文件）。
     * 顺序不敏感——PE 侧每 500ms 重试一次打开。
     */
    @Override
    public boolean attach() throws SHMDriverException {
        synchronized (lock) {
            if (mapping != null)
                return true;
            try {
                mapping = new WfControllerShm(mappingPath, true);
            } catch (IOException e) {
                throw new SHMDriverException("Failed to create controller mapping: "
                        + mappingPath, e);
            }
            if (!mapping.layoutSelfCheck()) {
                Log.e(TAG, "Mapping layout self-check failed: " + mappingPath);
                mapping.close();
                mapping = null;
                return false;
            }
            running = true;
            Thread thread = new Thread(this::rumbleLoop, "Winfusion-ControllerRumble");
            thread.setDaemon(true);
            rumbleThread = thread;
            thread.start();
            Log.i(TAG, "Controller mapping ready: " + mappingPath);
            return true;
        }
    }

    @Override
    public void detach() {
        Thread thread;
        synchronized (lock) {
            running = false;
            thread = rumbleThread;
            rumbleThread = null;
        }
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
            boolean interrupted = false;
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted)
                Thread.currentThread().interrupt();
        }
        synchronized (lock) {
            if (mapping != null) {
                mapping.close();
                mapping = null;
            }
            attachFailureLogged = false;
        }
    }

    /**
     * 路由器每处理完一次输入事件就会调这里。
     *
     * <p>参数是路由器的原生语义（12 位按键掩码、hat 0..8、轴 −32768..32767、
     * 扳机 0..65535），翻译成 ABI 之后写进映射：
     * <ul>
     *     <li>按键掩码 → XInput 的 {@code wButtons} 位（{@link WfControllerShm#BTN_A} 等）；</li>
     *     <li>{@code hat} 直接透传（路由器的 {@code toHat()} 与 ABI 是同一套
     *     1=上 2=右上 … 8=左上 的编号，不用换算）；</li>
     *     <li>轴直接透传（两边都是 16 位有符号）；</li>
     *     <li>扳机 {@code 0..65535} → {@code 0..255}（取高字节）。</li>
     * </ul>
     *
     * <p>{@code sequence} 用不上：ABI 的「变了没变」由写入侧的 seqlock 序号表达，
     * PE 侧读前后各取一次序号来判定，不需要额外的包号。
     */
    @Override
    public void publishState(int controllerId, int connected, long sequence, int buttons, int hat,
                             short leftX, short leftY, short rightX, short rightY,
                             int leftTrigger, int rightTrigger) {
        if (controllerId < 0 || controllerId >= WfControllerShm.MAX_CONTROLLERS) {
            // 路由器给不出第 5 个槽位；这里必须安静地吞掉——抛异常会把路由器的
            // synchronized 块连根拔起，代价远大于少一个手柄。
            return;
        }

        // 写入必须在锁内：detach() 会把映射 unmap 掉，而 MappedByteBuffer 一旦被
        // unmap 再访问就是野内存（不是抛异常，是崩进程），不能赌「teardown 与输入
        // 事件不会撞车」。锁序是 stateLock → lock（本方法），振动那条路是
        // lock 先放掉再经 executor 进 onRumble 取 stateLock，不会反向嵌套。
        synchronized (lock) {
            if (mapping == null) {
                // 懒建：attach() 之前就来状态也不丢，失败了每帧重试一次。
                try {
                    if (!attach()) {
                        logAttachFailureOnce();
                        return;
                    }
                } catch (SHMDriverException e) {
                    logAttachFailureOnce();
                    return;
                }
            }

            // 垂直轴要取反：路由器（以及它上游的触摸事件、MotionEvent.AXIS_Y）用的是屏幕语义
            // 「向下为正」，而 ABI 与 XInput 都用「向上为正」（见 wf_gamepad.h 的 WF_ST_LY 注释，
            // PE 侧 dinput 还靠它算 32767-ly）。这里不翻，容器里就是上下颠倒。
            mapping.publish(controllerId, connected != 0, toWfButtons(buttons), hat,
                    leftX, flipVertical(leftY), rightX, flipVertical(rightY),
                    leftTrigger >> 8, rightTrigger >> 8);
        }
    }

    /* ------------------------------------------------------------------ */

    private void rumbleLoop() {
        while (running) {
            WfControllerShm target;
            synchronized (lock) {
                target = mapping;
            }
            if (target == null)
                break;

            for (int i = 0; i < WfControllerShm.MAX_CONTROLLERS; i++) {
                if (!running)
                    return;
                if (!target.pollRumble(i, rumble))
                    continue;
                dispatchRumble(i, rumble);
            }

            try {
                Thread.sleep(RUMBLE_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * 交给路由器既有的震动出口。用 executor 派发，跟父类 native 路径的做法一致
     * （那条路径也是 {@code callbackExecutor.execute(...)} 之后再进 onRumble）。
     */
    private void dispatchRumble(int controllerId, @NonNull WfControllerShm.Rumble value) {
        // 必须先把值取出来：rumble 是复用实例，下一轮 pollRumble 会就地覆写它，
        // 而 onRumble 是在 executor 上异步跑的，直接捕获 value 会读到后一次的值。
        final int left = value.left;
        final int right = value.right;
        final int duration = value.durationMs > 0 ? value.durationMs : DEFAULT_RUMBLE_DURATION_MS;
        try {
            callbackExecutor.execute(() -> rumbleCallback.onRumble(this, controllerId,
                    left, right, 0, 0, duration));
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dispatch controller rumble.", e);
        }
    }

    private void logAttachFailureOnce() {
        synchronized (lock) {
            if (attachFailureLogged)
                return;
            attachFailureLogged = true;
        }
        Log.w(TAG, "Controller mapping unavailable, will retry: " + mappingPath);
    }

    /**
     * 垂直轴取反（路由器／安卓的「向下为正」→ ABI／XInput 的「向上为正」）。
     *
     * <p>必须先提升到 {@code int} 再取反，不能在 {@code short} 里直接 {@code -v}：
     * 路由器把一个轴推到底时给的是 {@code Short.MIN_VALUE}（-32768，见
     * {@code AndroidGameControllerRouter.toSigned} 对 -1.0 的处理），而
     * {@code -(-32768)} 在 16 位里回绕成 -32768，于是「推到底」会瞬间跳到相反方向。
     * 用 int 取反后夹回 short 范围，越界只会停在 32767（满量程），不会变号。
     */
    private static short flipVertical(short value) {
        int flipped = -value;
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, flipped));
    }

    /**
     * 路由器的 12 位按键掩码 → XInput {@code wButtons} 位。
     *
     * <p>L2/R2（下标 10/11）被故意丢掉：路由器按下它们时会把对应扳机设成 65535
     * （见 {@code onControllerButtonEvent}），走模拟量那条路更忠实。
     */
    private static int toWfButtons(int buttons) {
        int out = 0;
        if ((buttons & (1 << IDX_A)) != 0) out |= WfControllerShm.BTN_A;
        if ((buttons & (1 << IDX_B)) != 0) out |= WfControllerShm.BTN_B;
        if ((buttons & (1 << IDX_X)) != 0) out |= WfControllerShm.BTN_X;
        if ((buttons & (1 << IDX_Y)) != 0) out |= WfControllerShm.BTN_Y;
        if ((buttons & (1 << IDX_L1)) != 0) out |= WfControllerShm.BTN_LEFT_SHOULDER;
        if ((buttons & (1 << IDX_R1)) != 0) out |= WfControllerShm.BTN_RIGHT_SHOULDER;
        if ((buttons & (1 << IDX_SELECT)) != 0) out |= WfControllerShm.BTN_BACK;
        if ((buttons & (1 << IDX_START)) != 0) out |= WfControllerShm.BTN_START;
        if ((buttons & (1 << IDX_L3)) != 0) out |= WfControllerShm.BTN_LEFT_THUMB;
        if ((buttons & (1 << IDX_R3)) != 0) out |= WfControllerShm.BTN_RIGHT_THUMB;
        return out;
    }
}
