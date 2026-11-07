package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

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

    private static final String VALUE_ALL = "+all";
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

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        int screenH = requireContext().getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.round(screenH * 0.85f);
        dialog.getWindow().setLayout(
                WindowManager.LayoutParams.WRAP_CONTENT,
                Math.min(maxH, screenH));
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
