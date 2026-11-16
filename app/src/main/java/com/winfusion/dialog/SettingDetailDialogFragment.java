package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.databinding.DialogSettingDetailBinding;

/**
 * 设置项的详情弹窗。
 *
 * <p>列表行只显示一句简短提示，注册表路径、取值编码这类长说明收在这里：
 * 用户点标题右侧的详情入口才展开。这样长文本不会把列表淹掉，需要时又查得到。</p>
 *
 * <p>用法：{@code SettingDetailDialogFragment.newInstance(titleRes, detailRes).show(...)}</p>
 */
public class SettingDetailDialogFragment extends DialogFragment {

    private static final String ARG_TITLE = "title";
    private static final String ARG_DETAIL = "detail";

    /**
     * 创建实例。
     *
     * @param titleRes  标题资源 id（通常就是设置项的标题）
     * @param detailRes 详细说明资源 id
     */
    @NonNull
    public static SettingDetailDialogFragment newInstance(@StringRes int titleRes,
                                                         @StringRes int detailRes) {
        SettingDetailDialogFragment fragment = new SettingDetailDialogFragment();
        Bundle args = new Bundle();
        args.putInt(ARG_TITLE, titleRes);
        args.putInt(ARG_DETAIL, detailRes);
        fragment.setArguments(args);
        return fragment;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        DialogSettingDetailBinding binding =
                DialogSettingDetailBinding.inflate(getLayoutInflater());

        Bundle args = getArguments();
        if (args != null) {
            binding.textTitle.setText(args.getInt(ARG_TITLE));
            binding.textDetail.setText(args.getInt(ARG_DETAIL));
        }
        binding.textClose.setOnClickListener(v -> dismiss());

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }
}
