package com.winfusion.core.shm;

public enum SHMDriverType {

    /**
     * MIDI 合成器。
     * <p>
     * 合成器已改为 rootfs 里的独立 fluidsynth 进程（不再走共享内存 + JNI），
     * 本机不再提供该驱动；协议编号保留，避免与旧客户端混淆。
     * </p>
     */
    MIDISynth(1),
    GameController(3),
    /**
     * 旧任务管理器驱动（{@code TaskManagerDriver}）的编号。
     * <p>
     * 任务管理器已改为「文件映射 + 容器侧 winfusionhelper.exe」直通，不再走 socket + 驱动申请，
     * 本机不再提供该驱动；编号保留，避免与旧客户端混淆。
     * </p>
     */
    TaskManager(4),
    /**
     * rootfs 里的 {@code open} 程序：容器内点开的链接（winebrowser 转发过来）。
     * <p>
     * 客户端是 bionic-rootfs 的 {@code usr/bin/open}，本身不带 JNI，只把整串目标写进
     * 共享内存；服务端是本驱动。协议见 {@code shm/drivers/open_driver.h}。
     * </p>
     */
    Open(5),
    Unknown(-1);

    private final int value;

    SHMDriverType(int value) {
        this.value = value;
    }

    public int getValue() {
        return value;
    }

    public static SHMDriverType fromValue(int value) {
        SHMDriverType[] types = SHMDriverType.values();
        for (SHMDriverType t : types) {
            if (t.getValue() == value)
                return t;
        }
        return Unknown;
    }
}
