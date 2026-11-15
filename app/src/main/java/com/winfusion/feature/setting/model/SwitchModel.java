package com.winfusion.feature.setting.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.model.common.BooleanElementCreator;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.ElementCreator;
import com.winfusion.feature.setting.value.ConfigElement;

/**
 * 开关设置项模型类。
 */
public class SwitchModel extends BaseSwitchModel {

    private Runnable afterValueChange;

    protected SwitchModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                          int flags, @NonNull Config config, @NonNull String dataKey,
                          @NonNull Config.SourceType defaultSourceType,
                          @NonNull DetailsFormatter detailsFormatter,
                          @NonNull ElementCreator elementCreator) {

        super(labelKey, iconId, titleId, descriptionId, flags, config, dataKey, defaultSourceType,
                detailsFormatter, elementCreator);
    }

    /**
     * 设置改值后的回调。开关被拨动、新值写入配置后立即调用。
     * <p>
     * 用于「这个开关决定同一页面里另外几项能不能改」的场景：总开关一关，
     * 就要把下面那一组项标成禁用（见 {@link BaseModel#setDisabled(boolean)}）。
     * 与 {@code SingleChoiceModel} 的同名回调一致，写值之后才触发，
     * 所以回调里读到的已经是新值。
     * </p>
     *
     * @param afterValueChange 回调，可为 null
     */
    public void setAfterValueChange(@Nullable Runnable afterValueChange) {
        this.afterValueChange = afterValueChange;
    }

    @Override
    public void setValue(@NonNull ConfigElement value) {
        super.setValue(value);
        if (afterValueChange != null)
            afterValueChange.run();
    }

    /**
     * 恢复默认值同样要触发回调：长按恢复默认绕过了 {@link #setValue}，
     * 不补这一下，总开关被恢复成默认之后同页其它项的禁用态不会跟着变。
     */
    @Override
    public void resetToDefault() {
        super.resetToDefault();
        if (afterValueChange != null)
            afterValueChange.run();
    }

    public static class Builder extends BaseSwitchModel.Builder<SwitchModel, Builder> {

        /**
         * @see SavableModel.Builder#Builder(String, String, Config)
         */
        public Builder(@NonNull String labelKey, @NonNull String dataKey, @NonNull Config config) {
            super(labelKey, dataKey, config);
            elementCreator = BooleanElementCreator.INSTANCE;
        }

        /**
         * @see SavableModel.Builder#Builder(String, Config)
         */
        public Builder(@NonNull String key, @NonNull Config config) {
            super(key, config);
            elementCreator = BooleanElementCreator.INSTANCE;
        }

        @NonNull
        @Override
        public SwitchModel create() {
            return new SwitchModel(labelKey, iconId, titleId, descriptionId, flags, config, dataKey,
                    defaultSourceType, detailsFormatter, elementCreator);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
