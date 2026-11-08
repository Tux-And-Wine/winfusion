package com.winfusion.feature.content.model;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.WfpType;

/**
 * 随 APK 内置的组件版本在列表中的条目。
 * <p>
 * 它<b>不是</b> wfp 包：没有 {@code info.json}、没有压缩包，只是为了让内置版本能与
 * 用户导入的包出现在同一个筛选列表里、并参与选中而存在的占位条目。选中即写配置，
 * 不触发任何解压。
 * </p>
 */
public class BuiltinContentModel extends BaseContentModel {

    private final String id;
    private final WfpType wfpType;

    public BuiltinContentModel(@NonNull String id, @NonNull WfpType wfpType) {
        this.id = id;
        this.wfpType = wfpType;
    }

    /**
     * 写进容器/快捷方式配置的取值：内置版本号，或 {@code Constants.BUILTIN_DX_WRAPPER}。
     */
    @NonNull
    public String getId() {
        return id;
    }

    /**
     * 该条目归入哪一类组件，用于筛选。
     */
    @NonNull
    public WfpType getWfpType() {
        return wfpType;
    }
}
