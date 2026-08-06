package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;

import android.view.View;

import androidx.annotation.NonNull;

import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.feature.setting.model.SavableModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;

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
                viewHolderCallback.onItemClearButtonClick(getAdapterPosition()));
    }

    @NonNull
    private String getDetailsText(@NonNull SavableModel model) {
        String value = model.getValue().getAsString();
        if (model instanceof SingleChoiceModel singleChoiceModel) {
            // 单选项按选项名显示，避免摘要显示原始值而非本地化名称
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
        return model.getDetailsFormatter().getFormattedValue(model.getValue());
    }
}
