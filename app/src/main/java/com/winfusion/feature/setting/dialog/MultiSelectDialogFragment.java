package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogMultiSelectBinding;
import com.winfusion.databinding.ListItemMultiSelectBinding;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.utils.SimpleTextWatcher;

import java.util.ArrayList;
import java.util.List;

public class MultiSelectDialogFragment extends BaseDialogFragment {

    private static final String VALUE_ALL = MultiSelectModel.VALUE_ALL;
    private static final String VALUE_NONE = MultiSelectModel.VALUE_DEFAULT;

    private MultiSelectModel model;
    private DialogMultiSelectBinding binding;
    private ChoiceAdapter adapter;

    public MultiSelectDialogFragment() {
        super();
    }

    public MultiSelectDialogFragment(@NonNull MultiSelectModel model,
                                     @Nullable Runnable onDismissCallback) {

        super(onDismissCallback);
        this.model = model;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogMultiSelectBinding.inflate(getLayoutInflater());
        adapter = new ChoiceAdapter();
        binding.listChoices.setAdapter(adapter);
        initFromModel();
        if (model.isSimpleMode()) {
            // 纯多选：+all / -all 是 wine debug 频道专用的特殊项，HUD 这类场景不适用，
            // 整行隐藏，也不给它们挂任何监听。
            binding.layoutSpecial.setVisibility(View.GONE);
        } else {
            setupSpecialCheckboxes();
        }

        if (model.isCustomValueAllowed()) {
            binding.layoutCustom.setVisibility(View.VISIBLE);
            setupCustomInput();
        } else {
            binding.layoutCustom.setVisibility(View.GONE);
        }

        binding.editSearch.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                adapter.filter(s.toString());
            }
        });

        // 用布局内的小标题代替 Material 大标题栏，减少垂直占用
        binding.textTitle.setText(model.getTitleId());
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    List<String> selected = buildSelectedValues();
                    model.setSelectedValues(selected);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    /**
     * 根据模型当前值初始化频道列表：
     * 选中“+all”或“不注入”时清空频道列表，否则勾选对应频道。
     * “不注入”同时也是“这项从没选过”的状态，所以两者都由模型统一判定。
     */
    private void initFromModel() {
        List<String> selected = model.getSelectedValues();
        boolean all = selected.size() == 1 && VALUE_ALL.equals(selected.get(0));
        boolean none = model.isDefaultSelection();

        binding.checkboxAll.setChecked(all);
        binding.checkboxNone.setChecked(none);

        if (all || none)
            selected = new ArrayList<>();
        else
            selected = new ArrayList<>(selected);
        adapter.setItems(buildChoices(), selected);
    }

    /**
     * +all 与 -all 为互斥的特殊项：选中任一会取消所有频道勾选；
     * 勾选任一频道会取消两个特殊项。启用 +all 需先确认（可能导致卡死/闪退）。
     */
    private void setupSpecialCheckboxes() {
        binding.checkboxAll.setOnClickListener(v -> {
            if (!binding.checkboxAll.isChecked())
                return;
            confirmEnableAll();
        });
        binding.checkboxNone.setOnClickListener(v -> {
            if (!binding.checkboxNone.isChecked())
                return;
            binding.checkboxAll.setChecked(false);
            adapter.uncheckAll();
        });
    }

    private void confirmEnableAll() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wine_debug_all_warning_title)
                .setMessage(R.string.wine_debug_all_warning_message)
                .setPositiveButton(R.string.wine_debug_all_warning_confirm, (dialog, which) -> {
                    binding.checkboxNone.setChecked(false);
                    adapter.uncheckAll();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                        binding.checkboxAll.setChecked(false))
                .show();
    }


    /**
     * 自定义输入：把框里的串作为一个普通条目加进列表并选中。
     * <p>
     * 允许输入静态频道表里没有的值，因为表不可能穷举 wine 的用法：
     * 版本之间会增删频道，{@code WINEDEBUG} 也接受限定到某个进程的写法。
     * 加进来之后它与列表项完全同权，
     * 参与选择、删除和持久化。
     * </p>
     */
    private void setupCustomInput() {
        binding.buttonCustomAdd.setOnClickListener(v -> addCustomValue());
        // 键盘的完成键等同「添加」，省一次点击
        binding.editCustom.setOnEditorActionListener((v, actionId, event) -> {
            addCustomValue();
            return true;
        });
    }

    private void addCustomValue() {
        String raw = binding.editCustom.getText() == null
                ? "" : binding.editCustom.getText().toString();
        String value = normalizeCustomValue(raw);
        if (value.isEmpty())
            return;

        // 先清搜索词再添加：自定义值多半不在当前搜索结果里，留着旧词会让刚加的那行
        // 看不见，看着像没加上
        binding.editSearch.setText("");
        if (!adapter.containsValue(value)) {
            adapter.addChoice(new Choice(value, value), "");
        }
        adapter.checkValue(value);
        // 自定义值一旦加进来就不再是「不注入」状态
        binding.checkboxNone.setChecked(false);
        binding.checkboxAll.setChecked(false);
        binding.editCustom.setText("");
    }

    /**
     * 规整用户输入：去掉首尾空白，把中文输入法常见的全角冒号、逗号换成半角。
     * <p>
     * 开头的 {@code +} 必须<b>保留</b>：{@code WINEDEBUG} 的每一项要靠它标明
     * 「这是频道名」。{@code +relay} 是开 relay 频道，而 {@code relay} 会被当成
     * 级别名（见 {@code dlls/ntdll/unix/debug.c} 的 {@code parse_options}），
     * 两者语义完全不同。拼接处（{@code LaunchPlan}）只用逗号连起来，不补 {@code +}。
     * </p>
     * <p>
     * 同一条解析里，冒号前的部分是<b>进程名</b>而不是频道参数：
     * {@code notepad:+relay} 只对 notepad 生效。所以这里不能把冒号当成过滤语法处理。
     * </p>
     *
     * @param raw 原始输入
     * @return 规整后的值，空串表示没有有效内容
     */
    @NonNull
    private String normalizeCustomValue(@Nullable String raw) {
        if (raw == null)
            return "";
        return raw.trim()
                .replace('：', ':')
                .replace('，', ',');
    }

    /**
     * 汇总最终选中值：+all / -all 单独作为唯一值，否则为频道列表。
     */
    @NonNull
    private List<String> buildSelectedValues() {
        if (binding.checkboxAll.isChecked())
            return List.of(VALUE_ALL);
        if (binding.checkboxNone.isChecked())
            return List.of(VALUE_NONE);

        List<String> selected = new ArrayList<>();
        for (String value : adapter.getSelectedValues()) {
            selected.add(value);
        }
        return selected;
    }

    @NonNull
    private List<Choice> buildChoices() {
        String[] names = model.getChoiceNames();
        String[] values = model.getChoiceValues();
        List<Choice> choices = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            String value = values[i];
            String name = i < names.length ? names[i] : value;
            choices.add(new Choice(name, value));
        }
        // 已保存、但静态表里没有的值（自定义输入或旧版本留下的频道）也要出现在列表里，
        // 否则它们在界面上「消失」了，而值还留在配置里，下一轮照样注入。
        List<String> saved = model.getSelectedValues();
        for (String value : saved) {
            if (VALUE_NONE.equals(value) || VALUE_ALL.equals(value))
                continue;
            boolean known = false;
            for (Choice choice : choices) {
                if (choice.value.equals(value)) {
                    known = true;
                    break;
                }
            }
            if (!known)
                choices.add(new Choice(value, value));
        }
        return choices;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
    }

    private static final class Choice {

        final String name;
        final String value;
        boolean checked;

        Choice(@NonNull String name, @NonNull String value) {
            this.name = name;
            this.value = value;
        }
    }

    private final class ChoiceAdapter
            extends RecyclerView.Adapter<ChoiceAdapter.ChoiceViewHolder> {

        private final List<Choice> allItems = new ArrayList<>();
        private final List<Choice> visibleItems = new ArrayList<>();

        void setItems(@NonNull List<Choice> items, @NonNull List<String> selectedValues) {
            allItems.clear();
            allItems.addAll(items);
            for (Choice item : allItems)
                item.checked = selectedValues.contains(item.value);
            applyFilter("");
        }

        void filter(@NonNull String query) {
            applyFilter(query);
        }

        void uncheckAll() {
            for (Choice item : allItems)
                item.checked = false;
            notifyDataSetChanged();
        }

        /** 列表里是否已经有这个值（自定义输入去重用）。 */
        boolean containsValue(@NonNull String value) {
            for (Choice item : allItems) {
                if (item.value.equals(value))
                    return true;
            }
            return false;
        }

        /**
         * 追加一个条目（自定义输入用）。
         * <p>
         * 只加进 allItems 不够：可见列表 visibleItems 是过滤后的副本，
         * 不同步重建的话新行不会出现在屏幕上。
         * </p>
         */
        void addChoice(@NonNull Choice choice, @NonNull String query) {
            allItems.add(choice);
            applyFilter(query);
        }

        /** 勾选指定的值，已勾选时什么都不做。 */
        void checkValue(@NonNull String value) {
            boolean changed = false;
            for (Choice item : allItems) {
                if (item.value.equals(value) && !item.checked) {
                    item.checked = true;
                    changed = true;
                    break;
                }
            }
            if (changed)
                notifyDataSetChanged();
        }

        @NonNull
        List<String> getSelectedValues() {
            List<String> selected = new ArrayList<>();
            for (Choice item : allItems) {
                if (item.checked)
                    selected.add(item.value);
            }
            return selected;
        }

        private void applyFilter(@NonNull String query) {
            String lower = query.trim().toLowerCase();
            visibleItems.clear();
            for (Choice item : allItems) {
                if (lower.isEmpty() || item.name.toLowerCase().contains(lower) ||
                        item.value.toLowerCase().contains(lower))
                    visibleItems.add(item);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ChoiceViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemMultiSelectBinding itemBinding = ListItemMultiSelectBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new ChoiceViewHolder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull ChoiceViewHolder holder, int position) {
            Choice item = visibleItems.get(position);
            holder.binding.checkboxItem.setText(item.name);
            holder.binding.checkboxItem.setOnCheckedChangeListener(null);
            holder.binding.checkboxItem.setChecked(item.checked);
            holder.binding.checkboxItem.setOnCheckedChangeListener((buttonView, isChecked) -> {
                item.checked = isChecked;
                if (isChecked) {
                    binding.checkboxAll.setChecked(false);
                    binding.checkboxNone.setChecked(false);
                }
            });
        }

        @Override
        public int getItemCount() {
            return visibleItems.size();
        }

        private final class ChoiceViewHolder extends RecyclerView.ViewHolder {

            final ListItemMultiSelectBinding binding;

            ChoiceViewHolder(@NonNull ListItemMultiSelectBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
