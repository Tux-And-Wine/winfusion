package com.winfusion.feature.filemanager;

import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.winfusion.R;
import com.winfusion.databinding.ItemFileGridBinding;
import com.winfusion.databinding.ItemFileListBinding;
import com.winfusion.feature.manager.Container;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 容器文件管理器的列表适配器，同时支持网格与列表两种条目布局。
 */
public class FileManagerAdapter extends RecyclerView.Adapter<FileManagerAdapter.FileViewHolder> {

    /**
     * 条目视图样式。
     */
    public enum ViewStyle {
        GRID,
        LIST
    }

    private static final ExecutorService ICON_EXECUTOR = Executors.newSingleThreadExecutor();

    private final ArrayList<FileInfoModel> sourceList = new ArrayList<>();
    private final Container container;
    private final Consumer<FileInfoModel> onClickCallback;
    private final Consumer<FileInfoModel> onMenuCallback;
    private ViewStyle viewStyle = ViewStyle.GRID;
    private boolean menuEnabled = true;

    public FileManagerAdapter(@NonNull Container container,
                              @NonNull Consumer<FileInfoModel> onClickCallback,
                              @NonNull Consumer<FileInfoModel> onMenuCallback) {

        this.container = container;
        this.onClickCallback = onClickCallback;
        this.onMenuCallback = onMenuCallback;
    }

    /**
     * 替换列表数据。
     */
    public void submit(@Nullable List<FileInfoModel> list) {
        sourceList.clear();
        if (list != null)
            sourceList.addAll(list);
        notifyDataSetChanged();
    }

    /**
     * 切换视图样式。
     */
    public void setViewStyle(@NonNull ViewStyle style) {
        if (viewStyle == style)
            return;
        viewStyle = style;
        notifyDataSetChanged();
    }

    /**
     * 是否显示条目菜单按钮（挑选文件模式下隐藏）。
     */
    public void setMenuEnabled(boolean enabled) {
        if (menuEnabled == enabled)
            return;
        menuEnabled = enabled;
        notifyDataSetChanged();
    }

    boolean isMenuEnabled() {
        return menuEnabled;
    }

    @NonNull
    public ViewStyle getViewStyle() {
        return viewStyle;
    }

    @Override
    public int getItemViewType(int position) {
        return viewStyle.ordinal();
    }

