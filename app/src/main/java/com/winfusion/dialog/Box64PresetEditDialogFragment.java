package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.databinding.DialogBox64PresetEditBinding;
import com.winfusion.databinding.ListItemEnvVarEditBinding;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Box64 预设编辑对话框。
 * <p>
 * 参数列表来自 assets/builtin/box64_env_vars.json，未在预设中设置的参数使用默认值；
 * 保存时全部参数写回预设。
 * </p>
 */
public class Box64PresetEditDialogFragment extends DialogFragment {

    private final Box64Preset preset;
    private final boolean readonly;
    private final Consumer<Box64Preset> onConfirm;
    private final List<VarRow> varRows = new ArrayList<>();
    private DialogBox64PresetEditBinding binding;

    public Box64PresetEditDialogFragment() {
        preset = null;
        readonly = true;
        onConfirm = null;
    }

    public Box64PresetEditDialogFragment(@NonNull Box64Preset preset, boolean readonly,
                                          @NonNull Consumer<Box64Preset> onConfirm) {
        this.preset = new Box64Preset(preset);
        this.readonly = readonly;
        this.onConfirm = onConfirm;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        if (preset == null)
            return new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.preset_import_failed)
                    .setPositiveButton(android.R.string.ok, null)
                    .create();
        binding = DialogBox64PresetEditBinding.inflate(getLayoutInflater());
        binding.editPresetName.setText(preset.getName());
        binding.editPresetName.setEnabled(!readonly);
        binding.listEnvVars.setLayoutManager(new LinearLayoutManager(requireContext()));

        loadVarRows();
        binding.listEnvVars.setAdapter(new EnvVarAdapter());

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(readonly ? R.string.view_preset : R.string.edit_preset)
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (readonly || onConfirm == null)
                        return;
                    String name = binding.editPresetName.getText().toString().trim();
                    if (name.isEmpty())
                        return;
                    preset.setName(name);
                    preset.setBuiltin(false);
                    preset.clear();
                    for (VarRow row : varRows) {
                        if (!row.value.isEmpty())
                            preset.addEnvItem(new EnvItem(row.key, row.value));
                    }
                    onConfirm.accept(preset);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
    }

    private void loadVarRows() {
        varRows.clear();
        Map<String, String> presetValues = new HashMap<>();
        for (EnvItem item : preset.getEnvItems())
            presetValues.put(item.getKey(), item.getValue());

        try {
            String json = FileUtils.readTextFromAssets(requireContext(), "builtin/box64_env_vars.json");
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                String key = obj.getString("name");
                String defaultValue = obj.optString("defaultValue", "");
                varRows.add(new VarRow(key,
                        presetValues.getOrDefault(key, defaultValue)));
            }
        } catch (IOException | JSONException | RuntimeException e) {
            // 变量列表缺失或损坏时退化为预设自身参数
            for (EnvItem item : preset.getEnvItems())
                varRows.add(new VarRow(item.getKey(), item.getValue()));
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private static class VarRow {
        final String key;
        String value;

        VarRow(String key, String value) {
            this.key = key;
            this.value = value;
        }
    }

    private class EnvVarAdapter extends androidx.recyclerview.widget.RecyclerView.Adapter<EnvVarAdapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull android.view.ViewGroup parent, int viewType) {
            ListItemEnvVarEditBinding itemBinding = ListItemEnvVarEditBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            VarRow row = varRows.get(position);
            holder.binding.textEnvKey.setText(row.key);
            EditText input = holder.binding.editEnvValue;
            input.setText(row.value);
            input.setEnabled(!readonly);
            input.removeTextChangedListener(holder.textWatcher);
            input.addTextChangedListener(holder.textWatcher);
        }

        @Override
        public int getItemCount() {
            return varRows.size();
        }

        class Holder extends androidx.recyclerview.widget.RecyclerView.ViewHolder {
            final ListItemEnvVarEditBinding binding;
            final android.text.TextWatcher textWatcher;

            Holder(@NonNull ListItemEnvVarEditBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
                textWatcher = new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                    }

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                    }

                    @Override
                    public void afterTextChanged(android.text.Editable s) {
                        int position = getBindingAdapterPosition();
                        if (position >= 0 && position < varRows.size())
                            varRows.get(position).value = s.toString().trim();
                    }
                };
            }
        }
    }
}
