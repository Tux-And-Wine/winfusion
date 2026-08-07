package com.winfusion.feature.setting.model;

import androidx.annotation.ArrayRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.ElementCreator;

import java.util.ArrayList;
import java.util.List;

/**
 * 单选设置项模型类。
 * <p>
 * 选项来源两种：资源数组（{@link #choiceNamesId}/{@link #choiceValuesId}）或
 * 动态字符串数组（{@link #choiceNames}/{@link #choiceValues}），动态数组优先。
 * </p>
 */
public class SingleChoiceModel extends SavableModel {

    private final int choiceNamesId;
    private final int choiceValuesId;
    private String[] choiceNames;
    private String[] choiceValues;
    private final List<TrailingButton> trailingButtons;

    protected SingleChoiceModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                                int flags, @NonNull Config config, @NonNull String dataKey,
                                @NonNull Config.SourceType defaultSourceType,
                                @NonNull DetailsFormatter detailsFormatter,
                                @NonNull ElementCreator elementCreator,
                                @ArrayRes int choiceNamesId, @ArrayRes int choiceValuesId,
                                @Nullable String[] choiceNames, @Nullable String[] choiceValues,
                                @NonNull List<TrailingButton> trailingButtons) {

        super(labelKey, iconId, titleId, descriptionId, flags, config, dataKey, defaultSourceType,
                detailsFormatter, elementCreator);
        this.choiceNamesId = choiceNamesId;
        this.choiceValuesId = choiceValuesId;
        this.choiceNames = choiceNames;
        this.choiceValues = choiceValues;
        this.trailingButtons = trailingButtons;
    }

    /**
     * 获取选项名称的资源 id。动态选项时返回 0。
     */
    @ArrayRes
    public int getChoiceNamesId() {
        return choiceNamesId;
    }

    /**
     * 获取选项值的资源 id。动态选项时返回 0。
     */
    @ArrayRes
    public int getChoiceValuesId() {
        return choiceValuesId;
    }

    /**
     * 获取动态选项名称，未设置时返回 null。
     */
    @Nullable
    public String[] getChoiceNames() {
        return choiceNames;
    }

    /**
     * 获取动态选项值，未设置时返回 null。
     */
    @Nullable
    public String[] getChoiceValues() {
        return choiceValues;
    }

    /**
     * 当前是否为动态选项。
     */
    public boolean hasDynamicChoices() {
        return choiceNames != null && choiceValues != null;
    }

    /**
     * 更新动态选项。
     *
     * @param choiceNames  新的选项名称数组
     * @param choiceValues 新的选项值数组
     */
    public void setDynamicChoices(@NonNull String[] choiceNames, @NonNull String[] choiceValues) {
        this.choiceNames = choiceNames;
        this.choiceValues = choiceValues;
    }

    /**
     * 获取行尾操作按钮列表，可能为空。
     */
    @NonNull
    public List<TrailingButton> getTrailingButtons() {
        return trailingButtons;
    }

    /**
     * 行尾操作按钮：图标 + 点击回调。
     */
    public static class TrailingButton {

        @DrawableRes
        private final int iconRes;
        private final String contentDescription;
        private final Runnable onClick;

        public TrailingButton(@DrawableRes int iconRes, @NonNull Runnable onClick) {
            this(iconRes, null, onClick);
        }

        public TrailingButton(@DrawableRes int iconRes, @Nullable String contentDescription,
                              @NonNull Runnable onClick) {
            this.iconRes = iconRes;
            this.contentDescription = contentDescription;
            this.onClick = onClick;
        }

        @DrawableRes
        public int getIconRes() {
            return iconRes;
        }

        @Nullable
        public String getContentDescription() {
            return contentDescription;
        }

        @NonNull
        public Runnable getOnClick() {
            return onClick;
        }
    }

    public static class Builder extends SavableModel.Builder<SingleChoiceModel, Builder> {

        private int choiceNamesId;
        private int choiceValuesId;
        private String[] choiceNames;
        private String[] choiceValues;
        private List<TrailingButton> trailingButtons = new ArrayList<>();

        /**
         * @see SavableModel.Builder#Builder(String, String, Config)
         */
        public Builder(@NonNull String labelKey, @NonNull String dataKey, @NonNull Config config) {
            super(labelKey, dataKey, config);
        }

        /**
         * @see SavableModel.Builder#Builder(String, Config)
         */
        public Builder(@NonNull String key, @NonNull Config config) {
            super(key, config);
        }

        /**
         * 设置该项的选项名称资源 id。
         * 必须是 array 资源。
         *
         * @param choiceNamesId 资源 id
         * @return 构造器自身
         */
        @NonNull
        public Builder setChoiceNamesId(@ArrayRes int choiceNamesId) {
            this.choiceNamesId = choiceNamesId;
            return self();
        }

        /**
         * 设置该项的选项值资源 id。
         * 必须是 array 资源。
         *
         * @param choiceValuesId 资源 id
         * @return 构造器自身
         */
        @NonNull
        public Builder setChoiceValuesId(@ArrayRes int choiceValuesId) {
            this.choiceValuesId = choiceValuesId;
            return self();
        }

        /**
         * 设置动态选项名称。设置后优先于资源数组。
         *
         * @param choiceNames 选项名称数组
         * @return 构造器自身
         */
        @NonNull
        public Builder setChoiceNames(@NonNull String[] choiceNames) {
            this.choiceNames = choiceNames;
            return self();
        }

        /**
         * 设置动态选项值。设置后优先于资源数组。
         *
         * @param choiceValues 选项值数组
         * @return 构造器自身
         */
        @NonNull
        public Builder setChoiceValues(@NonNull String[] choiceValues) {
            this.choiceValues = choiceValues;
            return self();
        }

        /**
         * 设置行尾操作按钮。
         *
         * @param trailingButtons 按钮列表
         * @return 构造器自身
         */
        @NonNull
        public Builder setTrailingButtons(@NonNull List<TrailingButton> trailingButtons) {
            this.trailingButtons = trailingButtons;
            return self();
        }

        @NonNull
        @Override
        public SingleChoiceModel create() {
            return new SingleChoiceModel(labelKey, iconId, titleId, descriptionId, flags, config,
                    dataKey, defaultSourceType, detailsFormatter, elementCreator, choiceNamesId,
                    choiceValuesId, choiceNames, choiceValues, trailingButtons);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
