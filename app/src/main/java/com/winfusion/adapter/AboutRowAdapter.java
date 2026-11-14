package com.winfusion.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.winfusion.R;
import com.winfusion.databinding.ItemAboutRowBinding;

import java.util.Objects;

/**
 * 关于页 / 设置页通用的「卡片行」列表适配器。
 *
 * <p>行布局只有一份（{@code item_about_row.xml}），这里只负责填内容。
 * 圆角按分组位置由 {@code CardGroupDecoration} 在运行时设置，不需要在布局里
 * 为每一行准备单独的 style —— 这也正是参考项目 {@code M3PreferenceGroupDecoration}
 * 的做法。</p>
 */
public class AboutRowAdapter extends ListAdapter<AboutRowAdapter.Row, AboutRowAdapter.Holder> {

    /** 一行要显示的内容。 */
    public static class Row {
        public final int iconResId;
        public final CharSequence title;
        /** 副标题 / 值，可为空 */
        @Nullable
        public final CharSequence value;
        /** 是否需要尾部箭头（表示可点击进入） */
        public final boolean showsChevron;
        /** 图标 tint，0 表示用默认色 */
        public final int iconTintAttr;
        /**
         * 头像地址（如 GitHub 头像）。非空时用圆形头像替代左侧图标，
         * 用于贡献者 / 社区成员这类需要展示真人头像的行。
         */
        @Nullable
        public final String avatarUrl;
        @Nullable
        public final Runnable onClick;

        public Row(int iconResId, @NonNull CharSequence title, @Nullable CharSequence value,
                   boolean showsChevron, int iconTintAttr, @Nullable Runnable onClick) {
            this(iconResId, title, value, showsChevron, iconTintAttr, null, onClick);
        }

        public Row(int iconResId, @NonNull CharSequence title, @Nullable CharSequence value,
                   boolean showsChevron, int iconTintAttr, @Nullable String avatarUrl,
                   @Nullable Runnable onClick) {
            this.iconResId = iconResId;
            this.title = title;
            this.value = value;
            this.showsChevron = showsChevron;
            this.iconTintAttr = iconTintAttr;
            this.avatarUrl = avatarUrl;
            this.onClick = onClick;
        }
    }

    public AboutRowAdapter() {
        super(DIFF);
    }

    private static final DiffUtil.ItemCallback<Row> DIFF = new DiffUtil.ItemCallback<>() {
        @Override
        public boolean areItemsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            return Objects.equals(oldItem.title, newItem.title);
        }

        @Override
        public boolean areContentsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            return Objects.equals(oldItem.title, newItem.title)
                    && Objects.equals(oldItem.value, newItem.value)
                    && oldItem.iconResId == newItem.iconResId
                    && oldItem.showsChevron == newItem.showsChevron;
        }
    };

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAboutRowBinding binding = ItemAboutRowBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(getItem(position));
    }

    static class Holder extends RecyclerView.ViewHolder {

        private final ItemAboutRowBinding binding;

        Holder(@NonNull ItemAboutRowBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(@NonNull Row row) {
            // 头像优先：贡献者 / 社区成员下载 GitHub 头像做圆形显示，此时隐藏矢量图标
            if (row.avatarUrl != null && !row.avatarUrl.isEmpty()) {
                binding.imageAvatar.setVisibility(View.VISIBLE);
                binding.imageIcon.setVisibility(View.GONE);
                Glide.with(binding.getRoot())
                        .load(row.avatarUrl)
                        .circleCrop()
                        .placeholder(R.drawable.ic_star_outlined)
                        .error(R.drawable.ic_star_outlined)
                        .into(binding.imageAvatar);
            } else {
                binding.imageAvatar.setVisibility(View.GONE);
                binding.imageIcon.setVisibility(View.VISIBLE);
                Glide.with(binding.getRoot()).clear(binding.imageAvatar);
            }

            binding.imageIcon.setImageResource(row.iconResId);

            // 只在显式指定了 tint 时覆盖布局默认值。
            // 绝不能在这里 setImageTintList(null)：项目的图标矢量是白色填充，靠 tint 上色，
            // 清空 tint 会让图标变成白色（白底卡片上等于消失）。
            if (row.iconTintAttr != 0)
                binding.imageIcon.setImageTintList(
                        binding.getRoot().getContext().getColorStateList(row.iconTintAttr));

            binding.textTitle.setText(row.title);

            if (row.value == null || row.value.length() == 0) {
                binding.textValue.setVisibility(View.GONE);
            } else {
                binding.textValue.setVisibility(View.VISIBLE);
                binding.textValue.setText(row.value);
            }

            binding.imageChevron.setVisibility(row.showsChevron ? View.VISIBLE : View.GONE);

            if (row.onClick != null) {
                binding.getRoot().setOnClickListener(v -> row.onClick.run());
                binding.getRoot().setClickable(true);
            } else {
                binding.getRoot().setOnClickListener(null);
                binding.getRoot().setClickable(false);
            }
        }
    }
}
