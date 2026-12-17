package com.winfusion.dialog;

import android.content.Context;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64RcManager;

import java.util.function.Consumer;

/**
 * 自定义 Box64 配置文件的名称处理工具。
 *
 * <p>导入或新建前调用：{@link #confirmAndRenameIfConflict} 在名称与现有文件冲突、或使用了
 * 保留名 {@code builtin} 时询问是否改名；{@link #promptForName} 用于新建时直接输入名称。
 * 名称确认可用后回调给调用方。</p>
 */
public final class Box64RcNameDialog {

    private Box64RcNameDialog() {
    }

    /**
     * 名称不可用时（冲突或保留名）提示并改名，可用时直接回调。
     *
     * @param context       上下文
     * @param suggestedName 建议名称
     * @param onConfirmed   名称确定可用的回调
     */
    public static void confirmAndRenameIfConflict(@NonNull Context context,
                                                  @NonNull String suggestedName,
                                                  @NonNull Consumer<String> onConfirmed) {
        String name = suggestedName.trim();
        if (!Box64RcManager.exists(context, name)) {
            onConfirmed.accept(name);
            return;
        }
        String message = Box64RcManager.isReservedName(name)
                ? context.getString(R.string.box64_rc_name_reserved)
                : context.getString(R.string.box64_rc_name_conflict, name);
        new MaterialAlertDialogBuilder(context)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        showRenameInput(context, name, onConfirmed))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 直接弹出输入框要求输入一个新名称（用于新建）。
     *
     * @param context       上下文
     * @param suggestedName 预填名称，可为空
     * @param onConfirmed   名称确定可用的回调
     */
    public static void promptForName(@NonNull Context context,
                                     @NonNull String suggestedName,
                                     @NonNull Consumer<String> onConfirmed) {
        showRenameInput(context, suggestedName.trim(), onConfirmed);
    }

    private static void showRenameInput(@NonNull Context context, @NonNull String prefilled,
                                        @NonNull Consumer<String> onConfirmed) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setText(prefilled);
        input.setSelection(input.getText().length());

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.box64_rc_name)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        Toast.makeText(context, R.string.box64_rc_name_empty,
                                Toast.LENGTH_SHORT).show();
                        showRenameInput(context, prefilled, onConfirmed);
                        return;
                    }
                    if (Box64RcManager.isReservedName(name)) {
                        Toast.makeText(context, R.string.box64_rc_name_reserved,
                                Toast.LENGTH_SHORT).show();
                        showRenameInput(context, name, onConfirmed);
                        return;
                    }
                    if (Box64RcManager.exists(context, name)) {
                        Toast.makeText(context, R.string.box64_rc_name_still_conflict,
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
