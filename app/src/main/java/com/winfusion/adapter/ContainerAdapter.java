package com.winfusion.adapter;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.winfusion.R;
import com.winfusion.databinding.CardContainerBinding;
import com.winfusion.databinding.CardContainerListBinding;
import com.winfusion.model.ContainerModel;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;

/**
 * 容器列表适配器，支持图标视图（网格卡片）与列表视图（每行一个）两种排布。
 *
 * <p>两种视图的数据完全一样，只有展示方式不同：图标视图一屏放得多，列表视图每行能多带
 * 一行详情。切换视图时用 {@link #setListMode(boolean)}，回收器那边由容器页同步换掉
 * {@code LayoutManager}（网格 ↔ 单列）。
 * </p>
 */
public class ContainerAdapter
        extends BaseListAdapter<ContainerModel, ContainerAdapter.ContainerViewHolder> {

    private static final int TYPE_GRID = 0;
    private static final int TYPE_LIST = 1;

    private final ContainerCallback containerCallback;
    private boolean listMode;
    /** 「上次启动过」的那个容器的 UUID；null 表示不标任何卡片。 */
    @Nullable
    private String lastUsedUuid;

    public ContainerAdapter(@Nullable ArrayList<ContainerModel> sourceList,
                            @NonNull ContainerCallback containerCallback) {

        super(sourceList);
        this.containerCallback = containerCallback;
    }

    /**
     * 设置展示方式。两种视图用的是不同布局，只能整体重绑。
     *
     * @param listMode true 为列表视图，false 为图标视图
     */
    public void setListMode(boolean listMode) {
        if (this.listMode == listMode)
            return;
        this.listMode = listMode;
        notifyDataSetChanged();
    }

    /**
     * 设置要打「上次使用」标记的容器。
     *
     * @param uuid 容器 UUID；null 或空串表示哪个都不标
     */
    public void setLastUsedUuid(@Nullable String uuid) {
        lastUsedUuid = (uuid == null || uuid.isEmpty()) ? null : uuid;
    }

    @Override
    public int getItemViewType(int position) {
        return listMode ? TYPE_LIST : TYPE_GRID;
    }

    @NonNull
    @Override
    public ContainerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_LIST) {
            return new ListViewHolder(
                    CardContainerListBinding.inflate(inflater, parent, false), containerCallback);
        }
        return new GridViewHolder(
                CardContainerBinding.inflate(inflater, parent, false), containerCallback);
    }

    @Override
    public void onBindViewHolder(@NonNull ContainerViewHolder holder, int position) {
        // 基类声明的绑定入口是单参的，「上次使用」是适配器级的附加状态：先塞进 holder，
        // 再走标准的 bind。
        holder.setLastUsedUuid(lastUsedUuid);
        holder.bind(getCurrentList().get(position));
    }

    /**
     * 两种视图共用的部分：图标、标题、「上次使用」标记、双击启动/长按进设置。
     */
    public abstract static class ContainerViewHolder
            extends BaseListAdapter.BaseViewHolder<ContainerModel> {

        private static final long DOUBLE_CLICK_THRESHOLD_MS = 300;

        private final ContainerCallback containerCallback;
        private long lastClickTime;
        /** 上次启动过的容器 UUID；由适配器在 {@link #bind} 之前写入。 */
        @Nullable
        private String lastUsedUuid;

        ContainerViewHolder(@NonNull ViewBinding binding,
                            @NonNull ContainerCallback containerCallback) {

            super(binding);
            this.containerCallback = containerCallback;
        }

        /**
         * 设置这次绑定的「上次使用」标记。
         *
         * @param lastUsedUuid 上次启动过的容器 UUID，可为 null
         */
        final void setLastUsedUuid(@Nullable String lastUsedUuid) {
            this.lastUsedUuid = lastUsedUuid;
        }

        /**
         * 一次完整绑定：图标、标题、「上次使用」标记、点击行为。
         */
        @Override
        public final void bind(@NonNull ContainerModel model) {
            setIcon(model);
            bindTitle(model);
            bindDetails(model);
            bindLastUsed(lastUsedUuid != null
                    && lastUsedUuid.equals(model.getContainer().getUUID()));
            bindClicks(model);
        }

        abstract void setIcon(@NonNull ContainerModel model);

        abstract void bindTitle(@NonNull ContainerModel model);

        /**
         * 详情行：{@code Wine 10.10 · 2026-11-09 22:48:33}。两种视图都有这一行，
         * 只是摆放位置不同（列表在标题下、网格在卡片底部）。取不到的项直接不出现。
         */
        abstract void bindDetails(@NonNull ContainerModel model);

        @NonNull
        static String buildDetails(@NonNull Context context, @NonNull ContainerModel model) {
            ArrayList<String> parts = new ArrayList<>(2);
            if (!model.getWineVersion().isEmpty())
                parts.add(context.getString(R.string.wine) + " " + model.getWineVersion());
            if (!model.getCreatedDate().isEmpty())
                parts.add(model.getCreatedDate());
            return String.join(" · ", parts);
        }

        /**
         * 显示/隐藏「上次使用」标记。
         *
         * @param lastUsed 这个容器是不是上次启动的那个
         */
        abstract void bindLastUsed(boolean lastUsed);

        /**
         * 给可点区域挂上点按与长按。两种视图的点击面不同（卡片 / 整行），所以由子类给出。
         */
        abstract void bindClicks(@NonNull ContainerModel model);

        /**
         * 挂上「两下启动、一下提示」与长按进设置。
         *
         * @param clickable 点击区域
         * @param model     这一行的容器
         */
        final void attachClicks(@NonNull View clickable, @NonNull ContainerModel model) {
            clickable.setOnClickListener(v -> {
                long now = System.currentTimeMillis();
                if (now - lastClickTime < DOUBLE_CLICK_THRESHOLD_MS) {
                    lastClickTime = 0;
                    containerCallback.startContainer(model);
                } else {
                    lastClickTime = now;
                    UiUtils.showShortToast(v.getContext(), R.string.container_launch_hint);
                }
            });
            clickable.setOnLongClickListener(v -> {
                containerCallback.editContainer(model);
                return true;
            });
        }

        /**
         * 绑定图标，取不到自定义图标时退回默认图标。
         */
        final void applyIcon(@NonNull ImageView view, @NonNull ContainerModel model) {
            Bitmap icon = model.getContainer().getIconLoader().getIcon();
            if (icon != null)
                view.setImageBitmap(icon);
            else
                view.setImageResource(R.drawable.ic_container);
        }
    }

    /**
     * 图标视图：网格里的一张卡片。
     */
    public static class GridViewHolder extends ContainerViewHolder {

        private final CardContainerBinding binding;

        GridViewHolder(@NonNull CardContainerBinding binding,
                       @NonNull ContainerCallback containerCallback) {

            super(binding, containerCallback);
            this.binding = binding;
        }

        @Override
        void setIcon(@NonNull ContainerModel model) {
            applyIcon(binding.imageIcon, model);
        }

        @Override
        void bindTitle(@NonNull ContainerModel model) {
            binding.textTitle.setText(model.getName());
            // 名字长了要能跑马灯：TextView 只有 selected 时才会滚动
            binding.textTitle.setSelected(true);
        }

        @Override
        void bindDetails(@NonNull ContainerModel model) {
            // 网格卡片只有图标那么宽，放「Wine 版本 · 时间」一定被截；
            // 这里只留创建时间，Wine 版本去列表视图或设置页看。
            String created = model.getCreatedDate();
            binding.textDetails.setText(created);
            binding.textDetails.setVisibility(created.isEmpty() ? View.GONE : View.VISIBLE);
        }

        @Override
        void bindLastUsed(boolean lastUsed) {
            binding.cardLastUsed.setVisibility(lastUsed ? View.VISIBLE : View.GONE);
        }

        @Override
        void bindClicks(@NonNull ContainerModel model) {
            attachClicks(binding.cardMain, model);
        }
    }

    /**
     * 列表视图：每行一个容器，标题下面多一行详情。
     */
    public static class ListViewHolder extends ContainerViewHolder {

        private final CardContainerListBinding binding;

        ListViewHolder(@NonNull CardContainerListBinding binding,
                       @NonNull ContainerCallback containerCallback) {

            super(binding, containerCallback);
            this.binding = binding;
        }

        @Override
        void setIcon(@NonNull ContainerModel model) {
            applyIcon(binding.imageIcon, model);
        }

        @Override
        void bindTitle(@NonNull ContainerModel model) {
            binding.textTitle.setText(model.getName());
        }

        @Override
        void bindDetails(@NonNull ContainerModel model) {
            String details = buildDetails(binding.getRoot().getContext(), model);
            binding.textDetails.setText(details);
            binding.textDetails.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
        }

        @Override
        void bindLastUsed(boolean lastUsed) {
            binding.textLastUsed.setVisibility(lastUsed ? View.VISIBLE : View.GONE);
        }

        @Override
        void bindClicks(@NonNull ContainerModel model) {
            attachClicks(binding.cardMain, model);
        }
    }

    public interface ContainerCallback {

        void startContainer(@NonNull ContainerModel model);

        void editContainer(@NonNull ContainerModel model);
    }
}
