package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;
import static com.winfusion.feature.setting.model.Constants.INVALID_RES_ID;

import android.content.res.ColorStateList;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.utils.ThemeUtils;

public class CommonViewHolder<T extends BaseModel>
        extends BaseViewHolder<T, ListItemSettingsCommonBinding> {

    /** MD3 的 disabled 状态：内容不透明度 38%（colorOnSurface 的 disabled 档）。 */
    private static final float DISABLED_ALPHA = 0.38f;

    public CommonViewHolder(@NonNull ListItemSettingsCommonBinding binding,
                            @NonNull ViewHolderCallback viewHolderCallback) {

        super(binding, viewHolderCallback);
    }

    @Override
    public void bind(@NonNull T model) {
        if (model.hasFlag(FLAG_SHOW_ICON) && model.getIconId() != INVALID_RES_ID) {
            binding.imageSettingIcon.setImageResource(model.getIconId());
            // 图标本身是白色填充（自绘矢量），必须染色，否则浅色主题下就是一片白。
            //
            // getIconTintAttr() 返回的是主题属性 id（如 colorOnSurfaceVariant），不是颜色资源 id：
            // 不能传给 Context.getColorStateList()，那个方法会按「颜色资源」去解析，
            // 遇到复杂类型的属性会抛 Resources$NotFoundException 直接崩溃。
            // 必须先用主题解析成 ARGB 值，再包成 ColorStateList。
            if (model.getIconTintAttr() != 0) {
                binding.imageSettingIcon.setImageTintList(ColorStateList.valueOf(
                        ThemeUtils.getColorFromAttr(binding.getRoot().getContext(),
                                model.getIconTintAttr())));
            } else {
                binding.imageSettingIcon.setImageTintList(null);
            }
            binding.imageSettingIcon.setVisibility(VISIBLE);
        } else {
            binding.imageSettingIcon.setVisibility(GONE);
        }

        if (model.hasFlag(FLAG_SHOW_TITLE) && model.getTitleId() != INVALID_RES_ID) {
            binding.textSettingTitle.setText(model.getTitleId());
            binding.textSettingTitle.setVisibility(VISIBLE);
        } else {
            binding.textSettingTitle.setVisibility(GONE);
        }

        if (model.hasFlag(FLAG_SHOW_DESCRIPTION) &&
                model.getDescriptionId() != INVALID_RES_ID) {
            binding.textSettingDescription.setText(model.getDescriptionId());
            binding.textSettingDescription.setVisibility(VISIBLE);
        } else {
            binding.textSettingDescription.setVisibility(GONE);
        }

        if (model.hasFlag(FLAG_SHOW_DETAILS))
            binding.textSettingDetails.setVisibility(VISIBLE);
        else
            binding.textSettingDetails.setVisibility(GONE);

        binding.switchWidget.setVisibility(GONE);
        binding.switchWidget.setClickable(false);

        binding.buttonClear.setVisibility(GONE);
        binding.buttonClear.setText(R.string.use_container_setting);

        // 禁用态：整行按 MD3 的 disabled 透明度置灰、点击与长按全部摘掉。
        // 这里必须每次都重设（而不是只在禁用时设一遍），否则被回收复用的行会一直灰着。
        boolean disabled = model.isDisabled();
        binding.getRoot().setAlpha(disabled ? DISABLED_ALPHA : 1f);
        binding.getRoot().setClickable(!disabled);
        binding.switchWidget.setEnabled(!disabled);
        if (disabled) {
            binding.getRoot().setOnClickListener(null);
            binding.getRoot().setOnLongClickListener(null);
            return;
        }

        binding.getRoot().setOnLongClickListener(v ->
                viewHolderCallback.onItemLongClick(getBindingAdapterPosition()));
        if (model.getOnClickInterceptor() != null) {
            binding.getRoot().setOnClickListener(v ->
                    model.getOnClickInterceptor().run());
        } else {
            binding.getRoot().setOnClickListener(v ->
                    viewHolderCallback.onItemClick(getBindingAdapterPosition()));
        }
    }
}
