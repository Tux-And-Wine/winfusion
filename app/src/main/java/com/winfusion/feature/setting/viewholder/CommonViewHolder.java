package com.winfusion.feature.setting.viewholder;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;
import static com.winfusion.feature.setting.model.Constants.INVALID_RES_ID;

import android.app.Activity;
import android.content.res.ColorStateList;

import androidx.annotation.NonNull;
import androidx.fragment.app.FragmentActivity;

import com.winfusion.R;
import com.winfusion.dialog.SettingDetailDialogFragment;
import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.utils.ThemeUtils;
import com.winfusion.utils.UiUtils;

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

        // 描述为空串时也要隐藏该行：有些项（显存大小、Windows 版本、鼠标锁定）
        // 的说明全部收进了详情，列表上只剩标题，不该留一行空白。
        if (model.hasFlag(FLAG_SHOW_DESCRIPTION) &&
                model.getDescriptionId() != INVALID_RES_ID) {
            binding.textSettingDescription.setText(model.getDescriptionId());
            binding.textSettingDescription.setVisibility(
                    binding.textSettingDescription.getText().length() == 0 ? GONE : VISIBLE);
        } else {
            binding.textSettingDescription.setVisibility(GONE);
        }

        // 值行默认隐藏。基类没有可填的值，只有真正有值来源的子类才给它赋值：
        // ActionViewHolder 从 subModel 的格式化器取值，CommonSavableViewHolder 走
        // getDetailsText / chip，两者填完会自己置为可见。
        //
        // 这里曾经按 FLAG_SHOW_DETAILS 无条件置可见，于是带这个 flag 却没有值来源的行
        // （分组入口，例如「DXVK 设置」）就会留下一条空的值行 —— LabelMedium 的行高
        // 加 2dp 上边距，把标题顶到卡片上半截，看着就是「文字不在卡片中间」。
        binding.textSettingDetails.setVisibility(GONE);

        // 详情入口：模型带了 detailId 才出现，点开弹全文。
        // 长说明（注册表路径、取值编码）不铺在列表上，避免把列表淹掉。
        // 禁用行里也保留它：这是说明、不是操作，项被禁用时反而更需要能查清楚为什么。
        if (model.getDetailId() != INVALID_RES_ID) {
            binding.layoutDetail.setVisibility(VISIBLE);
            binding.layoutDetail.setOnClickListener(v ->
                    showDetail(model));
        } else {
            binding.layoutDetail.setVisibility(GONE);
            binding.layoutDetail.setOnClickListener(null);
        }

        binding.switchWidget.setVisibility(GONE);
        binding.switchWidget.setClickable(false);

        binding.buttonClear.setVisibility(GONE);
        binding.buttonClear.setText(R.string.use_container_setting);

        // 禁用态：内容的透明度按 MD3 的 disabled 档（38%）压下去，点击与长按全部摘掉。
        //
        // 透明度加在卡内的内容容器上，不加在卡片根视图上，两点原因：
        //   1. 卡片底色是这一行的识别特征，跟着一起淡掉就分不清「这行被禁用」还是
        //      「这张卡片画错了」，看着像整块变灰；
        //   2. 列表的重绑会走变更动画，动画动的是根视图的 alpha，动画结束把根设回 1，
        //      加在根上的 38% 就被抹掉了 —— 表现就是禁用态时有时无。
        // 两个值都每次都重设（而不是只在禁用时设一遍），否则被回收复用的行会一直灰着。
        boolean disabled = model.isDisabled();
        binding.getRoot().setAlpha(1f);
        binding.layoutContent.setAlpha(disabled ? DISABLED_ALPHA : 1f);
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

    /** 弹出该设置项的详细说明。 */
    private void showDetail(@NonNull T model) {
        if (binding == null)
            return;
        // 行的 Context 可能是 Activity，也可能是包了一层的 ContextThemeWrapper，
        // 直接强转会在后一种情况下抛 ClassCastException，所以沿 Context 链找宿主。
        Activity activity = UiUtils.findActivity(binding.getRoot().getContext());
        if (!(activity instanceof FragmentActivity fragmentActivity))
            return;
        SettingDetailDialogFragment.newInstance(model.getTitleId(), model.getDetailId())
                .show(fragmentActivity.getSupportFragmentManager(), "setting_detail");
    }
}
