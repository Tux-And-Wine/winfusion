package com.winfusion.feature.setting.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.ElementCreator;
import com.winfusion.feature.setting.model.common.StringElementCreator;

import java.util.ArrayList;
import java.util.List;

/**
 * 多选设置项模型类。
 * <p>
 * 数据以逗号分隔的字符串形式持久化，例如 {@code "fixme,err,warn"}。
 * 点击后由对话框提供带搜索的多选列表。
 * </p>
 */
public class MultiSelectModel extends SavableModel {

    private final String[] choiceNames;
    private final String[] choiceValues;
    private final DetailsFormatter selfFormatter = element -> getFormattedDetails();

    protected MultiSelectModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                               int flags, @NonNull Config config, @NonNull String dataKey,
                               @NonNull Config.SourceType defaultSourceType,
                               @NonNull DetailsFormatter detailsFormatter,
                               @NonNull ElementCreator elementCreator,
                               @NonNull String[] choiceNames, @NonNull String[] choiceValues) {

        super(labelKey, iconId, titleId, descriptionId, flags, config, dataKey, defaultSourceType,
                detailsFormatter, elementCreator);
        this.choiceNames = choiceNames;
        this.choiceValues = choiceValues;
    }

    @NonNull
    @Override
    public DetailsFormatter getDetailsFormatter() {
        return selfFormatter;
    }

    /**
     * 获取选项名称。
     *
     * @return 选项名称数组
     */
    @NonNull
    public String[] getChoiceNames() {
        return choiceNames;
    }

    /**
     * 获取选项值。
     *
     * @return 选项值数组
     */
    @NonNull
    public String[] getChoiceValues() {
        return choiceValues;
    }

    /**
     * 获取当前已选中的值列表。
     *
     * @return 选中的值列表，可能为空
     */
    @NonNull
    public List<String> getSelectedValues() {
        List<String> selected = new ArrayList<>();
        String value = getValue().getAsString();
        if (value == null || value.isEmpty()) {
            selected.add("-all");
            return selected;
        }
        for (String item : value.split(",")) {
            if (!item.isBlank())
                selected.add(item.trim());
        }
        return selected;
    }

    /**
     * 设置选中的值列表。
     *
     * @param selectedValues 选中的值列表
     */
    public void setSelectedValues(@NonNull List<String> selectedValues) {
        List<String> filtered = new ArrayList<>();
        for (String value : selectedValues) {
            if (!value.isBlank())
                filtered.add(value.trim());
        }
        setValue(elementCreator.create(String.join(",", filtered)));
    }

    /**
     * 判断某个值是否被选中。
     *
     * @param value 值
     * @return 选中返回 true
     */
    public boolean isSelected(@NonNull String value) {
        return getSelectedValues().contains(value);
    }

    /**
     * 格式化当前选中项，将值映射为选项名称后拼接。
     *
     * @return 格式化后的字符串
     */
    @NonNull
    public String getFormattedDetails() {
        List<String> selected = getSelectedValues();
        if (selected.isEmpty())
            return "-all";
        List<String> names = new ArrayList<>();
        for (String value : selected) {
            String name = value;
            for (int i = 0; i < choiceValues.length && i < choiceNames.length; i++) {
                if (choiceValues[i].equals(value)) {
                    name = choiceNames[i];
                    break;
                }
            }
            names.add(name);
        }
        return String.join(", ", names);
    }

    public static class Builder extends SavableModel.Builder<MultiSelectModel, Builder> {

        private String[] choiceNames = new String[0];
        private String[] choiceValues = new String[0];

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
         * 设置选项名称。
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
         * 设置选项值。
         *
         * @param choiceValues 选项值数组
         * @return 构造器自身
         */
        @NonNull
        public Builder setChoiceValues(@NonNull String[] choiceValues) {
            this.choiceValues = choiceValues;
            return self();
        }

        @NonNull
        @Override
        public MultiSelectModel create() {
            return new MultiSelectModel(labelKey, iconId, titleId, descriptionId, flags, config,
                    dataKey, defaultSourceType, detailsFormatter, elementCreator, choiceNames,
                    choiceValues);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
