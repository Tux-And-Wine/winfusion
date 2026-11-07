package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textview.MaterialTextView;
import com.winfusion.R;
import com.winfusion.databinding.ListItemHudItemsBinding;
import com.winfusion.feature.setting.model.MultiSelectModel;

import java.util.ArrayList;
import java.util.List;

/**
 * 安卓 HUD「显示项目」的排序多选对话框。
 *
 * <p>与通用的 {@link MultiSelectDialogFragment} 不同：列表顺序就是显示顺序，
 * 每行带 ↑/↓ 按钮调整位置。保存时按列表当前顺序输出已勾选项，写入模型
 * （逗号分隔、保序）。不提供搜索与 +all/-all 特殊项 —— 项目只有 8 个，用不着。</p>
 */
public class HudItemsDialogFragment extends BaseDialogFragment {

    private MultiSelectModel model;
    private RecyclerView listChoices;
    private ItemAdapter adapter;

    public HudItemsDialogFragment() {
        super();
    }

    public HudItemsDialogFragment(@NonNull MultiSelectModel model,
                                  @Nullable Runnable onDismissCallback) {
        super(onDismissCallback);
        this.model = model;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        // 根布局：标题 + 列表
        LinearLayout root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * requireContext().getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, 0);

        MaterialTextView title = new MaterialTextView(requireContext());
        title.setText(R.string.android_hud_items);
        title.setTextAppearance(com.google.android.material.R.attr.textAppearanceTitleSmall);
        root.addView(title);

        MaterialTextView hint = new MaterialTextView(requireContext());
        hint.setText(R.string.android_hud_items_order_hint);
        hint.setTextAppearance(com.google.android.material.R.attr.textAppearanceBodySmall);
        hint.setPadding(0, (int) (4 * requireContext().getResources().getDisplayMetrics().density), 0, 0);
        root.addView(hint);

        // 恢复默认按钮：重置勾选与顺序到默认值（确认时才写回模型）。
        com.google.android.material.button.MaterialButton btnReset =
                new com.google.android.material.button.MaterialButton(requireContext(),
                        null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnReset.setText(R.string.android_hud_items_reset_default);
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        resetParams.topMargin = (int) (8 * requireContext().getResources().getDisplayMetrics().density);
        btnReset.setLayoutParams(resetParams);
        btnReset.setOnClickListener(v -> {
            // 默认值从模型读（SettingKeys 定义的默认配置），不硬编码。
            com.winfusion.feature.setting.value.ConfigElement def =
                    model.getConfig().getDefault().get(model.getDataKey());
            String defText = def == null ? "" : def.getAsString();
            String[] defaults = defText.isEmpty()
                    ? new String[0]
                    : defText.split(",");
            adapter.resetToDefault(defaults);
        });
        root.addView(btnReset);

        listChoices = new RecyclerView(requireContext());
        listChoices.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new ItemAdapter(model.getChoiceNames(), model.getChoiceValues(),
                model.getSelectedValues());
        listChoices.setAdapter(adapter);
        root.addView(listChoices, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(root)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        model.setSelectedValues(adapter.getOrderedSelectedValues()))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        int screenH = requireContext().getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.round(screenH * 0.85f);
        dialog.getWindow().setLayout(WindowManager.LayoutParams.WRAP_CONTENT,
                Math.min(maxH, screenH));
    }

    /** 一行候选项。 */
    private static final class Item {
        final String name;
        final String value;
        boolean checked;

        Item(@NonNull String name, @NonNull String value) {
            this.name = name;
            this.value = value;
        }
    }

    private final class ItemAdapter extends RecyclerView.Adapter<ItemAdapter.ItemViewHolder> {

        private final List<Item> items = new ArrayList<>();
        private final String[] choiceNames;
        private final String[] choiceValues;

