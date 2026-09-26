package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogSoundfontSelectBinding;
import com.winfusion.databinding.ListItemMultiSelectBinding;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.SimpleTextWatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * MIDI 音色库多选对话框。
 * <p>
 * 列的是 {@code contents/soundfont} 下已安装的 .sf2，勾中的那几个就是容器里的
 * Fluidsynth 会加载的那几个（设置页把它们写成 {@code WINE_MIDI_SOUNDFONT} 的值）：
 * 只勾一个就只加载它，勾几个就<b>按勾选顺序</b>一起加载。
 * 这正是「音色库只有钢琴」和「GM 主库 + GS 变体包要一起用」两种情形需要的用法。
 * </p>
 * <p>
 * 顺序有意义，所以这里不按名字排序输出结果：FluidSynth 把后加载的库排在最前，
 * 查音色时第一个匹配的就生效 —— 两个库都有 bank 0 时，<b>后加载的那个盖住先加载的</b>。
 * 想换优先顺序就取消再重新勾。
 * </p>
 * <p>
 * 与「Wine 调试频道」那个多选对话框的区别：这里没有 {@code +all}/{@code -all} 这种特殊项，
 * 一个都不勾就按配置里的兜底写成内置音色库（见
 * {@link com.winfusion.feature.setting.key.SettingWrapper#setContainerAudioMIDISoundFonts}），
 * 所以确定按钮永远是有意义的。
 * </p>
 */
public class SoundfontSelectDialogFragment extends BaseDialogFragment {

    /** 对话框高度占屏幕的比例：列表要靠这个确定的高度才有得撑。 */
    private static final float WINDOW_HEIGHT_RATIO = 0.85f;

    // 不能是 final：进程被回收后系统会用无参构造函数重建这个 Fragment，
    // 那时这些字段只能是 null（与 MultiSelectDialogFragment 的写法一致）。
    private List<String> soundfontNames;
    private List<String> selectedNames;
    private Consumer<List<String>> onConfirm;

    /**
     * 系统重建实例时用的构造函数：拿不到数据与回调，
     * 由 {@link BaseDialogFragment#onCreate} 直接关掉对话框。
     */
    public SoundfontSelectDialogFragment() {
        super();
    }

    /**
     * 对话框构建时传入数据与回调。
     *
     * @param soundfontNames 可选的音色库文件名
     * @param selectedNames  当前已勾选的文件名，顺序即加载顺序
     * @param onConfirm      点确定时的回写逻辑，收到的是勾选后的文件名列表
     * @param onDismissCallback 对话框消失后执行的回调，用于重绘设置项
     */
    public SoundfontSelectDialogFragment(@NonNull List<String> soundfontNames,
                                         @NonNull List<String> selectedNames,
                                         @NonNull Consumer<List<String>> onConfirm,
                                         @Nullable Runnable onDismissCallback) {
        super(onDismissCallback);
        this.soundfontNames = soundfontNames;
        this.selectedNames = selectedNames;
        this.onConfirm = onConfirm;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        DialogSoundfontSelectBinding binding = DialogSoundfontSelectBinding.inflate(
                getLayoutInflater());
        ChoiceAdapter adapter = new ChoiceAdapter(binding);
        binding.listSoundfonts.setAdapter(adapter);
        binding.editSearch.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                adapter.filter(s.toString());
            }
        });

        binding.textTitle.setText(R.string.midi_soundfont_select);
        adapter.setItems(soundfontNames == null ? new ArrayList<>() : soundfontNames,
                selectedNames == null ? new ArrayList<>() : selectedNames);

        // 用布局内的小标题代替 Material 大标题栏，减少垂直占用
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (onConfirm != null)
                        onConfirm.accept(adapter.getSelectedNames());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);

        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        // fitToScreen 只定了宽度，高度是 WRAP_CONTENT；而布局里的列表靠 weight 撑开，
        // 需要一个确定的高度才有意义，否则会被量成 0
        int screenHeight = requireContext().getResources().getDisplayMetrics().heightPixels;
        WindowManager.LayoutParams params = dialog.getWindow().getAttributes();
        params.height = Math.round(screenHeight * WINDOW_HEIGHT_RATIO);
        dialog.getWindow().setAttributes(params);
    }

    private static final class Choice {

        final String name;
        boolean checked;

        Choice(@NonNull String name) {
            this.name = name;
        }
    }

    private final class ChoiceAdapter
            extends RecyclerView.Adapter<ChoiceAdapter.ChoiceViewHolder> {

        private final DialogSoundfontSelectBinding binding;
        private final List<Choice> allItems = new ArrayList<>();
        private final List<Choice> visibleItems = new ArrayList<>();
        /**
         * 勾选的先后顺序，也就是加载顺序。FluidSynth 把每个新加载的库插到内部列表最前面，
         * 而查音色时从头往后取第一个匹配，所以<b>后加载的库会遮住先加载的同 bank/program 音色</b>。
         * 用列表本身而不是按名字排序，用户就能靠勾选先后决定谁优先。
         */
        private final List<String> checkedOrder = new ArrayList<>();

        ChoiceAdapter(@NonNull DialogSoundfontSelectBinding binding) {
            this.binding = binding;
        }

        void setItems(@NonNull List<String> names, @NonNull List<String> selected) {
            allItems.clear();
            for (String name : names) {
                Choice choice = new Choice(name);
                choice.checked = selected.contains(name);
                allItems.add(choice);
            }
            // 配置里已有的顺序原样保留（旧选择是谁先谁后是用户上次定的），
            // 列表里已经没有的名字直接丢掉
            checkedOrder.clear();
            for (String name : selected) {
                if (names.contains(name) && !checkedOrder.contains(name))
                    checkedOrder.add(name);
            }
            applyFilter("");
            updateSummary();
        }

        void filter(@NonNull String query) {
            applyFilter(query);
        }

        /**
         * @return 勾中的音色库文件名，<b>按勾选顺序</b>（＝加载顺序）
         */
        @NonNull
        List<String> getSelectedNames() {
            return new ArrayList<>(checkedOrder);
        }

        private void applyFilter(@NonNull String query) {
            String lower = query.trim().toLowerCase();
            visibleItems.clear();
            for (Choice item : allItems) {
                if (lower.isEmpty() || item.name.toLowerCase().contains(lower))
                    visibleItems.add(item);
            }
            notifyDataSetChanged();
        }

        /**
         * 实时告诉用户勾了哪几个、按什么顺序加载 —— 勾一个和勾几个的含义完全不同（后者是叠加，
         * 且后勾的优先），而设置项那一行要等对话框关掉才会重绘。
         */
        private void updateSummary() {
            Context context = binding.getRoot().getContext();
            binding.textSelected.setText(checkedOrder.isEmpty()
                    ? context.getString(R.string.midi_soundfont_none)
                    : context.getString(R.string.midi_soundfont_selected,
                            checkedOrder.size(), String.join(" → ", checkedOrder)));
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
                    if (!checkedOrder.contains(item.name))
                        checkedOrder.add(item.name);
                } else
                    checkedOrder.remove(item.name);
                updateSummary();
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
