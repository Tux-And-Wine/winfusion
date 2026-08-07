package com.winfusion.dialog;

import android.content.Context;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64PresetManager;

import java.util.function.Consumer;

/**
 * 预设重名冲突处理工具。
 * <p>
 * 复制/导入预设前调用 {@link #confirmAndRenameIfConflict}：
 * 目标名不冲突时直接执行；冲突时询问用户是否继续，
 * 继续则弹出输入框（预填建议名）要求改名，直到名称不冲突为止。
 * </p>
 */
public final class Box64PresetNameDialog {

    private Box64PresetNameDialog() {
    }

    /**
     * 检查建议名是否冲突并决定是否要求改名。
     *
     * @param suggestedName 建议使用的名称（复制副本名或导入的原名）
     * @param onConfirmed   名称确认可用（不冲突）后的回调
     */
    public static void confirmAndRenameIfConflict(@NonNull Context context,
                                                  @NonNull String suggestedName,
                                                  @NonNull Consumer<String> onConfirmed) {
        if (!Box64PresetManager.isPresetNameExists(context, suggestedName)) {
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
                    if (Box64PresetManager.isPresetNameExists(context, name)) {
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
