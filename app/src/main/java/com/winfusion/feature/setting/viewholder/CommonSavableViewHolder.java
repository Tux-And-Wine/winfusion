package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;

import android.view.LayoutInflater;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.google.android.material.chip.Chip;
import com.winfusion.R;
import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.feature.setting.model.AutoTextModel;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.model.SavableModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.value.ConfigPrimitive;

import java.util.ArrayList;
import java.util.List;

public class CommonSavableViewHolder extends CommonViewHolder<SavableModel> {

    public CommonSavableViewHolder(@NonNull ListItemSettingsCommonBinding binding,
                                   @NonNull ViewHolderCallback viewHolderCallback) {

        super(binding, viewHolderCallback);
    }

    @Override
    public void bind(@NonNull SavableModel model) {
        super.bind(model);
        bindDetails(model);
        if (model.isDisabled()) {
            // 禁用行只是还看得见，里面任何可点的东西都不能留：chip 的叉、清空按钮、
            // 行尾按钮。super.bind() 只管了整行的点击，管不到这些子控件。
            binding.buttonClear.setVisibility(GONE);
            binding.layoutTrailingButtons.setVisibility(GONE);
            binding.layoutTrailingButtons.removeAllViews();
            return;
        }
        binding.buttonClear.setVisibility(model.canFollowed() ? VISIBLE : GONE);
        binding.buttonClear.setOnClickListener(v ->
                viewHolderCallback.onItemClearButtonClick(getBindingAdapterPosition()));

        bindTrailingButtons(model);
    }

    /**
     * 详情区。两种形态互斥：
     * <ul>
     *   <li>多选且已经选了具体项（不是 {@code -all} / {@code +all}）——每一项渲染成一枚
     *       可关闭的 chip，点叉就地取消，不必再进对话框里搜索。</li>
     *   <li>其余情况——照旧一行文字，值由 {@link #getDetailsText} 或模型自带的格式化器给出。</li>
     * </ul>
     */
    private void bindDetails(@NonNull SavableModel model) {
        List<String> values = chipValues(model);
        if (values.isEmpty()) {
            binding.chipGroupDetails.removeAllViews();
            binding.chipGroupDetails.setVisibility(GONE);
            if (model.hasFlag(FLAG_SHOW_DETAILS)) {
                binding.textSettingDetails.setVisibility(VISIBLE);
                binding.textSettingDetails.setText(getDetailsText(model));
            } else {
                binding.textSettingDetails.setVisibility(GONE);
            }
            return;
        }
        binding.textSettingDetails.setVisibility(GONE);
        binding.chipGroupDetails.setVisibility(VISIBLE);
        bindChips((MultiSelectModel) model, values);
    }

    /**
     * 需要逐枚展示的值。返回空列表表示这一项走文字详情。
     * <p>
     * {@code -all}（一个频道都没选）与 {@code +all}（全开）都只是单个占位值，
     * 「逐项关掉」对它们没有意义，所以都不做 chip。
     * </p>
     */
    @NonNull
    private List<String> chipValues(@NonNull SavableModel model) {
        if (!(model instanceof MultiSelectModel multi))
            return List.of();
        // 纯多选模式（HUD 显示项）的语义是「顺序」，不是「开关」，别在这里改
        if (multi.isSimpleMode())
            return List.of();
        List<String> selected = multi.getSelectedValues();
        if (selected.size() == 1 && (MultiSelectModel.VALUE_DEFAULT.equals(selected.get(0))
                || MultiSelectModel.VALUE_ALL.equals(selected.get(0))))
            return List.of();
        return selected;
    }

