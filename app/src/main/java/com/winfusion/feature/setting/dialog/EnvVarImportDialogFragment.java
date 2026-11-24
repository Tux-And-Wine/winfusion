package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogEnvVarImportBinding;
import com.winfusion.databinding.ListItemEnvVarImportConflictBinding;
import com.winfusion.databinding.ListItemEnvVarImportHeaderBinding;
import com.winfusion.databinding.ListItemEnvVarImportNewBinding;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 从其他容器导入环境变量时的预览对话框。
 * <p>
 * 两边都列出来：来源容器里有、当前容器没有的（新增），以及两边都有的（已存在）。
 * 只列冲突的话，新增的那批是「悄悄进去」的，用户点完确定回到列表才发现多了几条，
 * 反而更困惑。
 * </p>
 * <p>
 * 本对话框只做确认，不改数据：确定后才由界面层一次性写入，取消则一条都不动。
 * </p>
 */
public class EnvVarImportDialogFragment extends DialogFragment {

    private static final String ARG_SOURCE_NAME = "sourceName";
    private static final String ARG_NEW_NAMES = "newNames";
    private static final String ARG_NEW_VALUES = "newValues";
    private static final String ARG_CONFLICT_NAMES = "conflictNames";
    private static final String ARG_CURRENT_VALUES = "currentValues";
    private static final String ARG_INCOMING_VALUES = "incomingValues";

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_NEW = 1;
    private static final int TYPE_CONFLICT = 2;

    /**
     * 用户确认导入后的回调。
     */
    public interface OnImportListener {
        /**
         * @param overwriteNames 需要用来源容器覆盖的变量名；其余同名变量保持当前值
         */
        void onImport(@NonNull Set<String> overwriteNames);
    }

    /** 一条冲突记录。 */
    private static final class Conflict {
        final String name;
        final String currentValue;
        final String incomingValue;
        /** 是否用来源的值覆盖当前值。默认不覆盖 —— 破坏性的选项不该是默认。 */
        boolean overwrite;

        Conflict(@NonNull String name, @NonNull String currentValue, @NonNull String incomingValue) {
            this.name = name;
            this.currentValue = currentValue;
            this.incomingValue = incomingValue;
        }
    }

    /** 列表项：分组标题、新增行、冲突行三种。 */
    private static final class Item {
        final int type;
        @Nullable
        final String text;
        @Nullable
        final Conflict conflict;
        @Nullable
        final String value;

        private Item(int type, @Nullable String text, @Nullable String value,
                     @Nullable Conflict conflict) {
            this.type = type;
            this.text = text;
            this.value = value;
            this.conflict = conflict;
        }

        static Item header(@NonNull String text) {
            return new Item(TYPE_HEADER, text, null, null);
        }

        static Item newVar(@NonNull String name, @NonNull String value) {
            return new Item(TYPE_NEW, name, value, null);
        }

        static Item conflict(@NonNull Conflict conflict) {
            return new Item(TYPE_CONFLICT, null, null, conflict);
        }
    }

    private final List<Conflict> conflicts = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private DialogEnvVarImportBinding binding;
    @Nullable
    private OnImportListener listener;

    public EnvVarImportDialogFragment() {
        super();
    }

