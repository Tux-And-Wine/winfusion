package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DIVIDER;

import androidx.annotation.NonNull;

import com.winfusion.databinding.ListItemSettingsLabelBinding;
import com.winfusion.feature.setting.model.LabelModel;

public class LabelViewHolder extends BaseViewHolder<LabelModel, ListItemSettingsLabelBinding>{

    public LabelViewHolder(@NonNull ListItemSettingsLabelBinding binding,
                           @NonNull ViewHolderCallback viewHolderCallback) {

        super(binding, viewHolderCallback);
    }

    @Override
    public void bind(@NonNull LabelModel model) {
        // 不再 setSelected(true)：分组标题已取消 marquee，过长时截断加省略号。
        binding.textLabel.setText(model.getLabelId());
        // 分节标题（带 FLAG_SHOW_DIVIDER）在文字上方画一条通栏细线；
        // 页内的小标题（音频页的「MIDI」这类）不画线，免得一个页面里到处是横线。
        binding.divider.setVisibility(model.hasFlag(FLAG_SHOW_DIVIDER) ? VISIBLE : GONE);
    }
}
