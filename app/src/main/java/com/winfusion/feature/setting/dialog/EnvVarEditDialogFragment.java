package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogEnvVarEditBinding;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

/**
 * 环境变量编辑对话框。
 * <p>
 * 通过 {@link #newInstance(String, String)} 传入待编辑的变量名与值；
 * 编辑结果通过 {@link EnvVarEditListener} 回调返回。回调在视图销毁时被置空，
 * 避免持有已销毁的页面引用造成内存泄漏。
 * </p>
 */
public class EnvVarEditDialogFragment extends DialogFragment {

    private static final String ARG_NAME = "name";
    private static final String ARG_VALUE = "value";
    private static final int MAX_DIALOG_WIDTH_DP = 560;

    public interface EnvVarEditListener {
        void onEnvVarEdited(@NonNull String name, @NonNull String value);
    }

    @Nullable
    private EnvVarEditListener listener;
    private DialogEnvVarEditBinding binding;

    public EnvVarEditDialogFragment() {
        super();
    }

    @NonNull
    public static EnvVarEditDialogFragment newInstance(@NonNull String name, @NonNull String value) {
        EnvVarEditDialogFragment fragment = new EnvVarEditDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_NAME, name);
        args.putString(ARG_VALUE, value);
        fragment.setArguments(args);
        return fragment;
    }

    public void setEnvVarEditListener(@Nullable EnvVarEditListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogEnvVarEditBinding.inflate(getLayoutInflater());
        Bundle args = getArguments();
        if (args != null) {
            binding.editName.setText(args.getString(ARG_NAME, ""));
            binding.editValue.setText(args.getString(ARG_VALUE, ""));
        }

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.env_var_edit)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (listener == null || binding == null)
                        return;
                    Editable name = binding.editName.getText();
                    Editable value = binding.editValue.getText();
                    listener.onEnvVarEdited(
                            TextUtils.collapseLineBreaks(name == null ? "" : name.toString()),
                            TextUtils.collapseLineBreaks(value == null ? "" : value.toString()));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        adaptDialogWidth();
    }

    private void adaptDialogWidth() {
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        Context context = getContext();
        if (context == null)
            return;
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int horizontalMargin = UiUtils.dpToPx(context, 48f);
        int maxWidth = UiUtils.dpToPx(context, MAX_DIALOG_WIDTH_DP);
        int width = Math.min(screenWidth - horizontalMargin, maxWidth);
        if (width <= 0)
            return;
        dialog.getWindow().setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        listener = null;
    }
}
