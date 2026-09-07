package com.winfusion.dialog;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogAcknowledgementsBinding;
import com.winfusion.databinding.ListItemAcknowledgementBinding;
import com.winfusion.utils.DialogSizeUtils;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * 鸣谢对话框。
 * <p>
 * 展示 winfusion 用到的开源项目（如 Wine、Mesa 3D），点击项目可打开其官网。
 * </p>
 */
public class AcknowledgementsDialogFragment extends DialogFragment {

    private static final int ITEM_HEIGHT_DP = 56;
    private static final int ITEM_COUNT = 7;

    private DialogAcknowledgementsBinding binding;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogAcknowledgementsBinding.inflate(getLayoutInflater());

        AcknowledgementAdapter adapter = new AcknowledgementAdapter(project -> {
            dismiss();
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(project.url));
                startActivity(intent);
            } catch (ActivityNotFoundException ignored) {
            }
        });

        binding.listAcknowledgements.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listAcknowledgements.setAdapter(adapter);
        adapter.submitList(Arrays.asList(
                new Acknowledgement(R.drawable.ic_winehq, "Wine", "LGPL-2.1",
                        "winehq.org", "https://www.winehq.org/"),
                new Acknowledgement(R.drawable.ic_mesa, "Mesa 3D", "MIT",
                        "mesa3d.org", "https://www.mesa3d.org/"),
                new Acknowledgement(R.drawable.ic_box64, "Box64", "MIT",
                        "box64.org", "https://box64.org/"),
                new Acknowledgement(R.drawable.ic_code, "DXVK", "zlib",
                        "doitsujin/dxvk", "https://github.com/doitsujin/dxvk"),
                new Acknowledgement(R.drawable.ic_code, "vkd3d-proton", "LGPL-2.1",
                        "HansKristian-Work/vkd3d-proton",
                        "https://github.com/HansKristian-Work/vkd3d-proton"),
                new Acknowledgement(R.drawable.ic_fex, "FEX-Emu", "MIT",
                        "FEX-Emu/FEX", "https://github.com/FEX-Emu/FEX"),
                new Acknowledgement(R.drawable.ic_winehq, "Hangover", "LGPL-2.1",
                        "AndreRH/hangover", "https://github.com/AndreRH/hangover")
        ));

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.about_acknowledgements)
                .setView(binding.getRoot())
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
        adjustListHeight();
    }

    /**
     * 根据列表项数量和可用屏幕高度动态限制 RecyclerView 高度，
     * 避免小屏设备上对话框溢出屏幕。
     */
    private void adjustListHeight() {
        if (binding == null)
            return;

        float density = requireContext().getResources().getDisplayMetrics().density;
        int screenHeightPx = requireContext().getResources().getDisplayMetrics().heightPixels;
        int maxAvailablePx = (int) (screenHeightPx * 0.6f);
        int contentHeightPx = Math.round(ITEM_HEIGHT_DP * ITEM_COUNT * density);
        int targetHeightPx = Math.min(contentHeightPx, maxAvailablePx);
        targetHeightPx = Math.max(targetHeightPx, Math.round(ITEM_HEIGHT_DP * density));

        ViewGroup.LayoutParams params = binding.listAcknowledgements.getLayoutParams();
        if (params.height != targetHeightPx) {
            params.height = targetHeightPx;
            binding.listAcknowledgements.setLayoutParams(params);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private static class AcknowledgementAdapter
            extends ListAdapter<Acknowledgement, AcknowledgementAdapter.AcknowledgementViewHolder> {

        private final Consumer<Acknowledgement> itemClickCallback;

        public AcknowledgementAdapter(@NonNull Consumer<Acknowledgement> itemClickCallback) {
            super(new DiffCallback());
            this.itemClickCallback = itemClickCallback;
        }

        @NonNull
        @Override
        public AcknowledgementViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemAcknowledgementBinding binding = ListItemAcknowledgementBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new AcknowledgementViewHolder(binding, itemClickCallback);
        }

        @Override
        public void onBindViewHolder(@NonNull AcknowledgementViewHolder holder, int position) {
            holder.bind(getItem(position));
        }

        public static class DiffCallback extends DiffUtil.ItemCallback<Acknowledgement> {

            @Override
            public boolean areItemsTheSame(@NonNull Acknowledgement oldItem,
                                           @NonNull Acknowledgement newItem) {
                return oldItem.name.equals(newItem.name);
            }

            @Override
            public boolean areContentsTheSame(@NonNull Acknowledgement oldItem,
                                              @NonNull Acknowledgement newItem) {
                return false;
            }
        }

        private static class AcknowledgementViewHolder extends RecyclerView.ViewHolder {

            private final ListItemAcknowledgementBinding binding;
            private final Consumer<Acknowledgement> callback;

            public AcknowledgementViewHolder(@NonNull ListItemAcknowledgementBinding binding,
                                             @NonNull Consumer<Acknowledgement> callback) {
                super(binding.getRoot());
                this.binding = binding;
                this.callback = callback;
            }

            public void bind(@NonNull Acknowledgement project) {
                binding.imageIcon.setImageResource(project.iconResId);
                binding.textName.setText(project.name);
                binding.textLicense.setText(project.license);
                binding.textDescription.setText(project.description);
                binding.getRoot().setOnClickListener(v -> callback.accept(project));
            }
        }
    }

    private static class Acknowledgement {

        final int iconResId;
        final String name;
        final String license;
        final String description;
        final String url;

        Acknowledgement(int iconResId, @NonNull String name, @NonNull String license,
                        @NonNull String description, @NonNull String url) {
            this.iconResId = iconResId;
            this.name = name;
            this.license = license;
            this.description = description;
            this.url = url;
        }
    }
}
