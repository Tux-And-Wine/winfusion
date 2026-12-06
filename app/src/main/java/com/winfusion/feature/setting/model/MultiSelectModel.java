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

    /**
     * “未选”占位值，就是界面上那个 {@code -all} 选项。
     * <p>
     * 它既不是任何真实频道名，也不会被拼进最终配置——只有两个用途：
     * 一是多选对话框里 {@code -all} 那一项的标识，
     * 二是表示“这项从来没被选过”（值缺失或为空）时的显示状态。
     * </p>
     */
    public static final String VALUE_DEFAULT = "-all";

    /**
     * “全开”占位值，就是界面上那个 {@code +all} 选项。
     * <p>
     * 与 {@link #VALUE_DEFAULT} 互斥，独占整个值，同样不是真实频道名。
     * </p>
     */
    public static final String VALUE_ALL = "+all";

    private final String[] choiceNames;
    private final String[] choiceValues;
    /** true = 纯多选模式：对话框里不显示 +all / -all 特殊项（HUD 显示项这类场景用）。 */
    private final boolean simpleMode;
    /** true = 允许输入列表里没有的自定义值（Wine 调试频道用）。 */
    private final boolean customValueAllowed;
    private final DetailsFormatter selfFormatter = element -> getFormattedDetails();

    protected MultiSelectModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                               int flags, @NonNull Config config, @NonNull String dataKey,
                               @NonNull Config.SourceType defaultSourceType,
                               @NonNull DetailsFormatter detailsFormatter,
                               @NonNull ElementCreator elementCreator,
                               @NonNull String[] choiceNames, @NonNull String[] choiceValues,
                               boolean simpleMode, boolean customValueAllowed) {

        super(labelKey, iconId, titleId, descriptionId, flags, config, dataKey, defaultSourceType,
                detailsFormatter, elementCreator);
        this.choiceNames = choiceNames;
        this.choiceValues = choiceValues;
        this.simpleMode = simpleMode;
        this.customValueAllowed = customValueAllowed;
    }

    /** 纯多选模式：不显示 +all / -all 特殊项。 */
    public boolean isSimpleMode() {
        return simpleMode;
    }

    /**
     * 是否允许输入列表里没有的自定义值。
     * <p>
     * 静态频道表不可能穷举 wine 的用法：版本之间会增删频道，而
     * {@code WINEDEBUG} 还接受 {@code 进程名:+频道} 这种限定到某个程序的写法，
     * 这些都不是固定表能覆盖的。
     * 允许自定义后，这些写法照样能选进去。
     * </p>
     *
     * @return 允许返回 true
     */
    public boolean isCustomValueAllowed() {
        return customValueAllowed;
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
     * <p>
     * 值缺失、为空，或存的就是 {@link #VALUE_DEFAULT} 时，统一返回只含
     * {@link #VALUE_DEFAULT} 的列表，三者含义相同——都是“这项没选过”，
     * 设置界面据此把 {@code -all} 那一项显示为选中。
     * </p>
     *
     * @return 选中的值列表，可能为空
     */
    @NonNull
    public List<String> getSelectedValues() {
        List<String> selected = new ArrayList<>();
        String value = getValue().getAsString();
        if (value == null || value.isEmpty()) {
            selected.add(VALUE_DEFAULT);
            return selected;
        }
        for (String item : value.split(",")) {
            if (!item.isBlank())
                selected.add(item.trim());
        }
        return selected;
    }

    /**
     * 当前是否为“未选”状态（没有指定任何具体频道，界面上只勾了 {@code -all}）。
     *
     * @return 是返回 true
     */
    public boolean isDefaultSelection() {
        List<String> selected = getSelectedValues();
        return selected.size() == 1 && VALUE_DEFAULT.equals(selected.get(0));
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
            return VALUE_DEFAULT;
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
        private boolean simpleMode = false;
        private boolean customValueAllowed = false;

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

        /**
         * 设为纯多选模式：对话框里不显示 +all / -all 特殊项，也没有 wine debug
         * 的确认弹窗。用于 HUD 显示项这类「本就不需要特殊项」的场景。
         *
         * @return 构造器自身
         */
        @NonNull
        public Builder setSimpleMode(boolean simpleMode) {
            this.simpleMode = simpleMode;
            return self();
        }

        /**
         * 允许输入列表里没有的自定义值。对话框会多出一个输入行，
         * 输入的串作为一个普通值参与选择与持久化。
         *
         * @return 构造器自身
         */
        @NonNull
        public Builder setCustomValueAllowed(boolean customValueAllowed) {
            this.customValueAllowed = customValueAllowed;
            return self();
        }

        @NonNull
        @Override
        public MultiSelectModel create() {
            return new MultiSelectModel(labelKey, iconId, titleId, descriptionId, flags, config,
                    dataKey, defaultSourceType, detailsFormatter, elementCreator, choiceNames,
                    choiceValues, simpleMode, customValueAllowed);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
