package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.MutableLiveData;

import com.winfusion.R;
import com.winfusion.databinding.DialogEnvironmentProgressBinding;

/**
 * 环境配置进度对话框。
 * <p>
 * 用于应用首次启动时配置 Rootfs 与内置 WFP 包，竖屏紧凑布局，
 * 与启动容器时的 {@link LaunchProgressDialogFragment} 相互独立。
 * </p>
 */
public class EnvironmentProgressDialogFragment extends DialogFragment {

    private DialogEnvironmentProgressBinding binding;
    private final MutableLiveData<String> titleData = new MutableLiveData<>();
    private final MutableLiveData<Integer> progressData = new MutableLiveData<>();

    public EnvironmentProgressDialogFragment() {
        super();
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCancelable(false);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogEnvironmentProgressBinding.inflate(getLayoutInflater());

        Dialog dialog = new Dialog(requireContext());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        dialog.setContentView(binding.getRoot());

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(R.drawable.bg_dialog_progress);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        setupObservers();
        return dialog;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    public void setTitle(@NonNull String title) {
        titleData.postValue(title);
    }

    public void setProgress(int progress) {
        progressData.postValue(Math.max(0, Math.min(progress, 100)));
    }

    public void setIndeterminate() {
        progressData.postValue(null);
    }

    private void setupObservers() {
        titleData.observe(this, s -> {
            if (s != null && binding != null)
                binding.textTitle.setText(s);
        });

        progressData.observe(this, progress -> {
            if (binding == null)
                return;
            boolean indeterminate = progress == null;
            binding.progressLaunch.setIndeterminate(indeterminate);
            binding.textProgress.setVisibility(indeterminate ? View.GONE : View.VISIBLE);
            if (!indeterminate) {
                binding.progressLaunch.setProgressCompat(progress, true);
                binding.textProgress.setText(progress + "%");
            }
        });
    }
}
