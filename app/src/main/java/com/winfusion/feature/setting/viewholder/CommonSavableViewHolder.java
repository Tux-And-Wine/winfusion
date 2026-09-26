package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;

import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.feature.setting.model.SavableModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;

import java.util.List;

public class CommonSavableViewHolder extends CommonViewHolder<SavableModel> {

    public CommonSavableViewHolder(@NonNull ListItemSettingsCommonBinding binding,
                                   @NonNull ViewHolderCallback viewHolderCallback) {

        super(binding, viewHolderCallback);
    }

    @Override
    public void bind(@NonNull SavableModel model) {
        super.bind(model);
        if (model.hasFlag(FLAG_SHOW_DETAILS)) {
            binding.textSettingDetails.setVisibility(VISIBLE);
            binding.textSettingDetails.setText(getDetailsText(model));
        } else {
            binding.textSettingDetails.setVisibility(GONE);
        }
        binding.buttonClear.setVisibility(model.canFollowed() ? VISIBLE : GONE);
        binding.buttonClear.setOnClickListener(v ->
                viewHolderCallback.onItemClearButtonClick(getBindingAdapterPosition()));

        bindTrailingButtons(model);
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
        // 非单选项（数值类等）用各自的格式化器，避免 getAsString 对数值抛异常
        return model.getDetailsFormatter().getFormattedValue(model.getValue());
    }
}
