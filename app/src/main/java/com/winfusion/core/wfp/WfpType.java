package com.winfusion.core.wfp;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * wfp 组件类型。
 * <p>
 * 可安装的组件按「解压产物落在哪」分类。{@code Unknown} 仅用于兜底：{@code info.json}
 * 里的 {@code type} 无法识别时落到这里，落盘路径会因为 id 为空串而缺少一级目录，
 * 因此安装阶段应直接拒绝。
 * </p>
 */
public enum WfpType {

    Wine("wine"),
    Box64("box64"),

    /**
     * wowbox64：box64 的 32 位 wow64 后端（PE DLL），ARM64EC 下与 {@link #FEX} 的
     * {@code libwow64fex.dll} 二选一。它有独立的版本线（如 {@code wowbox64-0.4.1}），
     * 所以单独成类，不与 fex 包混装。
     */
    WowBox64("wowbox64"),

    /**
     * box64ec：box64 的 64 位 ARM64EC 后端（PE DLL），ARM64EC 下与 {@link #FEX} 的
     * {@code libarm64ecfex.dll} 二选一。独立版本线（{@code box64ec-0.4.5} 这类），
     * 与 {@link #WowBox64} 一样是 box64 的产物，但负责的是 64 位那一层。
     */
    Box64EC("box64ec"),

    // fex (arm64ec)：libarm64ecfex.dll + libwow64fex.dll，同一批发布物
    FEX("fex"),

    // directx wrapper
    DXVK("dxvk"),
    VKD3D("vkd3d"),

    // graphics driver
    Mesa("mesa"),

    Unknown("");

    private final String id;

    WfpType(@NonNull String id) {
        this.id = id;
    }

    @NonNull
    public String getId() {
        return id;
    }

    @NonNull
    public static WfpType fromId(@NonNull String id) {
        WfpType[] types = WfpType.values();
        for (WfpType type : types) {
            if (Objects.equals(type.id, id))
                return type;
        }
        return Unknown;
    }
}
