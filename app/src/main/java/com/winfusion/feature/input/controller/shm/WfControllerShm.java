package com.winfusion.feature.input.controller.shm;

import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 手柄「共享文件映射」的宿主侧参考实现。
 *
 * <p>契约见 dlls/winfusion_gamepad/wf_gamepad.h（wine 源码树内）—— 那边是权威定义，
 * 这里只是它的 Java 版本。
 * 两侧任何一处布局改动，必须同时改两边，并跑一遍 {@link #layoutSelfCheck()}。
 *
 * <p>用法（每帧发布一次即可，不必等状态变化）：
 * <pre>
 *   WfControllerShm shm = new WfControllerShm(shmPath, true);
 *   // 状态方向：每帧调用
 *   shm.publish(slot, true, buttons, hat, lx, ly, rx, ry, lt, rt);
 *   // 震动方向：~16ms 轮询一次
 *   if (shm.pollRumble(slot, rumble)) vibrator.vibrate(...);
 *   // 退出时
 *   shm.close();
 * </pre>
 *
 * <p>注意别把它放在每帧 new —— 映射建立一次、复用，否则 MappedByteBuffer
 * 的 GC 释放会跟不上。
 */
public final class WfControllerShm implements AutoCloseable {

    /* ---- ABI 常量，必须与 wine 侧的 wf_gamepad.h 一致 ---- */
    public static final int MAGIC = 0x43474657;
    public static final int VERSION = 1;
    public static final int SIZE = 4096;
    public static final int MAX_CONTROLLERS = 4;

    private static final int OFF_MAGIC = 0;
    private static final int OFF_VERSION = 4;
    private static final int OFF_SIZE = 8;
    private static final int OFF_COUNT = 12;
    private static final int OFF_HOST_SEQ = 16;
    private static final int OFF_RUMBLE_SEQ = 20;
    private static final int OFF_HOST_TICK = 24;
    private static final int OFF_HOST_PID = 28;
    private static final int OFF_HOST_FLAGS = 32;
    private static final int OFF_STATES = 64;
    private static final int STATE_STRIDE = 64;
    private static final int OFF_RUMBLES = 320;
    private static final int RUMBLE_STRIDE = 32;

    private static final int ST_ID = 0;
    private static final int ST_CONNECTED = 4;
    private static final int ST_BUTTONS = 8;
    private static final int ST_HAT = 12;
    private static final int ST_LX = 16;
    private static final int ST_LY = 20;
    private static final int ST_RX = 24;
    private static final int ST_RY = 28;
    private static final int ST_LT = 32;
    private static final int ST_RT = 36;

    private static final int RM_ID = 0;
    private static final int RM_LEFT = 4;
    private static final int RM_RIGHT = 8;
    private static final int RM_DURATION = 12;
    private static final int RM_SEQ = 16;

    public static final int FLAG_VIRTUAL = 0x00000001;
    public static final int FLAG_READY = 0x00000002;

    /** 震动回读结果（复用同一个实例，避免每帧分配）。 */
    public static final class Rumble {
        public int id;
        /** 左右马达：XInput 的 wLeftMotorSpeed/wRightMotorSpeed 原值，0..65535。 */
        public int left;
        public int right;
        public int durationMs;
    }

    /** 按键位，与 wf_gamepad.h 的 WF_XB_* 一一对应（= XInput 的 wButtons）。 */
    public static final int BTN_DPAD_UP = 0x0001;
    public static final int BTN_DPAD_DOWN = 0x0002;
    public static final int BTN_DPAD_LEFT = 0x0004;
    public static final int BTN_DPAD_RIGHT = 0x0008;
    public static final int BTN_START = 0x0010;
    public static final int BTN_BACK = 0x0020;
    public static final int BTN_LEFT_THUMB = 0x0040;
    public static final int BTN_RIGHT_THUMB = 0x0080;
    public static final int BTN_LEFT_SHOULDER = 0x0100;
    public static final int BTN_RIGHT_SHOULDER = 0x0200;
    public static final int BTN_GUIDE = 0x0400;
    public static final int BTN_A = 0x1000;
    public static final int BTN_B = 0x2000;
    public static final int BTN_X = 0x4000;
    public static final int BTN_Y = 0x8000;

    private final RandomAccessFile file;
    private final FileChannel channel;
    private final MappedByteBuffer map;
    private final int[] lastRumbleSeq = new int[MAX_CONTROLLERS];

    public WfControllerShm(Path path, boolean virtualControllerSupported) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);

        file = new RandomAccessFile(path.toFile(), "rw");
        channel = file.getChannel();

        // 固定长度：长度不符就重建（旧文件可能来自别的版本）
        if (channel.size() != SIZE) {
            channel.truncate(0);
            file.setLength(SIZE);
        }

        map = channel.map(FileChannel.MapMode.READ_WRITE, 0, SIZE);
        map.order(ByteOrder.LITTLE_ENDIAN);

        // 先清状态再亮标志：文件是从上一轮沿用下来的（大小没变就不会重建），
        // 残留的 connected / hat / 轴会让新会话凭空出现一只"按着键的手柄"——
        // 上一轮如果是被系统杀掉或崩溃收尾的，没人来得及发布断开与归中。
        // 清理期间把 host_seq 置奇（写入中），PE 侧的 seqlock 读到奇数会退回
        // 上一帧、不会把半清状态当成一次稳定快照；清完置 0（偶数＝稳定，全 0＝
        // 无手柄）。FLAG_READY 在下面的头块里最后写，就绪之前 PE 一律当映射不可用。
        map.putInt(OFF_HOST_SEQ, 1);
        for (int i = 0; i < MAX_CONTROLLERS; i++) {
            int stateBase = OFF_STATES + i * STATE_STRIDE;
            for (int o = 0; o < STATE_STRIDE; o += 4)
                map.putInt(stateBase + o, 0);
            int rumbleBase = OFF_RUMBLES + i * RUMBLE_STRIDE;
            for (int o = 0; o < RUMBLE_STRIDE; o += 4)
                map.putInt(rumbleBase + o, 0);
        }
        map.putInt(OFF_HOST_SEQ, 0);

        map.putInt(OFF_MAGIC, MAGIC);
        map.putInt(OFF_VERSION, VERSION);
        map.putInt(OFF_SIZE, SIZE);
        map.putInt(OFF_COUNT, MAX_CONTROLLERS);
        map.putInt(OFF_HOST_PID, Process.myPid());
        map.putInt(OFF_HOST_SEQ, 0);
        map.putInt(OFF_RUMBLE_SEQ, 0);
        map.putInt(OFF_HOST_TICK, nowMs());
        map.putInt(OFF_HOST_FLAGS,
                FLAG_READY | (virtualControllerSupported ? FLAG_VIRTUAL : 0));
    }

    /**
     * 发布一个 slot 的状态。
     *
     * <p>seqlock：先把 host_seq 变奇（表示写入中），写完再 +1 回偶。
     * PE 侧读前后各取一次序号，相等才认。因此这里**不要**在写块中间
     * 抛出异常或提前 return。
     */
    public void publish(int index, boolean connected, int buttons, int hat,
                        int lx, int ly, int rx, int ry, int lt, int rt) {
        checkIndex(index);

        int base = OFF_STATES + index * STATE_STRIDE;
        int seq = map.getInt(OFF_HOST_SEQ);

        map.putInt(OFF_HOST_SEQ, seq + 1);      // 奇：写入中

        map.putInt(base + ST_ID, index);
        map.putInt(base + ST_CONNECTED, connected ? 1 : 0);
        map.putInt(base + ST_BUTTONS, buttons & 0xFFFF);
        map.putInt(base + ST_HAT, hat);
        map.putInt(base + ST_LX, clampAxis(lx));
        map.putInt(base + ST_LY, clampAxis(ly));
        map.putInt(base + ST_RX, clampAxis(rx));
        map.putInt(base + ST_RY, clampAxis(ry));
        map.putInt(base + ST_LT, clampTrigger(lt));
        map.putInt(base + ST_RT, clampTrigger(rt));
        map.putInt(OFF_HOST_TICK, nowMs());

        map.putInt(OFF_HOST_SEQ, seq + 2);      // 偶：稳定
    }

    /** 断开某 slot（手柄拔了 / Activity 停了）。 */
    public void setDisconnected(int index) {
        checkIndex(index);
        int base = OFF_STATES + index * STATE_STRIDE;
        int seq = map.getInt(OFF_HOST_SEQ);
        map.putInt(OFF_HOST_SEQ, seq + 1);
        map.putInt(base + ST_CONNECTED, 0);
        map.putInt(base + ST_BUTTONS, 0);
        map.putInt(base + ST_HAT, 0);
        map.putInt(base + ST_LX, 0);
        map.putInt(base + ST_LY, 0);
        map.putInt(base + ST_RX, 0);
        map.putInt(base + ST_RY, 0);
        map.putInt(base + ST_LT, 0);
        map.putInt(base + ST_RT, 0);
        map.putInt(OFF_HOST_SEQ, seq + 2);
    }

    /**
     * 轮询震动。仅当该 slot 的 seq 变化时才返回 true 并填充 out。
     *
     * @return 有新震动值
     */
    public boolean pollRumble(int index, Rumble out) {
        checkIndex(index);

        int base = OFF_RUMBLES + index * RUMBLE_STRIDE;
        int seq = map.getInt(base + RM_SEQ);
        if (seq == lastRumbleSeq[index]) return false;
        lastRumbleSeq[index] = seq;

        out.id = map.getInt(base + RM_ID);
        out.left = map.getInt(base + RM_LEFT);
        out.right = map.getInt(base + RM_RIGHT);
        out.durationMs = map.getInt(base + RM_DURATION);
        return true;
    }

    /** 宿主心跳：容器侧可据此判断宿主是否还活着。 */
    public void heartbeat() {
        map.putInt(OFF_HOST_TICK, nowMs());
    }

    /** 自检：确认这块内存确实是我们理解的那个布局。 */
    public boolean layoutSelfCheck() {
        return map.getInt(OFF_MAGIC) == MAGIC
                && map.getInt(OFF_VERSION) == VERSION
                && map.getInt(OFF_SIZE) == SIZE
                && map.getInt(OFF_COUNT) == MAX_CONTROLLERS;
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

    private static void checkIndex(int index) {
        if (index < 0 || index >= MAX_CONTROLLERS) {
            throw new IllegalArgumentException("controller index out of range: " + index);
        }
    }

    private static int clampAxis(int v) {
        return Math.max(-32768, Math.min(32767, v));
    }

    private static int clampTrigger(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int nowMs() {
        return (int) (SystemClock.elapsedRealtime() & 0xFFFFFFFFL);
    }

    /**
     * 尽早释放映射。Android 上 MappedByteBuffer 只能等 GC，若在
     * 「频繁重建 Launcher」的场景会积压，用反射直接 cleaner 掉。
     * 失败无所谓（JDK 内部类名可能变），退化成等 GC。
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
