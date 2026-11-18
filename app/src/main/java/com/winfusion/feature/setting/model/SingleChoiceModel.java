package com.winfusion.feature.setting.model;

import android.content.Context;

import androidx.annotation.ArrayRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.ElementCreator;
import com.winfusion.feature.setting.value.ConfigElement;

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
    private boolean rebuildPageOnChange;
    private Runnable afterValueChange;

    /**
     * 设置改值后的回调。对话框写入新值后立即调用，用于把同一页面里其它相关联的
     * 设置项一起调到合法状态（例如切换驱动类型后 Vulkan 字段要落到该类型的取值）。
     *
     * @param afterValueChange 回调，可为 null
     */
    public void setAfterValueChange(@Nullable Runnable afterValueChange) {
        this.afterValueChange = afterValueChange;
    }

    /**
     * 判断改值后是否需要重建整个页面。
     * <p>
     * 默认 false（只重绑可见项）。图形页的「驱动类型」要把值改成 true：
     * 换类型等于换一整套行，重绑只能更新已有行的内容，行本身不会增减。
     * </p>
     */
    public boolean isRebuildPageOnChange() {
        return rebuildPageOnChange;
    }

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

    @Override
    public void setValue(@NonNull ConfigElement value) {
        super.setValue(value);
        if (afterValueChange != null)
            afterValueChange.run();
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
     * 取某个值在界面上该显示的名字。
     * <p>
     * 动态选项与资源数组两种来源都认。对不上时原样返回值本身：老配置里存的值可能
     * 已经不在选项表里，显示原值比显示空白有用。
     * </p>
     *
     * @param context 取资源用
     * @param value   设置里存的值
     * @return 选项名
     */
    @NonNull
    public String getDisplayName(@NonNull Context context, @NonNull String value) {
        String[] names;
        String[] values;

        if (hasDynamicChoices()) {
            names = choiceNames;
            values = choiceValues;
        } else if (choiceNamesId != 0 && choiceValuesId != 0) {
            names = context.getResources().getStringArray(choiceNamesId);
            values = context.getResources().getStringArray(choiceValuesId);
        } else {
            return value;
        }

        for (int i = 0; i < values.length && i < names.length; i++) {
            if (values[i].equals(value))
                return names[i];
        }
        return value;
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
        private boolean rebuildPageOnChange;

        /**
         * 设置改值后是否重建整个页面（用于「改一项换一整套行」的开关型选项）。
         *
         * @param rebuildPageOnChange 是否重建
         * @return 构造器自身
         */
        @NonNull
        public Builder setRebuildPageOnChange(boolean rebuildPageOnChange) {
            this.rebuildPageOnChange = rebuildPageOnChange;
            return self();
        }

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
            SingleChoiceModel model = new SingleChoiceModel(labelKey, iconId, titleId, descriptionId,
                    flags, config, dataKey, defaultSourceType, detailsFormatter, elementCreator,
                    choiceNamesId, choiceValuesId, choiceNames, choiceValues, trailingButtons);
            model.rebuildPageOnChange = rebuildPageOnChange;
            return model;
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