        ItemAdapter(@NonNull String[] names, @NonNull String[] values,
                    @NonNull List<String> selectedValues) {
            this.choiceNames = names;
            this.choiceValues = values;
            // 顺序：已保存的顺序在前（用户调过的），其余候选项按数组顺序附后。
            // 这样打开对话框看到的就是当前真实顺序，而不是永远默认序。
            for (String selected : selectedValues) {
                int idx = indexOfValue(values, selected);
                if (idx < 0)
                    continue;
                Item item = new Item(
                        idx < names.length ? names[idx] : selected, selected);
                item.checked = true;
                items.add(item);
            }
            for (int i = 0; i < values.length; i++) {
                if (selectedValues.contains(values[i]))
                    continue;
                Item item = new Item(
                        i < names.length ? names[i] : values[i], values[i]);
                item.checked = false;
                items.add(item);
            }
        }

        /** 恢复默认：勾选与顺序回到默认配置值。 */
        void resetToDefault(@NonNull String[] defaultValues) {
            items.clear();
            for (int i = 0; i < defaultValues.length; i++) {
                String value = defaultValues[i];
                // 用候选数组里的显示名
                String name = value;
                for (int n = 0; n < choiceNames.length; n++) {
                    if (choiceValues[n].equals(value)) {
                        name = choiceNames[n];
                        break;
                    }
                }
                Item item = new Item(name, value);
                item.checked = true;
                items.add(item);
            }
            // 默认值里没有的候选项附后、不勾选
            for (int i = 0; i < choiceValues.length; i++) {
                boolean inDefault = false;
                for (String dv : defaultValues) {
                    if (dv.equals(choiceValues[i])) {
                        inDefault = true;
                        break;
                    }
                }
                if (!inDefault) {
                    Item item = new Item(
                            i < choiceNames.length ? choiceNames[i] : choiceValues[i],
                            choiceValues[i]);
                    item.checked = false;
                    items.add(item);
                }
            }
            notifyDataSetChanged();
        }

        private int indexOfValue(@NonNull String[] values, @NonNull String value) {
            for (int i = 0; i < values.length; i++) {
                if (value.equals(values[i]))
                    return i;
            }
            return -1;
        }

        /** 按列表当前顺序输出已勾选的值（保序）。 */
        @NonNull
        List<String> getOrderedSelectedValues() {
            List<String> selected = new ArrayList<>();
            for (Item item : items) {
                if (item.checked)
                    selected.add(item.value);
            }
            return selected;
        }

        @NonNull
        @Override
        public ItemViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemHudItemsBinding binding = ListItemHudItemsBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new ItemViewHolder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull ItemViewHolder holder, int position) {
            Item item = items.get(position);
            holder.binding.checkboxItem.setText(item.name);
            holder.binding.checkboxItem.setOnCheckedChangeListener(null);
            holder.binding.checkboxItem.setChecked(item.checked);
            holder.binding.checkboxItem.setOnCheckedChangeListener((v, checked) -> item.checked = checked);

            // 上移：首行隐藏；下移：末行隐藏。
            holder.binding.btnMoveUp.setVisibility(position > 0 ? View.VISIBLE : View.GONE);
            holder.binding.btnMoveDown.setVisibility(
                    position < items.size() - 1 ? View.VISIBLE : View.GONE);
            holder.binding.btnMoveUp.setOnClickListener(v -> {
                moveItem(position, -1);
            });
            holder.binding.btnMoveDown.setOnClickListener(v -> {
                moveItem(position, 1);
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private void moveItem(int position, int delta) {
            int target = position + delta;
            if (target < 0 || target >= items.size())
                return;
            Item item = items.remove(position);
            items.add(target, item);
            notifyItemMoved(position, target);
            // moved 后两个位置的按钮可见性都要刷新
            notifyItemChanged(position);
            notifyItemChanged(target);
        }

        private final class ItemViewHolder extends RecyclerView.ViewHolder {

            final ListItemHudItemsBinding binding;

            ItemViewHolder(@NonNull ListItemHudItemsBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
