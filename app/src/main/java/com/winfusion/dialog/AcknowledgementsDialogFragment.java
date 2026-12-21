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

    private static final float WIDTH_RATIO = 0.84f;
    private static final List<Acknowledgement> PROJECTS = Arrays.asList(
            new Acknowledgement(R.drawable.ic_code, "ashmem", "Apache-2.0",
                    "android.googlesource.com/platform/system/core",
                    "https://android.googlesource.com/platform/system/core/"),
            new Acknowledgement(R.drawable.ic_box64, "Box64", "MIT",
                    "ptitSeb/box64", "https://github.com/ptitSeb/box64"),
            new Acknowledgement(R.drawable.ic_code, "Cairo", "LGPL-2.1-only OR MPL-1.1",
                    "gitlab.freedesktop.org/cairo/cairo",
                    "https://gitlab.freedesktop.org/cairo/cairo"),
            new Acknowledgement(R.drawable.ic_code, "cnc-ddraw", "MIT",
                    "FunkyFr3sh/cnc-ddraw", "https://github.com/FunkyFr3sh/cnc-ddraw"),
            new Acknowledgement(R.drawable.ic_code, "D7VK", "zlib",
                    "WinterSnowfall/d7vk", "https://github.com/WinterSnowfall/d7vk"),
            new Acknowledgement(R.drawable.ic_code, "DXVK", "zlib",
                    "doitsujin/dxvk", "https://github.com/doitsujin/dxvk"),
            new Acknowledgement(R.drawable.ic_fex, "FEX-Emu", "MIT",
                    "FEX-Emu/FEX", "https://github.com/FEX-Emu/FEX"),
            new Acknowledgement(R.drawable.ic_code, "FFmpeg", "GPL-3.0-or-later",
                    "ffmpeg.org", "https://ffmpeg.org/"),
            new Acknowledgement(R.drawable.ic_code, "GLib", "LGPL-2.1-or-later",
                    "gitlab.gnome.org/GNOME/glib",
                    "https://gitlab.gnome.org/GNOME/glib"),
            new Acknowledgement(R.drawable.ic_code, "GStreamer", "LGPL-2.1-or-later",
                    "gstreamer.freedesktop.org", "https://gstreamer.freedesktop.org/"),
            new Acknowledgement(R.drawable.ic_code, "icoutils", "GPL-3.0-or-later",
                    "nongnu.org/icoutils", "https://www.nongnu.org/icoutils/"),
            new Acknowledgement(R.drawable.ic_code, "libffi", "MIT",
                    "github.com/libffi/libffi", "https://github.com/libffi/libffi"),
            new Acknowledgement(R.drawable.ic_code, "libpng", "libpng-2.0",
                    "github.com/pnggroup/libpng", "https://github.com/pnggroup/libpng"),
            new Acknowledgement(R.drawable.ic_code, "libxkbcommon", "MIT",
                    "github.com/xkbcommon/libxkbcommon",
                    "https://github.com/xkbcommon/libxkbcommon"),
            new Acknowledgement(R.drawable.ic_mesa, "Mesa 3D", "MIT",
                    "mesa3d.org", "https://www.mesa3d.org/"),
            new Acknowledgement(R.drawable.ic_code, "PCRE2",
                    "BSD-3-Clause WITH PCRE2-exception",
                    "PCRE2Project/pcre2",
                    "https://github.com/PCRE2Project/pcre2"),
            new Acknowledgement(R.drawable.ic_code, "Pixman", "MIT",
                    "pixman.org", "https://pixman.org/"),
            new Acknowledgement(R.drawable.ic_code, "Tux-Tools", "GPL-3.0",
                    "moze30/tux-tools", "https://github.com/moze30/tux-tools"),
            new Acknowledgement(R.drawable.ic_code, "vkd3d-proton", "LGPL-2.1-or-later",
                    "HansKristian-Work/vkd3d-proton",
                    "https://github.com/HansKristian-Work/vkd3d-proton"),
            new Acknowledgement(R.drawable.ic_code, "Wayland", "MIT",
                    "wayland.freedesktop.org", "https://wayland.freedesktop.org/"),
            new Acknowledgement(R.drawable.ic_code, "wayland-protocols", "MIT",
                    "gitlab.freedesktop.org/wayland/wayland-protocols",
                    "https://gitlab.freedesktop.org/wayland/wayland-protocols"),
            new Acknowledgement(R.drawable.ic_code, "Weston", "MIT",
                    "gitlab.freedesktop.org/wayland/weston",
                    "https://gitlab.freedesktop.org/wayland/weston"),
            new Acknowledgement(R.drawable.ic_code, "WFM", "MIT",
                    "Waim908/wfm", "https://github.com/Waim908/wfm"),
            new Acknowledgement(R.drawable.ic_winehq, "Wine", "LGPL-2.1-or-later",
                    "winehq.org", "https://www.winehq.org/"),
            new Acknowledgement(R.drawable.ic_code, "Winlator", "LGPL-2.1",
                    "brunodev85/winlator", "https://github.com/brunodev85/winlator")
    );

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
        adapter.submitList(PROJECTS);
        binding.textCancel.setOnClickListener(v -> dismiss());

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