    @NonNull
    @Override
    public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == ViewStyle.GRID.ordinal()) {
            return new GridViewHolder(ItemFileGridBinding.inflate(inflater, parent, false),
                    this);
        }
        return new ListViewHolder(ItemFileListBinding.inflate(inflater, parent, false), this);
    }

    @Override
    public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
        holder.bind(sourceList.get(position));
    }

    @Override
    public int getItemCount() {
        return sourceList.size();
    }

    @NonNull
    Container getContainer() {
        return container;
    }

    void dispatchClick(@NonNull FileInfoModel model) {
        onClickCallback.accept(model);
    }

    void dispatchMenu(@NonNull FileInfoModel model) {
        onMenuCallback.accept(model);
    }

    /**
     * 条目 ViewHolder 基类，统一处理图标加载与菜单按钮。
     */
    public abstract static class FileViewHolder extends RecyclerView.ViewHolder {

        protected final FileManagerAdapter adapter;
        private final ImageView iconView;
        private LoadIconTask loadIconTask;

        FileViewHolder(@NonNull View itemView, @NonNull ImageView iconView,
                       @NonNull FileManagerAdapter adapter) {

            super(itemView);
            this.adapter = adapter;
            this.iconView = iconView;
        }

        @NonNull
        protected abstract View menuButton();

        /**
         * 绑定条目的点击、图标与数据。
         */
        public void bind(@NonNull FileInfoModel model) {
            itemView.setOnClickListener(v -> adapter.dispatchClick(model));
            if (adapter.isMenuEnabled()) {
                menuButton().setVisibility(View.VISIBLE);
                menuButton().setOnClickListener(v -> adapter.dispatchMenu(model));
            } else {
                menuButton().setVisibility(View.GONE);
            }

            if (loadIconTask != null)
                loadIconTask.cancel();

            iconView.setImageResource(defaultIcon(model));
            loadIconTask = new LoadIconTask(iconView);
            loadIconTask.load(model, adapter.getContainer());
        }

        /**
         * 条目类型对应的默认图标。
         */
        static int defaultIcon(@NonNull FileInfoModel model) {
            switch (model.getType()) {
                case DRIVE:
                    return R.drawable.ic_drive;
                case DIRECTORY:
                    return R.drawable.ic_folder;
                default:
                    return iconForExtension(model.getName());
            }
        }

        /**
         * 按扩展名返回默认文件图标。
         */
        private static int iconForExtension(@NonNull String name) {
            int index = name.lastIndexOf('.');
            String extension = index < 0 ? "" : name.substring(index + 1).toLowerCase(Locale.ENGLISH);
            return switch (extension) {
                case "txt", "log", "ini", "cfg", "json", "xml", "md" -> R.drawable.ic_file_txt;
                case "exe", "bat", "cmd", "msi" -> R.drawable.ic_play_arrow;
                case "dll", "so", "lib" -> R.drawable.ic_file_bin;
                case "mp3", "wav", "ogg", "flac", "mid", "sf2" -> R.drawable.ic_file_audio;
                case "png", "jpg", "jpeg", "bmp", "gif", "ico" -> R.drawable.ic_photo_library;
                case "zip", "rar", "7z", "tar", "gz", "xz", "zst", "tzst" ->
                        R.drawable.ic_file_download;
                default -> R.drawable.ic_file;
            };
        }
    }

    private static class GridViewHolder extends FileViewHolder {

        private final ItemFileGridBinding binding;

        GridViewHolder(@NonNull ItemFileGridBinding binding, @NonNull FileManagerAdapter adapter) {
            super(binding.getRoot(), binding.imageIcon, adapter);
            this.binding = binding;
        }

        @NonNull
        @Override
        protected View menuButton() {
            return binding.buttonMenu;
        }

        @Override
        public void bind(@NonNull FileInfoModel model) {
            super.bind(model);
            binding.textTitle.setText(model.getName());
            binding.textSubtitle.setText(subtitleOf(model));
        }
    }

    private static class ListViewHolder extends FileViewHolder {

        private final ItemFileListBinding binding;

        ListViewHolder(@NonNull ItemFileListBinding binding, @NonNull FileManagerAdapter adapter) {
            super(binding.getRoot(), binding.imageIcon, adapter);
            this.binding = binding;
        }

        @NonNull
        @Override
        protected View menuButton() {
            return binding.buttonMenu;
        }

        @Override
        public void bind(@NonNull FileInfoModel model) {
            super.bind(model);
            binding.textTitle.setText(model.getName());
            binding.textSubtitle.setText(subtitleOf(model));
        }
    }

    /**
     * 条目标题下的说明文字。
     */
    @NonNull
    static String subtitleOf(@NonNull FileInfoModel model) {
        if (model.getType() == FileInfoModel.Type.FILE)
            return formatSize(model.getSize());
        return "";
    }

    /**
     * 格式化文件大小。
     */
    @NonNull
    public static String formatSize(long size) {
        if (size < 1024)
            return size + " B";
        if (size < 1024 * 1024)
            return String.format(Locale.US, "%.1f KB", size / 1024.0);
        if (size < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1f MB", size / 1024.0 / 1024);
        return String.format(Locale.US, "%.1f GB", size / 1024.0 / 1024 / 1024);
    }

    /**
     * 异步加载单个条目的图标，防止视图复用时错位。
     */
    private static class LoadIconTask {

        private final ImageView iconView;
        private volatile boolean canceled;

        LoadIconTask(@NonNull ImageView iconView) {
            this.iconView = iconView;
        }

        void load(@NonNull FileInfoModel model, @NonNull Container container) {
            ICON_EXECUTOR.execute(() -> {
                Bitmap bitmap = FileIconLoader.load(model, container);
                if (bitmap == null || canceled)
                    return;
                iconView.post(() -> {
                    if (!canceled)
                        iconView.setImageBitmap(bitmap);
                });
            });
        }

        void cancel() {
            canceled = true;
        }
    }
}
