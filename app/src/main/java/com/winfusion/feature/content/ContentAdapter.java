package com.winfusion.feature.content;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;

import com.winfusion.R;
import com.winfusion.adapter.common.ItemCallback;
import com.winfusion.adapter.common.SelectableListAdapter;
import com.winfusion.databinding.CardContentBinding;
import com.winfusion.feature.content.model.AdrenoToolsDriverModel;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.BuiltinContentModel;
import com.winfusion.feature.content.model.RemoteContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.content.model.WfpModel;
import com.winfusion.utils.ThemeUtils;

public class ContentAdapter extends SelectableListAdapter<BaseContentModel, ContentAdapter.ContentViewHolder> {

    protected ContentAdapter(@NonNull ItemCallback itemCallback) {
        super(new DiffCallback(), itemCallback);
    }

    @NonNull
    @Override
    public ContentViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        CardContentBinding binding = CardContentBinding.inflate(LayoutInflater.from(parent.getContext()),
                parent, false);

        return new ContentViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ContentViewHolder holder, int position) {
        holder.bind(getItem(position));
    }

    protected static class DiffCallback extends DiffUtil.ItemCallback<BaseContentModel> {

        @Override
        public boolean areItemsTheSame(@NonNull BaseContentModel oldItem,
                                       @NonNull BaseContentModel newItem) {

            return oldItem == newItem;
        }

        @SuppressLint("DiffUtilEquals")
        @Override
        public boolean areContentsTheSame(@NonNull BaseContentModel oldItem,
                                          @NonNull BaseContentModel newItem) {

            return oldItem == newItem;
        }
    }

    public class ContentViewHolder extends SelectableListAdapter.ViewHolder<BaseContentModel, CardContentBinding> {

        private boolean fromUser = true;

        public ContentViewHolder(@NonNull CardContentBinding binding) {
            super(binding, ContentAdapter.this.itemCallback);
        }

        @Override
        protected void setup(@NonNull BaseContentModel model) {
            binding.getRoot().setOnClickListener(v -> {
                if (model.isSelectable())
                    binding.radioSelect.performClick();
                else
                    itemCallback.onClick(getBindingAdapterPosition());
            });
            binding.radioSelect.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (fromUser && isChecked)
                    internalSetSelectedPosition(getBindingAdapterPosition());
            });
        }

        @Override
        protected void update(@NonNull BaseContentModel model) {
            binding.textTitle.setText(model.getTitle());
            updateSelectStatus(model);
            updateStatus(model);
            updateIcon(model);
        }

        private void updateStatus(@NonNull BaseContentModel model) {
            if (model.isSelectable()) {
                binding.textStatus.setVisibility(GONE);
                return;
            }
            binding.textStatus.setVisibility(VISIBLE);

            Context context = binding.getRoot().getContext();

            if (model.isBuiltin()) {
                binding.textStatus.setText(R.string.builtin);
                binding.textStatus.setBackgroundResource(R.drawable.bg_status_installed);
                binding.textStatus.setTextColor(resolveColor(context,
                        com.google.android.material.R.attr.colorOnPrimaryContainer));
                return;
            }

            boolean installed = !(model instanceof RemoteContentModel);

            if (installed) {
                binding.textStatus.setText(R.string.installed);
                binding.textStatus.setBackgroundResource(R.drawable.bg_status_installed);
                binding.textStatus.setTextColor(resolveColor(context,
                        com.google.android.material.R.attr.colorOnPrimaryContainer));
            } else {
                binding.textStatus.setText(R.string.not_installed);
                binding.textStatus.setBackgroundResource(R.drawable.bg_status_not_installed);
                binding.textStatus.setTextColor(resolveColor(context,
                        com.google.android.material.R.attr.colorOnTertiaryContainer));
            }
        }

        private static int resolveColor(@NonNull Context context, int attr) {
            TypedValue value = new TypedValue();
            if (context.getTheme().resolveAttribute(attr, value, true))
                return value.data;
            return 0xFF000000;
        }

        private void updateSelectStatus(@NonNull BaseContentModel model) {
            binding.radioSelect.setVisibility(model.isSelectable() ? VISIBLE : GONE);
            fromUser = false;
            binding.radioSelect.setChecked(getSelectedPosition() == getBindingAdapterPosition());
            fromUser = true;
        }

        private void updateIcon(@NonNull BaseContentModel model) {
            int iconId = 0;

            if (model instanceof BuiltinContentModel builtinContentModel) {
                iconId = switch (builtinContentModel.getWfpType()) {
                    case Wine -> R.drawable.ic_winehq;
                    case Box64, Box64EC, WowBox64 -> R.drawable.ic_box64;
                    case FEX -> R.drawable.ic_fex;
                    case DXVK, VKD3D -> R.drawable.ic_dx;
                    case Mesa -> R.drawable.ic_mesa;
                    case Unknown -> 0;
                };
            } else if (model instanceof WfpModel wfpModel) {
                iconId = switch (wfpModel.getWfp().getWfpType()) {
                    case Wine -> R.drawable.ic_winehq;
                    case Box64, Box64EC, WowBox64 -> R.drawable.ic_box64;
                    case FEX -> R.drawable.ic_fex;
                    case DXVK, VKD3D -> R.drawable.ic_dx;
                    case Mesa -> R.drawable.ic_mesa;
                    case Unknown -> 0;
                };
            } else if (model instanceof RemoteContentModel remoteContentModel) {
                iconId = switch (remoteContentModel.getContent().getType()) {
                    case Wine -> R.drawable.ic_winehq;
                    case Box64, Box64EC, WowBox64 -> R.drawable.ic_box64;
                    case FEX -> R.drawable.ic_fex;
                    case DXVK, VKD3D -> R.drawable.ic_dx;
                    case Mesa -> R.drawable.ic_mesa;
                    case Unknown -> 0;
                };
            } else if (model instanceof SoundfontModel soundfontModel) {
                iconId = R.drawable.ic_piano;
            } else if (model instanceof AdrenoToolsDriverModel) {
                // 独立的组件类别，图标与下拉里的「Adrenotools 驱动」一致
                iconId = R.drawable.ic_gpu;
            }

            binding.imageIcon.setImageResource(iconId);

            // 只有自带配色、不该被染色的品牌 logo 才跳过 tint。
            // 其余图标全部显式染色：项目里的单色图标是白色填充，靠 tint 上色；
            // 这里若调用 setImageTintList(null)，会把 Drawable 自带的 android:tint 也抹掉，
            // 白色填充的图标就变成白板。
            boolean keepsOwnColor = iconId == R.drawable.ic_box64
                    || iconId == R.drawable.ic_winehq
                    || iconId == R.drawable.ic_fex
                    || iconId == R.drawable.ic_mesa;
            if (!keepsOwnColor) {
                binding.imageIcon.setImageTintList(ColorStateList.valueOf(
                        ThemeUtils.getColorFromAttr(itemView.getContext(),
                                com.google.android.material.R.attr.colorOnSurfaceVariant)));
            } else {
                binding.imageIcon.setImageTintList(null);
            }
        }
    }
}
