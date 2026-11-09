package com.winfusion.core.wfp;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * wfp 组件类型。
 * <p>
 * 只有五类可安装的组件。{@code Unknown} 仅用于兜底：{@code info.json} 里的 {@code type}
 * 无法识别时落到这里，落盘路径会因为 id 为空串而缺少一级目录，因此安装阶段应直接拒绝。
 * </p>
 */
public enum WfpType {

    Wine("wine"),
    Box64("box64"),

    // fex (arm64ec)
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