    private void bindChips(@NonNull MultiSelectModel model, @NonNull List<String> values) {
        binding.chipGroupDetails.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(itemView.getContext());
        for (String value : values) {
            Chip chip = (Chip) inflater.inflate(R.layout.list_item_setting_chip,
                    binding.chipGroupDetails, false);
            chip.setText(nameOf(model, value));
            // Input chip 的 style 里 android:checkable=true，点主体会切到选中态并画出圆形勾。
            // 这里只做「展示已选值 + 点叉删除」，选中态没有语义，关掉。
            chip.setCheckable(false);
            // 关闭图标的无障碍文案只能在这里设：material 没有对应的 XML 属性
            chip.setCloseIconContentDescription(
                    itemView.getContext().getString(R.string.remove_selected_item));
            // 点 chip 主体等同于点这一行：打开多选对话框（要批量改值就在那里）。
            // 叉才是「就地删掉这一项」。不挂这个监听的话 chip 会吃掉点击，行点击收不到。
            chip.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position >= 0)
                    viewHolderCallback.onItemClick(position);
            });
            // 禁用行上的 chip 只做展示：自身 disabled 之后触摸事件不再分发到关闭图标
            chip.setEnabled(!model.isDisabled());
            chip.setOnCloseIconClickListener(v -> removeValue(model, value));
            binding.chipGroupDetails.addView(chip);
        }
    }

    @NonNull
    private static String nameOf(@NonNull MultiSelectModel model, @NonNull String value) {
        String[] names = model.getChoiceNames();
        String[] values = model.getChoiceValues();
        for (int i = 0; i < values.length && i < names.length; i++) {
            if (values[i].equals(value))
                return names[i];
        }
        return value;
    }

    /**
     * 取消某一项。全删光时写回 {@code -all}，与多选对话框里点「-all」是同一个状态。
     */
    private void removeValue(@NonNull MultiSelectModel model, @NonNull String value) {
        // 双保险：禁用的行不该走到这里（chip 已经 setEnabled(false)），
        // 但绑定是复用的，别指望绑定时机永远对
        if (model.isDisabled())
            return;
        List<String> remaining = new ArrayList<>(model.getSelectedValues());
        remaining.remove(value);
        if (remaining.isEmpty())
            remaining.add(MultiSelectModel.VALUE_DEFAULT);
        model.setSelectedValues(remaining);
        viewHolderCallback.onItemChanged(getBindingAdapterPosition());
    }

    private void bindTrailingButtons(@NonNull SavableModel model) {
        List<SingleChoiceModel.TrailingButton> buttons =
                model instanceof SingleChoiceModel singleChoiceModel
                        ? singleChoiceModel.getTrailingButtons()
                        : List.of();
        if (buttons.isEmpty()) {
            binding.layoutTrailingButtons.setVisibility(GONE);
            binding.layoutTrailingButtons.removeAllViews();
            return;
        }
        binding.layoutTrailingButtons.setVisibility(VISIBLE);
        binding.switchWidget.setVisibility(GONE);
        binding.layoutTrailingButtons.removeAllViews();
        for (SingleChoiceModel.TrailingButton button : buttons) {
            ImageButton imageButton = new ImageButton(itemView.getContext());
            imageButton.setImageResource(button.getIconRes());
            imageButton.setBackground(getSelectableBackground());
            imageButton.setContentDescription(button.getContentDescription());
            int size = dp(40);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.setMarginStart(dp(4));
            imageButton.setLayoutParams(lp);
            imageButton.setOnClickListener(v -> button.getOnClick().run());
            binding.layoutTrailingButtons.addView(imageButton);
        }
    }

    private int dp(int value) {
        return Math.round(value * itemView.getResources().getDisplayMetrics().density);
    }

    @SuppressWarnings("ResourceType")
    private android.graphics.drawable.Drawable getSelectableBackground() {
        int[] attrs = {android.R.attr.selectableItemBackgroundBorderless};
        android.content.res.TypedArray ta = itemView.getContext().obtainStyledAttributes(null, attrs);
        try {
            return ta.getDrawable(0);
        } finally {
            ta.recycle();
        }
    }

    @NonNull
    private String getDetailsText(@NonNull SavableModel model) {
        if (model instanceof SingleChoiceModel singleChoiceModel) {
            // 单选项的值一定是字符串（预设名/选项值），按选项名显示
            String value = model.getValue().getAsString();
            if (singleChoiceModel.hasDynamicChoices()) {
                String[] values = singleChoiceModel.getChoiceValues();
                String[] names = singleChoiceModel.getChoiceNames();
                for (int i = 0; i < values.length && i < names.length; i++) {
                    if (values[i].equals(value))
                        return names[i];
                }
                return value;
            }
            String[] values = itemView.getResources().getStringArray(
                    singleChoiceModel.getChoiceValuesId());
            String[] names = itemView.getResources().getStringArray(
                    singleChoiceModel.getChoiceNamesId());
            for (int i = 0; i < values.length && i < names.length; i++) {
                if (values[i].equals(value))
                    return names[i];
            }
            return value;
        }
        if (model instanceof AutoTextModel autoTextModel) {
            // 自动文本的摘要也按预设名显示：值 "auto" 要显示成「自动」，而不是原样的小写值。
            // 只处理字符串型（刷新率那类 int 值走下面各自的格式化器），自定义输入对不上
            // 预设时原样返回。旧版本把「自动」存成空串，这里也按第一项补上。
            ConfigPrimitive primitive = model.getValue().getAsConfigPrimitive();
            if (primitive.isString()) {
                String value = primitive.getAsString();
                String[] values = itemView.getResources().getStringArray(
                        autoTextModel.getAutoValuesId());
                String[] names = itemView.getResources().getStringArray(
                        autoTextModel.getAutoNamesId());
                if (value.isEmpty() && values.length > 0)
                    value = values[0];
                for (int i = 0; i < values.length && i < names.length; i++) {
                    if (values[i].equals(value))
                        return names[i];
                }
                return value;
            }
        }
        // 非单选项（数值类等）用各自的格式化器，避免 getAsString 对数值抛异常
        return model.getDetailsFormatter().getFormattedValue(model.getValue());
    }
}
