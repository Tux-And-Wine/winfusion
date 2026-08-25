package com.winfusion.dialog;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.MutableLiveData;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.databinding.DialogLaunchProgressBinding;

public class LaunchProgressDialogFragment extends DialogFragment {

    private DialogLaunchProgressBinding binding;
    private final MutableLiveData<String> titleData = new MutableLiveData<>();
    private final MutableLiveData<String> stageData = new MutableLiveData<>();
    private final MutableLiveData<Bitmap> iconData = new MutableLiveData<>();
    private final MutableLiveData<Integer> progressData = new MutableLiveData<>();

    public LaunchProgressDialogFragment() {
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
        binding = DialogLaunchProgressBinding.inflate(getLayoutInflater());

        // 标准 MD3 对话框容器：圆角、配色、横竖屏尺寸均由 Material 主题接管
        Dialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
        dialog.setCancelable(false);
        // 限制对话框宽度（屏幕的 45%），避免内容过长时撑满屏幕
        dialog.getWindow().setLayout(
                (int) (requireContext().getResources().getDisplayMetrics().widthPixels * 0.45f),
                WindowManager.LayoutParams.WRAP_CONTENT);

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

    public void setStage(@NonNull String stage) {
        stageData.postValue(stage);
    }

    public void setIcon(@NonNull Bitmap bitmap) {
        iconData.postValue(bitmap);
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

        stageData.observe(this, s -> {
            if (s != null && binding != null)
                binding.textStage.setText(s);
        });

        iconData.observe(this, b -> {
            if (b != null && binding != null)
                binding.imageIcon.setImageBitmap(b);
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
