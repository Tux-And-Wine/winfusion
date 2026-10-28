package com.winfusion.core.net;

import androidx.annotation.NonNull;

/**
 * 内置的网卡型号。数值取自真机（PCI 数据库里查得到），用来填 {@code net.shm} 的 pnp 块，
 * 最终由 wbemprox 拼成 Windows 看到的 {@code PNPDeviceID}、厂商名与驱动服务名。
 *
 * <p>为什么要有这张表：不填的话 wbemprox 会退回硬编码的 {@code VEN_8086&DEV_100E}
 * （QEMU 的 e1000）加 "The Wine Project"，两个凑一起就是明摆着的虚拟机指纹。
 *
 * <p>{@code code()} 是存进配置文件的稳定字符串，改名会读不出旧配置，别动。
 */
public enum WfNicPreset {

    /** 常见于 300 系主板板载网卡。 */
    IntelI219V("intel_i219v", 0x8086, 0x15B8, 0x8086, 0x0000, 0x00, "e1i65x64",
            "Intel(R) Ethernet Connection I219-V"),

    /** 2.5G 网卡，常见于 500 系主板。 */
    IntelI225V("intel_i225v", 0x8086, 0x15F3, 0x8086, 0x0000, 0x03, "e2fnexpress",
            "Intel(R) Ethernet Controller I225-V"),

    /** 消费级主板与笔记本上极常见的有线网卡。 */
    RealtekRtl8168("realtek_rtl8168", 0x10EC, 0x8168, 0x10EC, 0x0123, 0x15, "rt640x64",
            "Realtek PCIe GbE Family Controller");

    private final String code;
    private final int vid;
    private final int did;
    private final int subsysVid;
    private final int subsysDid;
    private final int rev;
    private final String service;
    private final String descr;

    WfNicPreset(@NonNull String code, int vid, int did, int subsysVid, int subsysDid, int rev,
                @NonNull String service, @NonNull String descr) {
        this.code = code;
        this.vid = vid;
        this.did = did;
        this.subsysVid = subsysVid;
        this.subsysDid = subsysDid;
        this.rev = rev;
        this.service = service;
        this.descr = descr;
    }

    @NonNull
    public String code() {
        return code;
    }

    public int vid() {
        return vid;
    }

    public int did() {
        return did;
    }

    public int subsysVid() {
        return subsysVid;
    }

    public int subsysDid() {
        return subsysDid;
    }

    public int rev() {
        return rev;
    }

    /** Windows 里的驱动服务名，例如 {@code e1i65x64}。 */
    @NonNull
    public String service() {
        return service;
    }

    /** 设备描述，就是 Windows 里「设备管理器」与 ipconfig 显示的那一行。 */
    @NonNull
    public String description() {
        return descr;
    }

    /**
     * 根据配置里存的字符串取型号。
     *
     * <p>认不出来时退回 {@link #IntelI219V} 而不是抛异常：配置可能是被手改过、
     * 或者来自删掉过某个型号的旧版本，那种情况下用默认型号继续跑比让整套网络起不来要好。
     */
    @NonNull
    public static WfNicPreset from(@NonNull String code) {
        for (WfNicPreset preset : values())
            if (preset.code.equals(code))
                return preset;
        return IntelI219V;
    }
}
