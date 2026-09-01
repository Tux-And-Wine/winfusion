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
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.fex.FEXPreset;
import com.winfusion.core.fex.FEXPresetManager;
import com.winfusion.core.fex.exception.FEXProfileBadFormatException;
import com.winfusion.databinding.ActivityFexPresetEditorBinding;
import com.winfusion.databinding.ListItemFexPresetBinding;
import com.winfusion.dialog.FEXPresetNameDialog;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * FEX 预设管理页，逻辑与 {@link Box64PresetEditorActivity} 一致。
 */
public class FEXPresetEditorActivity extends AppCompatActivity {

    private ActivityFexPresetEditorBinding binding;
    private PresetAdapter adapter;
    private final List<FEXPreset> presets = new ArrayList<>();

    private final ActivityResultLauncher<String> importLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::onImportResult);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityFexPresetEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        binding.layoutAppbar.textTitle.setText(R.string.manage_fex_presets);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v -> finish());

        binding.listPresets.setLayoutManager(new LinearLayoutManager(this));
        adapter = new PresetAdapter();
        binding.listPresets.setAdapter(adapter);

        binding.buttonImport.setOnClickListener(v -> importLauncher.launch("application/json"));

        refreshPresets();
    }

    private void refreshPresets() {
        presets.clear();
        presets.addAll(FEXPresetManager.getCustomPresets(this));
        adapter.notifyDataSetChanged();
    }

    private void showViewDialog(@NonNull FEXPreset preset) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(preset.getName())
                .setMessage(formatParams(preset))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private String formatParams(@NonNull FEXPreset preset) {
        StringBuilder sb = new StringBuilder();
        for (EnvItem item : preset.getEnvItems())
            sb.append(item.getKey()).append(" = ").append(item.getValue()).append('\n');
        return sb.toString();
    }

    private void onImportResult(@Nullable Uri uri) {
        if (uri == null)
            return;
        try {
            FEXPreset preset = FEXPresetManager.parsePresetFromUri(this, uri);
            FEXPresetNameDialog.confirmAndRenameIfConflict(this, preset.getName(),
                    finalName -> {
                        preset.setName(finalName);
                        try {
                            FEXPresetManager.addCustomPreset(this, preset);
                            refreshPresets();
                            Toast.makeText(this, R.string.preset_imported, Toast.LENGTH_SHORT).show();
                        } catch (IOException e) {
                            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
                        }
                    });
        } catch (IOException | FEXProfileBadFormatException e) {
            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void exportPreset(@NonNull FEXPreset preset) {
        try {
            Uri uri = FEXPresetManager.exportPreset(this, preset);
            Toast.makeText(this, R.string.preset_exported + " " + uri.getPath(),
                    Toast.LENGTH_SHORT).show();
        } catch (IOException e) {
            Toast.makeText(this, R.string.preset_import_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void deletePreset(@NonNull FEXPreset preset) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.delete_preset_confirm)
                .setPositiveButton(R.string.delete_preset, (dialog, which) -> {
                    try {
                        FEXPresetManager.removeCustomPreset(this, preset.getName());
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
            ListItemFexPresetBinding itemBinding = ListItemFexPresetBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            FEXPreset preset = presets.get(position);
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
            final ListItemFexPresetBinding binding;

            Holder(@NonNull ListItemFexPresetBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
