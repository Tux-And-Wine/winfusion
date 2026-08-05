package com.winfusion.dialog;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.MutableLiveData;

import com.winfusion.R;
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

        Dialog dialog = new Dialog(requireContext());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        dialog.setContentView(binding.getRoot());

        if (dialog.getWindow() != null) {
            Window window = dialog.getWindow();
            window.setBackgroundDrawableResource(R.drawable.bg_dialog_progress);
            window.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            // 整体偏上（顶部对齐 + 下移一段距离），水平居中
            window.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            float density = getResources().getDisplayMetrics().density;
            window.getAttributes().y = Math.round(126 * density);
            window.getAttributes().x = Math.round(-14 * density);
            window.setAttributes(window.getAttributes());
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
