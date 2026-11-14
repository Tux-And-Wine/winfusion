package com.winfusion.adapter;

import android.app.Dialog;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.databinding.ItemAboutRowBinding;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.model.HomeSettingModel;

import java.util.ArrayList;

/**
 * 设置入口列表适配器。
 *
 * <p>行布局统一用 {@code item_about_row.xml} —— 与关于页共用同一份，不再单独维护
 * {@code item_about_row.xml}。改一次行间距只改那一处。</p>
 */
public class HomeSettingAdapter extends BaseListAdapter<HomeSettingModel,
        HomeSettingAdapter.HomeSettingViewHolder> {

    private final static float DISABLED_VIEW_ALPHA = 0.5f;

    public HomeSettingAdapter(@Nullable ArrayList<HomeSettingModel> sourceList) {
        super(sourceList);
    }

    @NonNull
    @Override
    public HomeSettingViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAboutRowBinding binding = ItemAboutRowBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new HomeSettingViewHolder(binding);
    }

    public static class HomeSettingViewHolder extends BaseListAdapter.BaseViewHolder<HomeSettingModel> {

        /** 设置项都带尾部箭头（点进去有下一页） */
        private static final boolean SHOWS_CHEVRON = true;

        private final ItemAboutRowBinding binding;

        public HomeSettingViewHolder(@NonNull ItemAboutRowBinding binding) {
            super(binding);
            this.binding = binding;
        }

        @Override
        public void bind(@NonNull HomeSettingModel model) {
            binding.textTitle.setText(model.getTitleId());
            binding.imageIcon.setImageResource(model.getIconId());
            binding.imageChevron.setVisibility(SHOWS_CHEVRON ? View.VISIBLE : View.GONE);

            // 附加说明（计数、状态）并入 text_value 槽位
            String details = model.getDetailsSupplier().get(model);
            String description = model.getDescriptionId() == HomeSettingModel.EMPTY_ID
                    ? "" : binding.getRoot().getContext().getString(model.getDescriptionId());
            String value = details.isEmpty() ? description : details;
            if (value.isEmpty()) {
                binding.textValue.setVisibility(View.GONE);
            } else {
                binding.textValue.setVisibility(View.VISIBLE);
                binding.textValue.setText(value);
            }

            // 禁用态统一降 alpha。View Holder 会被复用，禁用项滚出屏幕后其 View 可能被
            // 复用到启用项上，所以每次都要显式赋回 1f。
            float alpha = model.isEnabled() ? 1f : DISABLED_VIEW_ALPHA;
            binding.textTitle.setAlpha(alpha);
            binding.textValue.setAlpha(alpha);
            binding.imageIcon.setAlpha(alpha);
            binding.imageChevron.setAlpha(alpha);

            binding.getRoot().setOnClickListener(v -> HomeSettingViewHolder.this.onClick(model));
        }

        private void onClick(HomeSettingModel model) {
            if (model.isEnabled())
                model.getClickTask().run();
            else if (model.getDisabledReasonId() != 0)
                showDisableReasonDialog(model);
        }

        private void showDisableReasonDialog(@NonNull HomeSettingModel model) {
            Context context = binding.getRoot().getContext();

            Dialog dialog = new MaterialAlertDialogBuilder(context)
                    .setMessage(model.getDisabledReasonId())
                    .setPositiveButton(android.R.string.ok, null)
                    .create();

            if (context instanceof FragmentActivity)
                new WrappedDialogFragment(dialog).show(
                        ((FragmentActivity) context).getSupportFragmentManager(), null);
            else
                dialog.show();
        }
    }
}
