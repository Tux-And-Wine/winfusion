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
    TaskManager(4),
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
