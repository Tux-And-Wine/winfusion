package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogTextOutputBinding;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本输出弹窗：等宽字体、可滚动、可长按选择、一键复制。
 * <p>
 * 用于展示 gst-inspect / gst-launch 等命令的输出。内容行数有渲染上限，
 * 超出部分只保留前若干行并给出提示，避免把超大输出塞进一个 TextView。
 * </p>
 */
public class TextOutputDialogFragment extends DialogFragment {

    private static final String ARG_TITLE = "title";
    private static final String ARG_LINES = "lines";

    /** 最多渲染的行数。 */
    private static final int MAX_RENDERED_LINES = 1500;

    private DialogTextOutputBinding binding;
    private String outputText = "";

    /**
     * 创建弹窗。
     *
     * @param titleResId 标题字符串资源
     * @param lines      输出内容（可为空）
     */
    @NonNull
    public static TextOutputDialogFragment newInstance(@StringRes int titleResId,
                                                       @Nullable List<String> lines) {
        TextOutputDialogFragment fragment = new TextOutputDialogFragment();
        Bundle args = new Bundle();
        args.putInt(ARG_TITLE, titleResId);
        args.putStringArrayList(ARG_LINES,
                lines == null ? new ArrayList<>() : new ArrayList<>(lines));
        fragment.setArguments(args);
        return fragment;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogTextOutputBinding.inflate(getLayoutInflater());

        Bundle args = getArguments();
        int titleResId = args == null ? 0 : args.getInt(ARG_TITLE, 0);
        ArrayList<String> lines = args == null ? null : args.getStringArrayList(ARG_LINES);
        outputText = render(lines);
        binding.textOutput.setText(outputText);

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(titleResId == 0 ? getString(R.string.details) : getString(titleResId))
                .setView(binding.getRoot())
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.copy, (dialog, which) ->
                        TextUtils.copyTextToClipboard(requireContext(), outputText))
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    @NonNull
    private String render(@Nullable List<String> lines) {
        if (lines == null || lines.isEmpty())
            return getString(R.string.gst_no_output);
        if (lines.size() <= MAX_RENDERED_LINES)
            return String.join("\n", lines);

        ArrayList<String> visible = new ArrayList<>(
                lines.subList(0, MAX_RENDERED_LINES));
        visible.add(getString(R.string.gst_output_truncated, MAX_RENDERED_LINES, lines.size()));
        return String.join("\n", visible);
    }
}
