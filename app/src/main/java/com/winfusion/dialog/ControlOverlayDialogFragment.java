package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogControlOverlayBinding;
import com.winfusion.databinding.ListItemOverlayBinding;
import com.winfusion.feature.manager.Overlay;
import com.winfusion.feature.manager.OverlayManager;
import com.winfusion.utils.DialogSizeUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 容器内的虚拟按键方案列表。
 *
 * <p>结构对齐任务管理器：标题行 + 列表 + 右下角操作按钮。方案是列表项，点一下交给调用方
 * 去弹「加载并运行 / 编辑 / 删除」；新建、导入、关闭三个动作收在右下角，不占列表的位置。</p>
 *
 * <p>只负责展示与收集点击，落盘与容器状态都由 {@link Callback} 交回宿主处理 ——
 * 那些动作要动覆盖层、要启动文件选择器，留在本类里就会把容器页的状态扯进来。</p>
 */
public class ControlOverlayDialogFragment extends DialogFragment {

    /**
     * 弹窗宽度占屏幕的比例。
     *
     * <p>与任务管理器同款：列表每行是「图标 + 名字 + 一行详情」，撑到 0.94 屏宽后
     * 右侧会空出一大片。
     */
    private static final float WIDTH_RATIO = 0.84f;

    public interface Callback {

        /** 新建方案。 */
        void onCreateOverlay();

        /** 导入方案文件。 */
        void onImportOverlay();

        /** 关闭虚拟按键（保留覆盖层本身，触摸板还挂在上面）。 */
        void onDisableOverlay();

        /** 调整当前方案的总透明度。 */
        void onAdjustOpacity();

        /** 切换手柄震动。 */
        void onRumbleChanged(boolean enabled);

        /** 选中某个方案。 */
        void onSelectOverlay(@NonNull Overlay overlay);
    }

    private DialogControlOverlayBinding binding;
    /** 手柄震动开关的当前值；{@link #setRumbleEnabled} 预置，绑定后写到开关上。 */
    private boolean rumbleEnabled = true;
    /** 程序设置开关状态时不要把回调传出去。 */
    private boolean fromUser;
    private OverlayAdapter adapter;

    @Nullable
    private Callback callback;

    public ControlOverlayDialogFragment() {
        super();
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    /** 面板打开时的初始开关状态，以容器配置为准。 */
    public void setRumbleEnabled(boolean enabled) {
        rumbleEnabled = enabled;
        if (binding != null)
            binding.switchRumble.setChecked(enabled);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogControlOverlayBinding.inflate(getLayoutInflater());

        adapter = new OverlayAdapter(overlay -> {
            if (callback != null)
                callback.onSelectOverlay(overlay);
        });
        binding.listOverlays.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listOverlays.setAdapter(adapter);

        binding.textNew.setOnClickListener(v -> {
            if (callback != null)
                callback.onCreateOverlay();
        });
        binding.textImport.setOnClickListener(v -> {
            if (callback != null)
                callback.onImportOverlay();
        });
        binding.textOpacity.setOnClickListener(v -> {
            if (callback != null)
                callback.onAdjustOpacity();
        });
        binding.textClose.setOnClickListener(v -> {
            if (callback != null)
                callback.onDisableOverlay();
        });
        // 「取消」只关掉这个面板，不碰虚拟按键本身。
        binding.textCancel.setOnClickListener(v -> dismiss());

        fromUser = false;
        binding.switchRumble.setChecked(rumbleEnabled);
        fromUser = true;
        binding.switchRumble.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!fromUser)
                return;
            rumbleEnabled = isChecked;
            if (callback != null)
                callback.onRumbleChanged(isChecked);
        });

        refresh();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog != null && binding != null)
            DialogSizeUtils.fitToScreen(dialog, binding.getRoot(), WIDTH_RATIO);
    }

    @Override
    public void onResume() {
        super.onResume();
        /* 从系统文件选择器回到容器页时会走一次 onResume：刚导入的方案要立刻出现在
         * 列表里，不然用户会以为没导进来。 */
        refresh();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
        callback = null;
    }

    private void refresh() {
        if (binding == null || adapter == null)
            return;
        List<Overlay> overlays = new ArrayList<>(OverlayManager.getInstance().getOverlays());
        adapter.submit(overlays);
        binding.textCount.setText(getString(R.string.overlay_count, overlays.size()));

        boolean empty = overlays.isEmpty();
        binding.layoutEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.listOverlays.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private static class OverlayAdapter extends RecyclerView.Adapter<OverlayAdapter.Holder> {

        interface Listener {
            void onClick(@NonNull Overlay overlay);
        }

        private final List<Overlay> items = new ArrayList<>();
        private final Listener listener;

        OverlayAdapter(@NonNull Listener listener) {
            this.listener = listener;
        }

        void submit(@NonNull List<Overlay> overlays) {
            items.clear();
            items.addAll(overlays);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemOverlayBinding itemBinding = ListItemOverlayBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Overlay overlay = items.get(position);
            holder.binding.textName.setText(overlay.getProfile().getName());
            holder.binding.textDetails.setText(holder.itemView.getContext().getString(
                    R.string.overlay_widget_count,
                    overlay.getProfile().getConfigs().size()));
            holder.itemView.setOnClickListener(v -> listener.onClick(overlay));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class Holder extends RecyclerView.ViewHolder {

            final ListItemOverlayBinding binding;

            Holder(@NonNull ListItemOverlayBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
