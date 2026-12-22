package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogDownloadProgressBinding;
import com.winfusion.feature.content.ContentManagerViewModel;

/**
 * 远程组件下载进度对话框：显示下载百分比，并提供取消入口。
 */
public class DownloadProgressDialogFragment extends DialogFragment {

    private DialogDownloadProgressBinding binding;
    private ContentManagerViewModel viewModel;

    public DownloadProgressDialogFragment() {
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCancelable(false);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogDownloadProgressBinding.inflate(getLayoutInflater());
        viewModel = new ViewModelProvider(requireActivity()).get(ContentManagerViewModel.class);

        binding.buttonCancel.setOnClickListener(v -> viewModel.cancelRemoteDownload());
        binding.progressDownload.setIndeterminate(true);

        Dialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
        dialog.setCancelable(false);

        viewModel.getDownloadState().observe(this, state -> {
            if (state == null) {
                dismissAllowingStateLoss();
                return;
            }
            if (binding == null)
                return;
            binding.textTitle.setText(getString(R.string.downloading_content, state.name));
            boolean indeterminate = state.percent < 0;
            binding.progressDownload.setIndeterminate(indeterminate);
            binding.textProgress.setVisibility(indeterminate ? View.GONE : View.VISIBLE);
            if (!indeterminate) {
                binding.progressDownload.setProgressCompat(state.percent, true);
                binding.textProgress.setText(state.percent + "%");
            }
        });
        return dialog;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
