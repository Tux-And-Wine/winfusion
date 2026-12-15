package com.winfusion.feature.hud.shm;

import androidx.annotation.NonNull;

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

/**
 * 安卓侧 HUD 的共享映射（宿主侧）。
 *
 * <p>这块映射只服务 {@code WfHudDriver} 与容器里的 MangoHud 节点，和任务管理器的
 * {@code helper.shm} 完全分开：写方不同（图形进程里的 MangoHud，不是
 * winfusionhelper.exe）、生命周期不同、布局也不同，放在一块映射里只会让两套协议
 * 互相绑死。</p>
 *
 * <p>布局以 MangoHud 仓库的 {@code src/winfusion_hud.c} 为准，这里只是它的 Java
 * 版本；任何布局改动必须两边一起改，并跑一遍 {@link #layoutSelfCheck()}。</p>
 *
 * <p>文件由宿主建在 rootfs 的 {@code usr/tmp} 下（只有 MangoHud 这个 unix 消费方，
 * 不要求 PE 侧通过 {@code C:} 路径打开），容器侧只打开已有文件。写方可能有多个图形进程，所以不用
 * seqlock，而是「先清 VALID、写完数据、再置 VALID」；读方前后各看一次 VALID/TICK
 * 判断这一帧是否自洽。本类不管线程，调用方 {@link WfHudDriver} 把访问都放在同一条
 * 轮询线程上。</p>
 */
public final class WfHudShm implements AutoCloseable {

    /* ---- ABI 常量：必须与 mangohud-bionic/src/winfusion_hud.c 一致 ---- */

    /** 布局标识，内存里是 'W''F''H''2'。 */
    public static final int MAGIC = 0x32484657;
    public static final int VERSION = 1;
    /** 一块一页就够，HUD 数据只占 0x40~0x90。 */
    public static final int SIZE = 4096;

    private static final int OFF_MAGIC = 0x00;
    private static final int OFF_VERSION = 0x04;
    private static final int OFF_SIZE = 0x08;
    private static final int OFF_HOST_FLAGS = 0x0C;

    /** HUD 数据块在文件里的偏移。 */
    private static final int OFF_HUD = 0x40;

    private static final int HUD_TICK = 0x00;
    private static final int HUD_FPS = 0x04;
    private static final int HUD_FRAMETIME = 0x08;
    private static final int HUD_ENGINE = 0x0C;
    private static final int HUD_ENGINE_VER = 0x10;
    private static final int HUD_APP_VERSION = 0x14;
    private static final int HUD_PID = 0x18;
    private static final int HUD_FLAGS = 0x1C;
    private static final int HUD_GPU_NAME = 0x20;
    private static final int HUD_GPU_NAME_SIZE = 48;

    /** 宿主已经建好映射。写方目前只校验头部的 MAGIC/VERSION/SIZE，不依赖这个位。 */
    private static final int FLAG_HOST_READY = 0x00000001;

    /** HUD 块里有有效数据。 */
    public static final int HUD_FLAG_VALID = 0x00000001;

    /**
     * MangoHud 的 {@code EngineTypes} 值，顺序与 MangoHud {@code src/overlay.h} 的枚举一致。
     * 这是跨仓库契约：那边的枚举一改，这里必须跟着改。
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

    /** 取引擎的显示名；越界时返回 {@code Unknown}。 */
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

    private final RandomAccessFile file;
    private final FileChannel channel;
    private final MappedByteBuffer map;

    public WfHudShm(@NonNull Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);

        file = new RandomAccessFile(path.toFile(), "rw");
        channel = file.getChannel();

        // 长度不符就重建；等长的旧文件原地复用，所以下面必须整块清零。
        if (channel.size() != SIZE) {
            channel.truncate(0);
            file.setLength(SIZE);
        }

        map = channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE);
        map.order(ByteOrder.LITTLE_ENDIAN);

        // 上一轮留下的 VALID/fps 会让宿主在写方还没发布时先显示一帧旧数据。
        for (int off = 0; off < SIZE; off += 4)
            map.putInt(off, 0);

        map.putInt(OFF_MAGIC, MAGIC);
        map.putInt(OFF_VERSION, VERSION);
        map.putInt(OFF_SIZE, SIZE);
        map.putInt(OFF_HOST_FLAGS, FLAG_HOST_READY);
    }

    /** 自检：确认这块内存确实是我们理解的那个布局。 */
    public boolean layoutSelfCheck() {
        return map.getInt(OFF_MAGIC) == MAGIC
                && map.getInt(OFF_VERSION) == VERSION
                && map.getInt(OFF_SIZE) == SIZE;
    }

    /**
     * 读一次 HUD 采样。
     *
     * <p>不用 seqlock：容器里可能有多个进程同时写这一块，seqlock 要求写方独占序号，
     * 多写方会把序号互相覆盖。写方用「清 VALID → 写数据 → 置 VALID」，这里读字段
     * 前后各取一次 FLAGS/TICK：前后都 VALID 且 tick 没变，才认为这一帧自洽。</p>
     *
     * <p>{@link Hud#valid} 只表示读到的这一帧自洽，不代表写方还活着；写方退出后映射里
     * 还留着最后一次的值。判断还在不在写，要看 {@link Hud#tick} 有没有在变。</p>
     */
    @NonNull
    public Hud readHud() {
        Hud hud = new Hud();

        if ((map.getInt(OFF_HUD + HUD_FLAGS) & HUD_FLAG_VALID) == 0)
            return hud;

        int tick = map.getInt(OFF_HUD + HUD_TICK);
        float fps = map.getFloat(OFF_HUD + HUD_FPS);
        float frametime = map.getFloat(OFF_HUD + HUD_FRAMETIME);
        int engine = map.getInt(OFF_HUD + HUD_ENGINE);
        int engineVersion = map.getInt(OFF_HUD + HUD_ENGINE_VER);
        int appVersion = map.getInt(OFF_HUD + HUD_APP_VERSION);
        int pid = map.getInt(OFF_HUD + HUD_PID);

        byte[] gpuBytes = new byte[HUD_GPU_NAME_SIZE];
        for (int i = 0; i < HUD_GPU_NAME_SIZE; i++)
            gpuBytes[i] = map.get(OFF_HUD + HUD_GPU_NAME + i);
        int gpuLen = 0;
        while (gpuLen < gpuBytes.length && gpuBytes[gpuLen] != 0)
            gpuLen++;
        String gpuName = new String(gpuBytes, 0, gpuLen, StandardCharsets.UTF_8);

        // 读字段期间写方可能清掉 VALID 并开始下一帧：tick 变了或 VALID 没了就丢弃。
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

    /**
     * 尽早释放映射。Android 上 MappedByteBuffer 只能等 GC，频繁开关 HUD 时会积压；
     * 用反射直接 cleaner 掉，拿不到就退化成等 GC。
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
        }
    }
}
