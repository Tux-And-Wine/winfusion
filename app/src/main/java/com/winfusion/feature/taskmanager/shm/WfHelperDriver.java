package com.winfusion.feature.taskmanager.shm;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.exception.SHMDriverException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * 任务管理器的宿主侧驱动：把安卓 UI 的点击翻成映射里的命令，把映射里的进程表翻成
 * UI 能直接画的数据。
 *
 * <p>它替掉了原来那条 {@code TaskManagerDriver}（JNI + socket + ring buffer + unixlib）。
 * 现在这条路上只有一块文件映射，中间没有任何转接层 —— 容器侧
 * {@code winfusionhelper.exe} 直接对着映射调 {@code TerminateProcess} /
 * {@code SetPriorityClass} / {@code SetProcessAffinityMask} / {@code SetForegroundWindow} /
 * {@code ShellExecuteW}。
 *
 * <p><b>线程模型</b>：整条驱动只有一条轮询线程（{@link #loop()}），映射的读写全部在它上面。
 * 这不是为了省锁，是为了安全 —— {@code MappedByteBuffer} 一旦 unmap 之后再访问就是野内存
 * （不是抛异常，是崩进程），只有「只有一条线程碰它」才能保证 {@link #detach()}
 * 在「先停线程、再关映射」这个次序下不会踩到正在读的那一帧。
 *
 * <p>用法（在 {@code Launcher} 里，与容器同生命周期）：
 * <pre>
 *   helperDriver = new WfHelperDriver(executor, mappingPath);
 *   helperDriver.attach();          // 建映射 + 起轮询线程
 *   ...
 *   helperDriver.detach();          // 收尾
 * </pre>
 */
public final class WfHelperDriver implements AutoCloseable {

    private static final String TAG = "WfHelperDriver";

    /** 映射文件在 wine 前缀里的位置；容器里看到的就是 {@code C:\winfusion\helper.shm}。 */
    public static final String SHM_DIR_IN_PREFIX = "drive_c/winfusion";
    public static final String SHM_FILE_NAME = "helper.shm";

    /** 轮询步长。helper 每秒才发布一次进程表，这个值只决定命令回执最晚多久被发现。 */
    private static final long POLL_INTERVAL_MS = 100L;

    /** 命令执行超时。helper 每 50ms 轮询一次命令槽，3 秒足够覆盖一次 TerminateProcess。 */
    private static final long COMMAND_TIMEOUT_MS = 3000L;

    /** 会话握手超时。超时说明 helper 还没起来，之后会重新握。 */
    private static final long HANDSHAKE_TIMEOUT_MS = 3000L;

    /** helper 的心跳超过这个时间没动就认为它不在了（它每秒刷一次）。 */
    private static final long HELPER_ALIVE_TIMEOUT_MS = 4000L;

    public interface Listener {

        /** helper 发布了新的一份进程表。在回调线程上异步送来，调用方自己切主线程。 */
        default void onProcessList(@NonNull List<WfHelperShm.Process> processes) {
        }

        /**
         * 一条命令有了结果。
         *
         * @param result {@link WfHelperShm#RESULT_OK} 等；{@link WfHelperShm#RESULT_TIMEOUT}
         *               表示宿主没等到回执（helper 不在或卡住），不一定代表没执行
         */
        default void onCommandResult(int opcode, int pid, int result) {
        }

        /**
         * 读到一份新的 HUD 采样。
         *
         * <p>只在一帧真的进来了才回调：写方没在写时不会有这条。调用方据此决定
         * 安卓侧 HUD 什么时候出现、什么时候消失。</p>
         *
         * @param hud 这一次读到的内容，{@code valid} 恒为 true
         */
        default void onHud(@NonNull WfHelperShm.Hud hud) {
        }
    }

    /** 待下发的一条命令。字段已经是「翻译好」的形态，轮询线程只负责写进映射。 */
    private static final class Pending {
        final int opcode;
        final int arg0;
        final int arg1;
        final String text;

        Pending(int opcode, int arg0, int arg1, String text) {
            this.opcode = opcode;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.text = text;
        }
    }

    private final Path mappingPath;
    private final ExecutorService callbackExecutor;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    /** 待下发队列。UI 线程入队、轮询线程出队，所以用并发队列而不是加锁的 ArrayDeque。 */
    private final ConcurrentLinkedQueue<Pending> queue = new ConcurrentLinkedQueue<>();

    /** 保护 {@link #mapping} / {@link #thread} / {@link #running} / {@link #processes}。 */
    private final Object lock = new Object();
    private final List<WfHelperShm.Process> processes = new ArrayList<>();

    private WfHelperShm mapping;
    private Thread thread;
    private volatile boolean running;
    private boolean attachFailureLogged;

    /* ---- 以下字段只在轮询线程上访问，不要加锁（跨 attach 周期由 resetLoopState 清） ---- */
    private Pending inFlight;
    private int inFlightSerial;
    private long inFlightDeadline;
    private boolean synced;
    private boolean handshakeSent;
    private long handshakeDeadline;
    private int lastGeneration = -1;
    /** 上一次见到的 HUD tick；只在轮询线程上读写。0 表示这一轮还没见过。 */
    private int lastHudTick = 0;
    /** 「HUD 块尚无数据」只记一次，免得每 100ms 刷一行。 */
    private boolean hudInvalidLogged;

    /**
     * helper 心跳的「上一次看到的值」与「看到它变化时的<b>本机</b>时刻」。
     * <p>
     * lastHelperTick 只由轮询线程读写；lastHelperTickAt 会被 UI 线程（{@link #isConnected()}）
     * 读，所以是 volatile。判活的算法只能是「这个值还在不在动」，绝不能拿本机的钟去减它 ——
     * 见 {@link #isConnected()}。
     */
    private int lastHelperTick = -1;
    private volatile long lastHelperTickAt;

    public WfHelperDriver(@NonNull ExecutorService callbackExecutor, @NonNull Path mappingPath) {
        this.callbackExecutor = callbackExecutor;
        this.mappingPath = mappingPath;
    }

    @NonNull
    public String name() {
        return "WinfusionHelperDriver";
    }

    /**
     * 建映射 + 起轮询线程。幂等。
     *
     * <p>映射必须由宿主先建：容器侧是 {@code OPEN_EXISTING}，它不会自建文件。顺序不敏感 ——
     * helper 每 500ms 重试一次打开。
     */
    public boolean attach() throws SHMDriverException {
        synchronized (lock) {
            if (mapping != null)
                return true;
            try {
                mapping = new WfHelperShm(mappingPath);
            } catch (IOException e) {
                throw new SHMDriverException("Failed to create task manager mapping: "
                        + mappingPath, e);
            }
            if (!mapping.layoutSelfCheck()) {
                Log.e(TAG, "Mapping layout self-check failed: " + mappingPath);
                mapping.close();
                mapping = null;
                return false;
            }
            resetLoopState();
            running = true;
            Thread worker = new Thread(this::loop, "Winfusion-TaskHelper");
            worker.setDaemon(true);
            thread = worker;
            worker.start();
            Log.i(TAG, "Task manager mapping ready: " + mappingPath);
            return true;
        }
    }

    /**
     * 收尾。次序是硬要求：**先让轮询线程退出，再关映射**。
     *
     * <p>反过来（先 close 再 join）会撞上「线程正读到一半、buffer 被 unmap」——
     * 那是一个必崩的 use-after-unmap。
     */
    public void detach() {
        Thread worker;
        synchronized (lock) {
            running = false;
            worker = thread;
            thread = null;
        }

        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
            boolean interrupted = false;
            while (worker.isAlive()) {
                try {
                    worker.join();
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
            processes.clear();
            attachFailureLogged = false;
        }
        // 线程已经停了，这些字段现在安全
        drainQueue(WfHelperShm.RESULT_TIMEOUT);
        resetLoopState();
    }

    @Override
    public void close() {
        detach();
    }

    /** 最新一份进程表（拷贝，调用方随便改）。 */
    @NonNull
    public List<WfHelperShm.Process> getProcesses() {
        synchronized (lock) {
            return new ArrayList<>(processes);
        }
    }

    /**
     * 容器里那只手还在不在。判据是心跳还在不在动 —— 只看 READY 位不够：helper 被强杀时那个位
     * 会一直留在映射里，UI 就会显示一份永远不更新的进程表。
     *
     * <p><b>两侧的心跳不是同一个时基</b>，所以只能比「动没动」，不能比绝对值：
     * 这里的钟是 {@code SystemClock.elapsedRealtime()}（CLOCK_BOOTTIME，<b>含</b>设备休眠），
     * 而 helper 写的 tick 来自 wine 的 {@code GetTickCount()}（走 CLOCK_MONOTONIC，<b>不含</b>
     * 休眠）。两者相差的正好是设备累计休眠时长，在实测设备上是 3.8 天 —— 比这里的超时阈值大
     * 六个数量级，拿它们相减会让 helper 明明活着、UI 却永远显示「没接上」。
     * 于是改成：轮询线程看到 tick 变化就记下本机时刻，超过阈值没再变才算它不在了。
     */
    public boolean isConnected() {
        synchronized (lock) {
            if (mapping == null)
                return false;
            if (!mapping.isHelperReady())
                return false;
        }
        long seenAt = lastHelperTickAt;
        return seenAt != 0 && SystemClock.elapsedRealtime() - seenAt < HELPER_ALIVE_TIMEOUT_MS;
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    /* ---- 六个操作，与 wine taskmgr 进程页右键菜单一一对应 ---- */

    public void endProcess(int pid) {
        enqueue(new Pending(WfHelperShm.OP_END_PROCESS, pid, 0, ""));
    }

    public void endProcessTree(int pid) {
        enqueue(new Pending(WfHelperShm.OP_END_TREE, pid, 0, ""));
    }

    public void setPriority(int pid, int priorityClass) {
        enqueue(new Pending(WfHelperShm.OP_SET_PRIORITY, pid, priorityClass, ""));
    }

    public void setAffinity(int pid, int affinityMask) {
        enqueue(new Pending(WfHelperShm.OP_SET_AFFINITY, pid, affinityMask, ""));
    }

    public void bringToFront(int pid) {
        enqueue(new Pending(WfHelperShm.OP_BRING_TO_FRONT, pid, 0, ""));
    }

    /** 命令行（可带参数），交给容器侧 {@code ShellExecuteW} 起。 */
    public void newTask(@NonNull String commandLine) {
        enqueue(new Pending(WfHelperShm.OP_NEW_TASK, 0, 0, commandLine));
    }

    private void enqueue(@NonNull Pending pending) {
        synchronized (lock) {
            if (mapping == null) {
                try {
                    if (!attach()) {
                        logAttachFailureOnce();
                        dispatchResult(pending.opcode, pending.arg0, WfHelperShm.RESULT_TIMEOUT);
                        return;
                    }
                } catch (SHMDriverException e) {
                    logAttachFailureOnce();
                    dispatchResult(pending.opcode, pending.arg0, WfHelperShm.RESULT_TIMEOUT);
                    return;
                }
            }
        }
        queue.add(pending);
    }

    /* ------------------------------------------------------------------ */

    private void resetLoopState() {
        inFlight = null;
        inFlightSerial = 0;
        inFlightDeadline = 0;
        synced = false;
        handshakeSent = false;
        handshakeDeadline = 0;
        lastGeneration = -1;
        // HUD 的 tick 也重置：重新 attach 后要能立刻看到第一份新数据
        lastHudTick = 0;
        hudInvalidLogged = false;
        // 心跳也从头算：-1 不可能等于 helper 的真 tick，所以挂上后的第一次轮询就会重新打点
        lastHelperTick = -1;
        lastHelperTickAt = 0;
    }

    private void loop() {
        while (running) {
            WfHelperShm target;
            synchronized (lock) {
                target = mapping;
            }
            if (target == null)
                break;

            try {
                long now = SystemClock.elapsedRealtime();

                // 进程表：只在 helper 抬过 generation 之后才整表读一遍。helper 每秒发布一次，
                // 所以这里天然就是 1Hz，不用额外节流。
                int generation = target.procGeneration();
                if (generation != lastGeneration) {
                    List<WfHelperShm.Process> snapshot = target.readProcesses();
                    if (snapshot != null) {
                        lastGeneration = generation;
                        synchronized (lock) {
                            processes.clear();
                            processes.addAll(snapshot);
                        }
                        dispatchList(snapshot);
                    }
                }

                target.heartbeat();

                // helper 的心跳变了就记下本机时刻（判活只看这个，不比两侧绝对值，见 isConnected）
                int helperTick = target.helperTick();
                if (helperTick != lastHelperTick) {
                    lastHelperTick = helperTick;
                    lastHelperTickAt = now;
                }

                // HUD：写方是游戏进程里的 MangoHud 节点，不是 helper，所以与上面那套完全独立。
                // 只在写方 tick 真的变了才回调，避免每秒重复推同一份旧值。
                WfHelperShm.Hud hud = target.readHud();
                if (hud.valid && hud.tick != lastHudTick) {
                    if (lastHudTick == 0)
                        Log.i(TAG, "HUD first sample: fps=" + hud.fps
                                + " engine=" + WfHelperShm.engineName(hud.engine)
                                + " pid=" + hud.pid + " tick=" + hud.tick);
                    lastHudTick = hud.tick;
                    dispatchHud(hud);
                } else if (!hud.valid && lastHudTick == 0) {
                    // 只在从未读到过时打一次，避免轮询刷屏
                    if (!hudInvalidLogged) {
                        hudInvalidLogged = true;
                        Log.i(TAG, "HUD block not valid yet (writer has not published)");
                    }
                }

                pumpCommands(target, now);
            } catch (RuntimeException e) {
                Log.e(TAG, "Task helper poll failed.", e);
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * 命令槽的状态机：握手 → 下发 → 等 ack → 下一条。
     *
     * <p>单槽 + ack 而不是队列协议，是因为命令来自「人点按钮」，几分钟一条；这里排队只是
     * 让连点几下不互相覆盖 —— 同一时刻映射里最多只有一条命令。
     */
    private void pumpCommands(@NonNull WfHelperShm target, long now) {
        if (!synced) {
            if (target.isHandshakeDone()) {
                synced = true;
                handshakeSent = false;
                return;
            }
            if (!handshakeSent) {
                // helper 是后起的：不先对齐会话，第一条命令会被它当成"对不上会话的残留"丢掉。
                target.writeHandshake();
                handshakeSent = true;
                handshakeDeadline = now + HANDSHAKE_TIMEOUT_MS;
                return;
            }
            if (now > handshakeDeadline) {
                handshakeSent = false;
                // helper 不在，别把积压的命令一直压着 —— 全按超时回掉，UI 才有反馈。
                drainQueue(WfHelperShm.RESULT_TIMEOUT);
            }
            return;
        }

        if (inFlight != null) {
            if (target.isCommandAcked(inFlightSerial)) {
                Pending done = inFlight;
                inFlight = null;
                dispatchResult(done.opcode, done.arg0, target.ackResult());
            } else if (target.ackSession() != target.session()) {
                // helper 重启过：回到握手，别拿旧会话的 ack 当这次的结果。
                failInFlight();
                synced = false;
                handshakeSent = false;
            } else if (now > inFlightDeadline) {
                failInFlight();
                synced = false;
                handshakeSent = false;
            }
            return;
        }

        Pending next = queue.poll();
        if (next == null)
            return;

        inFlight = next;
        inFlightSerial = target.writeCommand(next.opcode, next.arg0, next.arg1, next.text);
        inFlightDeadline = now + COMMAND_TIMEOUT_MS;
    }

    private void failInFlight() {
        Pending failed = inFlight;
        inFlight = null;
        if (failed != null)
            dispatchResult(failed.opcode, failed.arg0, WfHelperShm.RESULT_TIMEOUT);
    }

    private void drainQueue(int result) {
        Pending item;
        while ((item = queue.poll()) != null)
            dispatchResult(item.opcode, item.arg0, result);
    }

    private void dispatchList(@NonNull List<WfHelperShm.Process> snapshot) {
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onProcessList(snapshot);
            });
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dispatch process list.", e);
        }
    }

    private void dispatchHud(@NonNull WfHelperShm.Hud hud) {
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onHud(hud);
            });
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dispatch hud.", e);
        }
    }

    private void dispatchResult(int opcode, int pid, int result) {
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onCommandResult(opcode, pid, result);
            });
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dispatch command result.", e);
        }
    }

    private void logAttachFailureOnce() {
        synchronized (lock) {
            if (attachFailureLogged)
                return;
            attachFailureLogged = true;
        }
        Log.w(TAG, "Task manager mapping unavailable, will retry: " + mappingPath);
    }
}
