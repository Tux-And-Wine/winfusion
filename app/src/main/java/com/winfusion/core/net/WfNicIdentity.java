package com.winfusion.core.net;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 一块「呈现给 Windows 的网卡」的固定身份：连接名、设备描述、PCI 号、驱动服务名、MAC。
 *
 * <p>这些都是不随网络变化的量 —— 换 WiFi、切蜂窝时只有地址、网关、DNS 在变，身份不变。
 * 所以它由设置页决定，启动时算一次，交给 {@link WfNetDriver} 反复使用。
 */
public final class WfNicIdentity {

    /** 没配 MAC（或配错了）时用的值：Intel 的 OUI，看着像一块真网卡，不是 02:00:00:00:00:00 那种占位符。 */
    public static final byte[] DEFAULT_MAC = { 0x00, 0x1b, 0x21, 0x3c, 0x4d, 0x5e };

    /** ipconfig 里 "Ethernet adapter 以太网" 的那个连接名。真机简体中文系统就是这个。 */
    public static final String DEFAULT_ALIAS = "以太网";

    private final String alias;
    private final String descr;
    private final String service;
    private final int vid;
    private final int did;
    private final int subsysVid;
    private final int subsysDid;
    private final int rev;
    private final byte[] mac;

    private WfNicIdentity(@NonNull String alias, @NonNull String descr, @NonNull String service,
                          int vid, int did, int subsysVid, int subsysDid, int rev, byte[] mac) {
        this.alias = alias;
        this.descr = descr;
        this.service = service;
        this.vid = vid;
        this.did = did;
        this.subsysVid = subsysVid;
        this.subsysDid = subsysDid;
        this.rev = rev;
        this.mac = mac;
    }

    /**
     * 按型号与 MAC 文本构造身份。
     *
     * @param preset  网卡型号
     * @param macText MAC 文本，可空；解析不出来就用 {@link #DEFAULT_MAC}
     */
    @NonNull
    public static WfNicIdentity of(@NonNull WfNicPreset preset, @Nullable String macText) {
        byte[] mac = parseMac(macText);
        return new WfNicIdentity(DEFAULT_ALIAS, preset.description(), preset.service(),
                preset.vid(), preset.did(), preset.subsysVid(), preset.subsysDid(), preset.rev(),
                mac != null ? mac : DEFAULT_MAC.clone());
    }

    /**
     * 解析 MAC 文本。接受 {@code 00:1B:21:3C:4D:5E}、{@code 00-1B-...} 与
     * {@code 001B213C4D5E} 三种写法（大小写都行）。
     *
     * @return 六个字节；长度不对、含非法字符或全零时返回 {@code null}
     */
    @Nullable
    public static byte[] parseMac(@Nullable String text) {
        if (text == null) return null;

        StringBuilder hex = new StringBuilder(12);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ':' || c == '-' || c == ' ' || c == '.') continue;
            if (Character.digit(c, 16) < 0) return null;
            hex.append(c);
        }
        if (hex.length() != 12) return null;

        byte[] mac = new byte[6];
        boolean allZero = true;
        for (int i = 0; i < 6; i++) {
            mac[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            if (mac[i] != 0) allZero = false;
        }
        /* 全零在 Windows 里代表「没有 MAC」，报上去比不报还怪。 */
        return allZero ? null : mac;
    }

    /** 连接名，ipconfig 里 "Ethernet adapter X" 的那个 X。 */
    @NonNull
    public String alias() {
        return alias;
    }

    /** 设备描述，GetAdaptersAddresses 的 Description 与「设备管理器」里那一行。 */
    @NonNull
    public String descr() {
        return descr;
    }

    /** 驱动服务名，WMI 的 ServiceName。 */
    @NonNull
    public String service() {
        return service;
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

    /** 六个字节的 MAC，调用方不要再改它。 */
    @NonNull
    public byte[] mac() {
        return mac;
    }
}
