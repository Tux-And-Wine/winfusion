package com.winfusion.feature.content.model;

import androidx.annotation.NonNull;

import com.winfusion.core.adrenotools.AdrenoToolsDriver;

/**
 * 已导入的 adrenotools 驱动（模拟器格式 zip：meta.json + 驱动 .so）在列表里的条目。
 * <p>
 * 它不是 WFP 包，也不该借用 {@code WfpModel} 表达：那种做法要把清单塞进伪 {@code Wfp}，
 * 显示与详情都得靠前缀字符串拼凑，类型图标也会落到 {@code mesa_turnip} 上。
 * 这里直接持有解析后的清单，标题用包里的 name。
 */
public class AdrenoToolsDriverModel extends BaseContentModel {

    @NonNull
    private final AdrenoToolsDriver.Meta meta;

    public AdrenoToolsDriverModel(@NonNull AdrenoToolsDriver.Meta meta) {
        this.meta = meta;
    }

    @NonNull
    public AdrenoToolsDriver.Meta getMeta() {
        return meta;
    }
}
