package com.winfusion.feature.setting.model;

import static com.winfusion.feature.setting.model.Constants.INVALID_RES_ID;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.value.ConfigElement;

/**
 * 安卓 HUD 设置页里的预览块模型。
 *
 * <p>不是设置项，不存数据：它只占二级页面底部的一个列表位，渲染时由 ViewHolder
 * 现读 HUD 的显示项配置，画出一份假数据的预览图。配置变化后列表整体重绘
 * （{@code notifyAllItemsChanged}），预览随之刷新。</p>
 */
public class HudPreviewModel extends BaseModel {

    private final Config config;
    private final Config.SourceType sourceType;

    protected HudPreviewModel(@NonNull String labelKey, @NonNull Config config,
                              @NonNull Config.SourceType sourceType) {
        super(labelKey, INVALID_RES_ID, INVALID_RES_ID, INVALID_RES_ID, 0);
        this.config = config;
        this.sourceType = sourceType;
    }

    /**
     * 现读布局样式（"vertical" / "horizontal"）。值缺失按竖式。
     */
    @NonNull
    public String getStyle() {
        ConfigElement element = config.get(sourceType).get(SettingKeys.ContainerDisplayAndroidHudStyle.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.ContainerDisplayAndroidHudStyle.key());
        String value = element == null ? null : element.getAsString();
        return value == null ? "vertical" : value;
    }

    /**
     * 现读背景不透明度（0~100）。
     */
    public int getBgAlpha() {
        ConfigElement element = config.get(sourceType).get(SettingKeys.ContainerDisplayAndroidHudBgAlpha.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.ContainerDisplayAndroidHudBgAlpha.key());
        return element == null ? 50 : element.getAsInt();
    }

    /**
     * 现读某行标签颜色（#RRGGBB）。
     */
    @NonNull
    public String getLabelColor(@NonNull String rowName) {
        return getColorValue(labelKeyFor(rowName, true));
    }

    /**
     * 现读某行内容颜色（#RRGGBB）。
     */
    @NonNull
    public String getValueColor(@NonNull String rowName) {
        return getColorValue(labelKeyFor(rowName, false));
    }

    @NonNull
    private static SettingKeys labelKeyFor(@NonNull String rowName, boolean label) {
        switch (rowName.toLowerCase(java.util.Locale.ROOT)) {
            case "cpu": return label ? SettingKeys.ContainerDisplayAndroidHudLabelCpuColor
                    : SettingKeys.ContainerDisplayAndroidHudValueCpuColor;
            case "gpu": return label ? SettingKeys.ContainerDisplayAndroidHudLabelGpuColor
                    : SettingKeys.ContainerDisplayAndroidHudValueGpuColor;
            case "ram": return label ? SettingKeys.ContainerDisplayAndroidHudLabelRamColor
                    : SettingKeys.ContainerDisplayAndroidHudValueRamColor;
            case "fps": return label ? SettingKeys.ContainerDisplayAndroidHudLabelFpsColor
                    : SettingKeys.ContainerDisplayAndroidHudValueFpsColor;
            case "api": return label ? SettingKeys.ContainerDisplayAndroidHudLabelApiColor
                    : SettingKeys.ContainerDisplayAndroidHudValueApiColor;
            case "battery": return label ? SettingKeys.ContainerDisplayAndroidHudLabelBatteryColor
                    : SettingKeys.ContainerDisplayAndroidHudValueBatteryColor;
            case "temp": return label ? SettingKeys.ContainerDisplayAndroidHudLabelTempColor
                    : SettingKeys.ContainerDisplayAndroidHudValueTempColor;
            case "time": return label ? SettingKeys.ContainerDisplayAndroidHudLabelTimeColor
                    : SettingKeys.ContainerDisplayAndroidHudValueTimeColor;
            default: return label ? SettingKeys.ContainerDisplayAndroidHudLabelFpsColor
                    : SettingKeys.ContainerDisplayAndroidHudValueFpsColor;
        }
    }

    @NonNull
    private String getColorValue(@NonNull SettingKeys key) {
        ConfigElement element = config.get(sourceType).get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        return element == null ? "" : element.getAsString();
    }

    /**
     * 现读显示项配置（逗号分隔的小写名字）。值缺失或空串时返回「全部显示」。
     */
    @NonNull
    public String getItems() {
        ConfigElement element = config.get(sourceType).get(SettingKeys.ContainerDisplayAndroidHudItems.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.ContainerDisplayAndroidHudItems.key());
        String value = element == null ? null : element.getAsString();
        return value == null ? "" : value;
    }

    public static class Builder extends BaseModel.Builder<HudPreviewModel, Builder> {

        private final Config config;
        private final Config.SourceType sourceType;

        public Builder(@NonNull String labelKey, @NonNull Config config,
                       @NonNull Config.SourceType sourceType) {
            super(labelKey);
            this.config = config;
            this.sourceType = sourceType;
        }

        @NonNull
        @Override
        public HudPreviewModel create() {
            return new HudPreviewModel(labelKey, config, sourceType);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
