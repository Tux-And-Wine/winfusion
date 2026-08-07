package com.winfusion.activity;

import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.databinding.ActivityBox64PresetEditorBinding;
import com.winfusion.databinding.ListItemBox64PresetBinding;
import com.winfusion.dialog.Box64PresetNameDialog;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class Box64PresetEditorActivity extends AppCompatActivity {

    private ActivityBox64PresetEditorBinding binding;
    private PresetAdapter adapter;
    private final List<Box64Preset> presets = new ArrayList<>();

    private final ActivityResultLauncher<String> importLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::onImportResult);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityBox64PresetEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        binding.layoutAppbar.textTitle.setText(R.string.manage_box64_presets);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v -> finish());

        binding.listPresets.setLayoutManager(new LinearLayoutManager(this));
        adapter = new PresetAdapter();
        binding.listPresets.setAdapter(adapter);

        binding.buttonImport.setOnClickListener(v -> importLauncher.launch("application/json"));

        refreshPresets();
    }

    private void refreshPresets() {
        presets.clear();
        presets.addAll(Box64PresetManager.getCustomPresets(this));
        adapter.notifyDataSetChanged();
    }

    private void showViewDialog(@NonNull Box64Preset preset) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(preset.getName())
                .setMessage(formatParams(preset))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private String formatParams(@NonNull Box64Preset preset) {
        StringBuilder sb = new StringBuilder();
        for (EnvItem item : preset.getEnvItems())
            sb.append(item.getKey()).append(" = ").append(item.getValue()).append('\n');
        return sb.toString();
    }

    private void onImportResult(@Nullable Uri uri) {
        if (uri == null)
            return;
        try {
            Box64Preset preset = Box64PresetManager.parsePresetFromUri(this, uri);
            Box64PresetNameDialog.confirmAndRenameIfConflict(this, preset.getName(),
                    finalName -> {
                        preset.setName(finalName);
                        try {
                            Box64PresetManager.addCustomPreset(this, preset);
                            refreshPresets();
                            Toast.makeText(this, R.string.preset_imported, Toast.LENGTH_SHORT).show();
                        } catch (IOException e) {
                            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
                        }
                    });
        } catch (IOException | Box64ProfileBadFormatException e) {
            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void exportPreset(@NonNull Box64Preset preset) {
        try {
            Uri uri = Box64PresetManager.exportPreset(this, preset);
            Toast.makeText(this, R.string.preset_exported + " " + uri.getPath(),
                    Toast.LENGTH_SHORT).show();
        } catch (IOException e) {
            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void deletePreset(@NonNull Box64Preset preset) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.delete_preset_confirm)
                .setPositiveButton(R.string.delete_preset, (dialog, which) -> {
                    try {
                        Box64PresetManager.removeCustomPreset(this, preset.getName());
                        refreshPresets();
                    } catch (IOException ignored) {
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private class PresetAdapter extends RecyclerView.Adapter<PresetAdapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemBox64PresetBinding itemBinding = ListItemBox64PresetBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Box64Preset preset = presets.get(position);
            holder.binding.textPresetName.setText(preset.getName());
            holder.binding.buttonView.setOnClickListener(v -> showViewDialog(preset));
            holder.binding.buttonExport.setOnClickListener(v -> exportPreset(preset));
            holder.binding.buttonDelete.setOnClickListener(v -> deletePreset(preset));
        }

        @Override
        public int getItemCount() {
            return presets.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ListItemBox64PresetBinding binding;

            Holder(@NonNull ListItemBox64PresetBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