    /**
     * 创建实例。
     *
     * @param sourceName     来源容器的显示名，用于标题
     * @param newNames       当前容器没有的变量名
     * @param newValues      与 newNames 一一对应的值
     * @param conflictNames  两边都有的变量名
     * @param currentValues  与 conflictNames 一一对应的当前值
     * @param incomingValues 与 conflictNames 一一对应的来源值
     * @return 对话框实例
     */
    @NonNull
    public static EnvVarImportDialogFragment newInstance(
            @NonNull String sourceName,
            @NonNull List<String> newNames, @NonNull List<String> newValues,
            @NonNull List<String> conflictNames, @NonNull List<String> currentValues,
            @NonNull List<String> incomingValues) {
        EnvVarImportDialogFragment fragment = new EnvVarImportDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_SOURCE_NAME, sourceName);
        args.putStringArrayList(ARG_NEW_NAMES, new ArrayList<>(newNames));
        args.putStringArrayList(ARG_NEW_VALUES, new ArrayList<>(newValues));
        args.putStringArrayList(ARG_CONFLICT_NAMES, new ArrayList<>(conflictNames));
        args.putStringArrayList(ARG_CURRENT_VALUES, new ArrayList<>(currentValues));
        args.putStringArrayList(ARG_INCOMING_VALUES, new ArrayList<>(incomingValues));
        fragment.setArguments(args);
        return fragment;
    }

    public void setOnImportListener(@Nullable OnImportListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogEnvVarImportBinding.inflate(getLayoutInflater());
        int addedCount = buildItems();

        Bundle args = getArguments();
        String sourceName = args == null ? "" : args.getString(ARG_SOURCE_NAME, "");
        binding.textTitle.setText(getString(R.string.env_var_import_title, sourceName));
        binding.textSummary.setText(getString(
                R.string.env_var_import_summary, addedCount, conflicts.size()));
        // 没有同名变量就没有「覆不覆盖」这回事，批量按钮整排隐藏。
        binding.layoutBatch.setVisibility(conflicts.isEmpty() ? View.GONE : View.VISIBLE);

        ItemAdapter adapter = new ItemAdapter();
        binding.listItems.setAdapter(adapter);

        // 批量处理只改勾选状态，最终仍由「确定」统一提交，
        // 免得点一下按钮就落一次改动、中途反悔没法退回。
        binding.buttonOverwriteAll.setOnClickListener(v -> {
            setAllOverwrite(true);
            adapter.notifyItemRangeChanged(0, items.size());
        });
        binding.buttonKeepAll.setOnClickListener(v -> {
            setAllOverwrite(false);
            adapter.notifyItemRangeChanged(0, items.size());
        });

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (listener == null)
                        return;
                    Set<String> overwriteNames = new HashSet<>();
                    for (Conflict conflict : conflicts) {
                        if (conflict.overwrite)
                            overwriteNames.add(conflict.name);
                    }
                    listener.onImport(overwriteNames);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    /**
     * 把参数摊成列表项：先「新增」再「已存在」，每块自带一个小标题。
     *
     * @return 新增的变量个数
     */
    private int buildItems() {
        items.clear();
        conflicts.clear();
        Bundle args = getArguments();
        if (args == null)
            return 0;

        List<String> newNames = args.getStringArrayList(ARG_NEW_NAMES);
        List<String> newValues = args.getStringArrayList(ARG_NEW_VALUES);
        List<String> conflictNames = args.getStringArrayList(ARG_CONFLICT_NAMES);
        List<String> currentValues = args.getStringArrayList(ARG_CURRENT_VALUES);
        List<String> incomingValues = args.getStringArrayList(ARG_INCOMING_VALUES);

        int addedCount = 0;
        if (newNames != null && newValues != null) {
            int count = Math.min(newNames.size(), newValues.size());
            if (count > 0) {
                items.add(Item.header(getString(R.string.env_var_import_section_new)));
                for (int i = 0; i < count; i++) {
                    items.add(Item.newVar(newNames.get(i), newValues.get(i)));
                    addedCount++;
                }
            }
        }

        if (conflictNames != null && currentValues != null && incomingValues != null) {
            int count = Math.min(conflictNames.size(),
                    Math.min(currentValues.size(), incomingValues.size()));
            if (count > 0) {
                items.add(Item.header(getString(R.string.env_var_import_section_conflict)));
                for (int i = 0; i < count; i++) {
                    Conflict conflict = new Conflict(conflictNames.get(i),
                            currentValues.get(i), incomingValues.get(i));
                    conflicts.add(conflict);
                    items.add(Item.conflict(conflict));
                }
            }
        }
        return addedCount;
    }

    private void setAllOverwrite(boolean overwrite) {
        for (Conflict conflict : conflicts)
            conflict.overwrite = overwrite;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        listener = null;
    }

    private final class ItemAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @Override
        public int getItemViewType(int position) {
            return items.get(position).type;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_HEADER) {
                return new HeaderHolder(ListItemEnvVarImportHeaderBinding.inflate(
                        inflater, parent, false));
            }
            if (viewType == TYPE_NEW) {
                return new NewHolder(ListItemEnvVarImportNewBinding.inflate(
                        inflater, parent, false));
            }
            return new ConflictHolder(ListItemEnvVarImportConflictBinding.inflate(
                    inflater, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Item item = items.get(position);
            if (holder instanceof HeaderHolder headerHolder) {
                headerHolder.bind(item.text);
            } else if (holder instanceof NewHolder newHolder) {
                newHolder.bind(item.text, item.value);
            } else if (holder instanceof ConflictHolder conflictHolder && item.conflict != null) {
                conflictHolder.bind(item.conflict);
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class HeaderHolder extends RecyclerView.ViewHolder {

        private final ListItemEnvVarImportHeaderBinding itemBinding;

        HeaderHolder(@NonNull ListItemEnvVarImportHeaderBinding itemBinding) {
            super(itemBinding.getRoot());
            this.itemBinding = itemBinding;
        }

        void bind(@Nullable String value) {
            itemBinding.getRoot().setText(value == null ? "" : value);
        }
    }

    private static final class NewHolder extends RecyclerView.ViewHolder {

        private final ListItemEnvVarImportNewBinding itemBinding;

        NewHolder(@NonNull ListItemEnvVarImportNewBinding itemBinding) {
            super(itemBinding.getRoot());
            this.itemBinding = itemBinding;
        }

        void bind(@Nullable String name, @Nullable String value) {
            itemBinding.textName.setText(name == null ? "" : name);
            itemBinding.textValue.setText(value == null ? "" : value);
        }
    }

    private final class ConflictHolder extends RecyclerView.ViewHolder {

        private final ListItemEnvVarImportConflictBinding itemBinding;

        ConflictHolder(@NonNull ListItemEnvVarImportConflictBinding itemBinding) {
            super(itemBinding.getRoot());
            this.itemBinding = itemBinding;
        }

        void bind(@NonNull Conflict conflict) {
            itemBinding.checkboxOverwrite.setText(conflict.name);
            // 先摘监听再设勾选，否则滚动复用时会把上一次的状态写回错误的行。
            itemBinding.checkboxOverwrite.setOnCheckedChangeListener(null);
            itemBinding.checkboxOverwrite.setChecked(conflict.overwrite);
            itemBinding.checkboxOverwrite.setOnCheckedChangeListener((buttonView, isChecked) ->
                    conflict.overwrite = isChecked);
            itemBinding.textCurrent.setText(getString(
                    R.string.env_var_import_current, conflict.currentValue));
            itemBinding.textIncoming.setText(getString(
                    R.string.env_var_import_incoming, conflict.incomingValue));
        }
    }
}
