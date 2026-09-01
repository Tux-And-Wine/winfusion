package com.winfusion.dialog;

import android.content.Context;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.fex.FEXPresetManager;

import java.util.function.Consumer;

/**
 * FEX 预设重名冲突处理工具，逻辑与 {@link Box64PresetNameDialog} 一致。
 */
public final class FEXPresetNameDialog {

    private FEXPresetNameDialog() {
    }

    public static void confirmAndRenameIfConflict(@NonNull Context context,
                                                  @NonNull String suggestedName,
                                                  @NonNull Consumer<String> onConfirmed) {
        if (!FEXPresetManager.isPresetNameExists(context, suggestedName)) {
            onConfirmed.accept(suggestedName);
            return;
        }
        new MaterialAlertDialogBuilder(context)
                .setMessage(context.getString(R.string.preset_name_conflict, suggestedName))
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        showRenameInput(context, suggestedName, onConfirmed))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showRenameInput(@NonNull Context context, @NonNull String prefilled,
                                        @NonNull Consumer<String> onConfirmed) {
        EditText input = new EditText(context);
        input.setText(prefilled);
        input.setSelection(prefilled.length());

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.preset_name)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        Toast.makeText(context, R.string.empty_preset_name, Toast.LENGTH_SHORT).show();
                        showRenameInput(context, prefilled, onConfirmed);
                        return;
                    }
                    if (FEXPresetManager.isPresetNameExists(context, name)) {
                        Toast.makeText(context, R.string.preset_name_still_conflict,
                                Toast.LENGTH_SHORT).show();
                        showRenameInput(context, name, onConfirmed);
                        return;
                    }
                    onConfirmed.accept(name);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
