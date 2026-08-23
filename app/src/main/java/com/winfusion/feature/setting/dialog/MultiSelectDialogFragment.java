package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.databinding.DialogMultiSelectBinding;
import com.winfusion.databinding.ListItemMultiSelectBinding;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.utils.SimpleTextWatcher;

import java.util.ArrayList;
import java.util.List;

public class MultiSelectDialogFragment extends BaseDialogFragment {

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
        binding.listChoices.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listChoices.setAdapter(adapter);
        adapter.setItems(buildChoices(), model.getSelectedValues());
        adjustListHeight();

        binding.editSearch.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                adapter.filter(s.toString());
            }
        });

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(model.getTitleId())
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        model.setSelectedValues(adapter.getSelectedValues()))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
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

    /**
     * 屏幕较矮（如横屏）时压缩列表高度，避免对话框连同按钮溢出屏幕。
     */
    private void adjustListHeight() {
        float density = requireContext().getResources().getDisplayMetrics().density;
        int screenHeightDp = Math.round(
                requireContext().getResources().getDisplayMetrics().heightPixels / density);
        int heightDp = Math.max(160, Math.min(320, screenHeightDp - 200));
        ViewGroup.LayoutParams params = binding.listChoices.getLayoutParams();
        params.height = Math.round(heightDp * density);
        binding.listChoices.setLayoutParams(params);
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
            holder.binding.checkboxItem.setChecked(item.checked);
            holder.binding.checkboxItem.setOnCheckedChangeListener((buttonView, isChecked) ->
                    item.checked = isChecked);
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
