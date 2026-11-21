package com.winfusion.feature.taskmanager.shm;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 任务管理器「共享文件映射」的宿主侧参考实现。
 *
 * <p>契约见 wine 源码树里的 {@code programs/winfusionhelper/wf_helper.h} —— 那边是权威定义，
 * 这里只是它的 Java 版本。两侧任何一处布局改动，必须同时改两边，并跑一遍
 * {@link #layoutSelfCheck()}。
 *
 * <p>两个方向：
 * <ul>
 *     <li><b>进程表</b>（helper 写、宿主读）：helper 用 {@code proc_seq} 做 seqlock，
 *     这边读前后各取一次序号，相等才认（见 {@link #readProcesses()}）。</li>
 *     <li><b>命令槽</b>（宿主写、helper 读）：单槽 + ack，不是队列。命令由人按按钮触发，
 *     几分钟一条，所以走「写一条 → 等 ack 回来 → 再写下一条」。见
 *     {@link #writeCommand} / {@link #isCommandAcked}。</li>
 * </ul>
 *
 * <p>⚠ 本类不管线程。调用方（{@link WfHelperDriver}）把所有访问放在同一条轮询线程上，
 * 这是刻意的：映射一旦 unmap 之后再访问就是野内存（不是抛异常，是崩进程），
 * 而「只在一条线程上碰」是唯一能在不加锁的情况下保证这一点的方式。
 */
public final class WfHelperShm implements AutoCloseable {

    /* ---- ABI 常量，必须与 wf_helper.h 逐条一致 ---- */

    public static final int MAGIC = 0x31484657;      /* 'W''F''H''1' */
    public static final int VERSION = 1;
    public static final int SIZE = 65536;

    public static final int MAX_PROCESSES = 256;
    public static final int PROC_STRIDE = 128;
    public static final int PROC_NAME_SIZE = 64;
    public static final int CMD_TEXT_SIZE = 192;

    private static final int OFF_MAGIC = 0x00;
    private static final int OFF_VERSION = 0x04;
    private static final int OFF_SIZE = 0x08;
    private static final int OFF_FLAGS = 0x0C;
    private static final int OFF_PROC_SEQ = 0x10;
    private static final int OFF_PROC_TICK = 0x14;
    private static final int OFF_PROC_PID = 0x18;   /* helper 的 pid：宿主不读，留作布局对照 */
    private static final int OFF_PROC_COUNT = 0x1C;
    private static final int OFF_PROC_GEN = 0x20;
    private static final int OFF_PROC_FLAGS = 0x24;
    private static final int OFF_HOST_TICK = 0x28;
    private static final int OFF_HOST_PID = 0x2C;
    private static final int OFF_HOST_SESSION = 0x30;
    private static final int OFF_HOST_FLAGS = 0x34;
    private static final int OFF_HOST_CAPS = 0x38;

    private static final int OFF_CMD = 0x40;

    private static final int CMD_SESSION = 0x00;
    private static final int CMD_SERIAL = 0x04;
    private static final int CMD_OPCODE = 0x08;
    private static final int CMD_ARG0 = 0x0C;
    private static final int CMD_ARG1 = 0x10;
    private static final int CMD_ARG2 = 0x14;
    private static final int CMD_ACK_SESSION = 0x18;
    private static final int CMD_ACK_SERIAL = 0x1C;
    private static final int CMD_RESULT = 0x20;
    private static final int CMD_ACK_TICK = 0x24;   /* helper 回 ack 的时刻：宿主不读，留作布局对照 */
    private static final int CMD_TEXT = 0x40;

    private static final int PR_PID = 0x00;
    private static final int PR_PRIORITY = 0x04;
    private static final int PR_AFFINITY = 0x08;
    private static final int PR_FLAGS = 0x0C;
    private static final int PR_THREADS = 0x10;
    private static final int PR_SESSION = 0x14;
    private static final int PR_MEMORY = 0x20;
    private static final int PR_CPUTIME = 0x28;
    private static final int PR_SYSTEM_AFFINITY = 0x30;
    private static final int PR_NAME = 0x40;

    /** 进程表基址：头 + 命令槽。与 wf_helper.h 的 {@code WF_OFF_PROCS} 同式。 */
    public static final int OFF_PROCS = OFF_CMD + 256;

    /* ---- HUD 块：MangoHud（容器内 unix 侧）写、宿主读 ----
     *
     * 这一块与进程表/命令槽互不相干：写方是游戏进程里的 MangoHud 节点，不是
     * winfusionhelper.exe；用的也是自己的 seq，不参与 proc_seq 那套。
     *
     * 布局以 MangoHud 仓库的 src/winfusion_hud.c 为准，那边是权威定义。 */

    /** HUD 块在映射里的偏移。取进程表之后，64KB 里还余 28KB。 */
    private static final int OFF_HUD = 0x9000;

    private static final int HUD_TICK = 0x04;
    private static final int HUD_FPS = 0x08;
    private static final int HUD_FRAMETIME = 0x0C;
    private static final int HUD_ENGINE = 0x10;
    private static final int HUD_ENGINE_VER = 0x14;
    private static final int HUD_APP_VERSION = 0x18;
    private static final int HUD_PID = 0x1C;
    private static final int HUD_FLAGS = 0x20;
    private static final int HUD_GPU_NAME = 0x24;
    private static final int HUD_GPU_NAME_SIZE = 48;
    /** HUD 块实际用到的字节数，宿主建映射时按它整体清零。 */
    private static final int HUD_BLOCK_SIZE = HUD_GPU_NAME + HUD_GPU_NAME_SIZE;

    /** HUD 块里有有效数据。 */
    public static final int HUD_FLAG_VALID = 0x00000001;

    /**
     * MangoHud 的 {@code EngineTypes} 值，顺序与 MangoHud {@code src/overlay.h} 的枚举一致。
     * <p>
     * 这是跨仓库契约：那边的枚举一改，这里必须跟着改，否则显示的 API 名会错位。
     * </p>
     */
    public static final int ENGINE_UNKNOWN = 0;
    public static final int ENGINE_OPENGL = 1;
    public static final int ENGINE_VULKAN = 2;
    public static final int ENGINE_DXVK = 3;
    public static final int ENGINE_VKD3D = 4;
    public static final int ENGINE_DAMAVAND = 5;
    public static final int ENGINE_ZINK = 6;
    public static final int ENGINE_WINED3D = 7;
    public static final int ENGINE_FERAL3D = 8;
    public static final int ENGINE_TOGL = 9;
    public static final int ENGINE_GAMESCOPE = 10;
    public static final int ENGINE_SDL = 11;

    private static final String[] ENGINE_NAMES = {
            "Unknown", "OpenGL", "VULKAN", "DXVK", "VKD3D", "DAMAVAND",
            "ZINK", "WINED3D", "Feral3D", "ToGL", "GAMESCOPE", "SDL"
    };

    /**
     * 取引擎的显示名。
     *
     * @param engine 映射里读出来的枚举值
     * @return 显示名；越界时返回 {@code Unknown}
     */
    @NonNull
    public static String engineName(int engine) {
        if (engine < 0 || engine >= ENGINE_NAMES.length)
            return ENGINE_NAMES[ENGINE_UNKNOWN];
        return ENGINE_NAMES[engine];
    }

    /** 一次 HUD 采样。{@code valid == false} 时其余字段无意义。 */
    public static final class Hud {
        /** 这一份是不是有效的（有写方、且不是半更新的）。 */
        public boolean valid;
        /** 帧率。 */
        public float fps;
        /** 单帧毫秒。 */
        public float frametime;
        /** 引擎枚举，见 {@code ENGINE_*}。 */
        public int engine;
        /** 引擎版本，{@code major<<16 | minor<<8 | patch}；0 表示没有。 */
        public int engineVersion;
        /** 应用程序版本（MangoHud 从 VkApplicationInfo 读到的值）；0 表示没有。 */
        public int appVersion;
        /** 写方的进程 ID。 */
        public int pid;
        /** 写方自己的 tick，用来判「还在写」。 */
        public int tick;
        /** GPU 型号（每帧随采样写入，空串表示没读到）。 */
        public String gpuName = "";
    }

    public static final int FLAG_HELPER_READY = 0x00000001;
    public static final int FLAG_HOST_READY = 0x00000002;

    public static final int PROC_WOW64 = 0x00000001;
    public static final int PROC_64BIT = 0x00000002;
    /**
     * 该进程有一个可见顶层无主窗口被 wineserver 判为 hung（超过 5 秒没取消息、也没阻塞在
     * 自己的消息队列上）。等同 {@code IsHungAppWindow}，也就是 wine taskmgr 应用页的
     * "Not Responding"。helper 侧聚合到进程级，见 {@link Process#isNotResponding()}。
     */
    public static final int PROC_NOT_RESPONDING = 0x00000004;

    public static final int CAP_LIST = 0x00000001;
    public static final int CAP_END = 0x00000002;
    public static final int CAP_END_TREE = 0x00000004;
    public static final int CAP_PRIORITY = 0x00000008;
    public static final int CAP_AFFINITY = 0x00000010;
    public static final int CAP_BRING_FRONT = 0x00000020;
    public static final int CAP_NEW_TASK = 0x00000040;
    public static final int CAPS_V1 = CAP_LIST | CAP_END | CAP_END_TREE
            | CAP_PRIORITY | CAP_AFFINITY | CAP_BRING_FRONT | CAP_NEW_TASK;

    public static final int OP_NONE = 0;
    public static final int OP_END_PROCESS = 1;
    public static final int OP_END_TREE = 2;
    public static final int OP_SET_PRIORITY = 3;
    public static final int OP_SET_AFFINITY = 4;
    public static final int OP_BRING_TO_FRONT = 5;
    public static final int OP_NEW_TASK = 6;

    public static final int RESULT_OK = 0;
    public static final int RESULT_FAILED = 1;
    public static final int RESULT_NOT_FOUND = 2;
    public static final int RESULT_BAD_ARGS = 3;
    public static final int RESULT_UNSUPPORTED = 4;
    public static final int RESULT_STALE = 5;
    /** 宿主侧自造：等到超时也没见到 ack。不是 helper 的回码。 */
    public static final int RESULT_TIMEOUT = -1;

    public static final int PRIO_REALTIME = 0x00000100;
    public static final int PRIO_HIGH = 0x00000080;
    public static final int PRIO_ABOVE_NORMAL = 0x00008000;
    public static final int PRIO_NORMAL = 0x00000020;
    public static final int PRIO_BELOW_NORMAL = 0x00004000;
    public static final int PRIO_IDLE = 0x00000040;

    /**
     * 一条进程记录。字段与 {@code struct wf_helper_proc} 对齐。
     *
     * <p>类名与 {@code android.os.Process} 同名：本类作为成员类型会遮蔽同名的单类型 import，
     * 所以本文件里要用平台那个 Process 时只能写全限定名，import 进来是无效的。
     */
    public static final class Process {
        public int pid;
        public int priority;
        public int affinity;
        public int systemAffinity;
        public int flags;
        public int threads;
        public int session;
        public long memory;
        public long cpuTime;
        public String name = "";

        public boolean isWow64() {
            return (flags & PROC_WOW64) != 0;
        }

        /**
         * 程序无响应。
         *
         * <p>口径是窗口级的（{@code IsHungAppWindow}），helper 把它聚合到了进程级：只要有
         * 一个可见的顶层无主窗口处于 hung，这个进程就算无响应。所以「窗口还没建出来的进程」
         * 永远是 false —— 卡死在启动阶段的进程看起来是正常的，这与 taskmgr 应用页一致
         * （它也只列有窗口的进程）。
         */
        public boolean isNotResponding() {
            return (flags & PROC_NOT_RESPONDING) != 0;
        }
    }

    private final RandomAccessFile file;
    private final FileChannel channel;
    private final MappedByteBuffer map;
    private final byte[] scratch = new byte[PROC_NAME_SIZE];

    /** 宿主会话号：每次 attach 换一个，用来让 helper 认出「对面是新起的宿主」。 */
    private final int session;
    /** 已下发（或正在下发）的序号；0 表示这一轮还没发过命令。 */
    private int serial;

    public WfHelperShm(@NonNull Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);

        file = new RandomAccessFile(path.toFile(), "rw");
        channel = file.getChannel();

        // 固定长度：长度不符就重建。老文件可能来自别的版本，布局对不上。
        if (channel.size() != SIZE) {
            channel.truncate(0);
            file.setLength(SIZE);
        }

        map = channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE);
        map.order(ByteOrder.LITTLE_ENDIAN);

        session = newSession();

        // 整块清干净再写自己的东西。**不能只清 OFF_CMD 以后的**：映射文件只在长度不符时
        // 才重建，等长的旧文件是原地复用的，于是上一轮留下的 proc_flags（HELPER_READY）、
        // proc_tick、proc_gen、proc_count 和新的一模一样地"看起来是有效的"——
        // 宿主会在 helper 还没起来时先读出一份陈旧的进程表、并且误判成"已连接"
        // （心跳检查能挡住大部分，但"上一次是几秒前退出的"这种刚好落在阈值内）。
        // 清零本身不会打断已打开的 helper：它只在 wf_open() 时校验一次头，
        // 校验失败就 500ms 后重试，等我们写完 MAGIC 自然就能开。
        // HUD 块必须一起清：等长的旧文件会原样复用，上一次运行留下的 VALID/fps
        // 会让宿主在容器刚启动、写方还没发布时先显示一帧旧数据；如果这次没开
        // 安卓 HUD，那个 VALID 甚至永远不会被新写方覆盖。
        int zeroEnd = Math.max(OFF_PROCS + MAX_PROCESSES * PROC_STRIDE,
                OFF_HUD + HUD_BLOCK_SIZE);
        for (int off = 0; off < zeroEnd; off += 4) {
            map.putInt(off, 0);
        }

        map.putInt(OFF_MAGIC, MAGIC);
        map.putInt(OFF_VERSION, VERSION);
        map.putInt(OFF_SIZE, SIZE);
        map.putInt(OFF_FLAGS, FLAG_HOST_READY);
        // 必须写全限定名：本文件下面那个内部类就叫 Process，成员类型会遮蔽同名的 import
        map.putInt(OFF_HOST_PID, android.os.Process.myPid());
        map.putInt(OFF_HOST_TICK, nowMs());
        map.putInt(OFF_HOST_SESSION, session);
        map.putInt(OFF_HOST_FLAGS, FLAG_HOST_READY);
        map.putInt(OFF_HOST_CAPS, CAPS_V1);
        map.putInt(OFF_CMD + CMD_SESSION, session);
        serial = 0;
    }

    /** 自检：确认这块内存确实是我们理解的那个布局。 */
    public boolean layoutSelfCheck() {
        return map.getInt(OFF_MAGIC) == MAGIC
                && map.getInt(OFF_VERSION) == VERSION
                && map.getInt(OFF_SIZE) == SIZE;
    }

    public int session() {
        return session;
    }

    public int ackSession() {
        return map.getInt(OFF_CMD + CMD_ACK_SESSION);
    }

    public int ackSerial() {
        return map.getInt(OFF_CMD + CMD_ACK_SERIAL);
    }

    public int ackResult() {
        return map.getInt(OFF_CMD + CMD_RESULT);
    }

    /** helper 还活着吗：心跳在动就算活着（它每发布一次进程表就刷一次 tick）。 */
    public boolean isHelperReady() {
        return (map.getInt(OFF_PROC_FLAGS) & FLAG_HELPER_READY) != 0;
    }

    public int procGeneration() {
        return map.getInt(OFF_PROC_GEN);
    }

    /**
     * 读一次 HUD 采样。
     *
     * <p>不用 seqlock：容器里可能有多个进程同时写这一块，seqlock 要求写方独占序号，
     * 多写方会把序号互相覆盖。写方改成「清 VALID → 写数据 → 置 VALID」，这里在
     * 读字段前后各取一次 FLAGS/TICK：前后都 VALID 且 tick 没变，才认为这一帧自洽。
     * </p>
     *
     * <p>注意「有效」有两层：这里的 {@link Hud#valid} 只表示读到的这一帧自洽，
     * 不代表写方还活着 —— 写方退出后映射里还留着最后一次的值。判断还在不在写，
     * 要看 {@link Hud#tick} 有没有在变（驱动那边记的是本地时刻）。
     * </p>
     *
     * @return 这一次读到的东西；没有写方写过时 {@code valid == false}
     */
    @NonNull
    public Hud readHud() {
        Hud hud = new Hud();

        // 不用 seqlock：容器里可能有多个进程同时写这一块（explorer / helper / 游戏进程
        // 各一份 MangoHud），seqlock 要求写方独占序号，多写方会把序号互相覆盖，
        // 一旦某个进程停在奇数上宿主就永远读不到。写方改成「清 VALID → 写数据 → 置 VALID」，
        // 这里读前后各取一次 FLAGS/TICK，保证中间没有开始新的一帧。
        if ((map.getInt(OFF_HUD + HUD_FLAGS) & HUD_FLAG_VALID) == 0)
            return hud;

        int tick = map.getInt(OFF_HUD + HUD_TICK);
        float fps = map.getFloat(OFF_HUD + HUD_FPS);
        float frametime = map.getFloat(OFF_HUD + HUD_FRAMETIME);
        int engine = map.getInt(OFF_HUD + HUD_ENGINE);
        int engineVersion = map.getInt(OFF_HUD + HUD_ENGINE_VER);
        int appVersion = map.getInt(OFF_HUD + HUD_APP_VERSION);
        int pid = map.getInt(OFF_HUD + HUD_PID);

        // GPU 型号：定长 C 字符串，逐字节找 0 结尾，避免把未初始化的尾巴读进去
        // （写入方保证 0 结尾，这里再兜底一次边界）。
        byte[] gpuBytes = new byte[HUD_GPU_NAME_SIZE];
        for (int i = 0; i < HUD_GPU_NAME_SIZE; i++)
            gpuBytes[i] = map.get(OFF_HUD + HUD_GPU_NAME + i);
        int gpuLen = 0;
        while (gpuLen < gpuBytes.length && gpuBytes[gpuLen] != 0)
            gpuLen++;
        String gpuName = new String(gpuBytes, 0, gpuLen, StandardCharsets.UTF_8);

        // 读字段期间写方可能清掉 VALID 并开始下一帧：tick 变了或 VALID 没了，
        // 这份数据就是新旧混合的，直接丢弃，下一轮轮询再读。
        if ((map.getInt(OFF_HUD + HUD_FLAGS) & HUD_FLAG_VALID) == 0
                || map.getInt(OFF_HUD + HUD_TICK) != tick)
            return hud;

        hud.valid = true;
        hud.fps = fps;
        hud.frametime = frametime;
        hud.engine = engine;
        hud.engineVersion = engineVersion;
        hud.appVersion = appVersion;
        hud.pid = pid;
        hud.tick = tick;
        hud.gpuName = gpuName;
        return hud;
    }

    /** helper 的心跳（它每次发布进程表都会刷）。用它判对面还在不在，光看 READY 位不够。 */
    public int helperTick() {
        return map.getInt(OFF_PROC_TICK);
    }

    /** 宿主自己的心跳值，便于对照。 */
    public int hostTick() {
        return map.getInt(OFF_HOST_TICK);
    }

    /**
     * 宿主心跳的当前值。
     *
     * <p><b>它只跟宿主自己写的那些 tick 同一时基，跟 helper 写的 {@code proc_tick} 不是</b>：
     * 这里用的是 {@code SystemClock.elapsedRealtime()}（CLOCK_BOOTTIME，含设备休眠），
     * 而 helper 那边是 wine 的 {@code GetTickCount()}（CLOCK_MONOTONIC，不含休眠），
     * 两者相差设备累计休眠时长（实测设备上 3.8 天）。所以**不要**拿它去减 {@link #helperTick()}，
     * 判 helper 活没活只能看 {@link #helperTick()} 还在不在变化（见 {@code WfHelperDriver}）。
     */
    public static int nowMs() {
        return (int) (SystemClock.elapsedRealtime() & 0xFFFFFFFFL);
    }

    /**
     * 握手：把会话号写进命令槽并把序号归零。helper 看到「会话变了 + 序号为 0」
     * 会把 ack 追平到同一会话，之后宿主才敢发第一条命令。
     *
     * <p>不这么做的话有真实竞态：helper 还停在旧会话上时，宿主直接发 serial=1，
     * helper 会把它当成「对不上会话的残留命令」判成 {@link #RESULT_STALE} 丢掉 ——
     * 用户点下去的第一下就白点了。
     */
    public void writeHandshake() {
        map.putInt(OFF_CMD + CMD_SERIAL, 0);
        map.putInt(OFF_CMD + CMD_SESSION, session);
        serial = 0;
        map.putInt(OFF_HOST_TICK, nowMs());
    }

    /** 会话对齐完成了吗（helper 已认这个会话，且当前没有未确认的命令）。 */
    public boolean isHandshakeDone() {
        return ackSession() == session && map.getInt(OFF_CMD + CMD_SERIAL) == 0;
    }

    /**
     * 下发一条命令。会先把载荷写全、过一道屏障，最后才抬 {@code serial} ——
     * 顺序与 PE 侧的读法严格对称（它先读载荷、再读 serial）。
     *
     * @return 本次使用的序号（供 {@link #isCommandAcked} 比对）
     */
    public int writeCommand(int opcode, int arg0, int arg1, @NonNull String text) {
        int off = OFF_CMD;
        map.putInt(off + CMD_SESSION, session);
        map.putInt(off + CMD_OPCODE, opcode);
        map.putInt(off + CMD_ARG0, arg0);
        map.putInt(off + CMD_ARG1, arg1);
        map.putInt(off + CMD_ARG2, 0);
        writeText(off + CMD_TEXT, text);
        map.putInt(OFF_HOST_TICK, nowMs());

        serial++;
        map.putInt(off + CMD_SERIAL, serial);
        return serial;
    }

    /** 这条命令被吃掉了没有。 */
    public boolean isCommandAcked(int wantedSerial) {
        return wantedSerial != 0
                && ackSession() == session
                && ackSerial() == wantedSerial;
    }

    /**
     * 读一份进程表快照。
     *
     * <p>seqlock：helper 发布前把 {@code proc_seq} 变奇、发布完再变偶。这里前后各取一次
     * 序号，只有「两次相等且为偶」才认；否则这一轮不更新，等下一轮。
     *
     * @return 稳定快照；helper 正在写时返回 null（调用方保留上一轮结果）
     */
    @Nullable
    public List<Process> readProcesses() {
        int seq0 = map.getInt(OFF_PROC_SEQ);
        if ((seq0 & 1) != 0) return null;            // helper 正在写，这一轮跳过

        int count = map.getInt(OFF_PROC_COUNT);
        if (count < 0 || count > MAX_PROCESSES) count = 0;

        List<Process> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int base = OFF_PROCS + i * PROC_STRIDE;
            Process process = new Process();
            process.pid = map.getInt(base + PR_PID);
            process.priority = map.getInt(base + PR_PRIORITY);
            process.affinity = map.getInt(base + PR_AFFINITY);
            process.systemAffinity = map.getInt(base + PR_SYSTEM_AFFINITY);
            process.flags = map.getInt(base + PR_FLAGS);
            process.threads = map.getInt(base + PR_THREADS);
            process.session = map.getInt(base + PR_SESSION);
            process.memory = map.getLong(base + PR_MEMORY);
            process.cpuTime = map.getLong(base + PR_CPUTIME);
            process.name = readName(base + PR_NAME);
            out.add(process);
        }

        if (map.getInt(OFF_PROC_SEQ) != seq0) return null;   // 中途被写了，丢弃
        return out;
    }

    /** 宿主心跳。容器侧可据此判断宿主还在不在。 */
    public void heartbeat() {
        map.putInt(OFF_HOST_TICK, nowMs());
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
        }
        try {
            file.close();
        } catch (IOException ignored) {
        }
        unmap(map);
    }

    /* ------------------------------------------------------------------ */

    private void writeText(int off, @NonNull String text) {
        byte[] bytes;
        int limit = CMD_TEXT_SIZE - 1;
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= limit) {
            bytes = raw;
        } else {
            bytes = new byte[limit];
            System.arraycopy(raw, 0, bytes, 0, limit);
        }
        for (int i = 0; i < CMD_TEXT_SIZE; i++) {
            map.put(off + i, i < bytes.length ? bytes[i] : (byte) 0);
        }
    }

    @NonNull
    private String readName(int off) {
        for (int i = 0; i < PROC_NAME_SIZE; i++) {
            scratch[i] = map.get(off + i);
            if (scratch[i] == 0) {
                return new String(scratch, 0, i, StandardCharsets.US_ASCII);
            }
        }
        return new String(scratch, StandardCharsets.US_ASCII);
    }

    private static int newSession() {
        int value = (int) (SystemClock.elapsedRealtime() & 0x7FFFFFFFL);
        return value == 0 ? 1 : value;
    }

    /**
     * 尽早释放映射。Android 上 MappedByteBuffer 只能等 GC，若在「频繁开关任务管理器」
     * 的场景会积压，用反射直接 cleaner 掉。失败无所谓（JDK 内部类名可能变），退化成等 GC。
     */
    @SuppressWarnings("all")
    private static void unmap(ByteBuffer buffer) {
        if (buffer == null) return;
        try {
            Method cleaner = buffer.getClass().getMethod("cleaner");
            cleaner.setAccessible(true);
            Object c = cleaner.invoke(buffer);
            if (c != null) {
                c.getClass().getMethod("clean").invoke(c);
            }
        } catch (Throwable ignored) {
            // 拿不到 cleaner 就算了，交给 GC
        }
    }
}
