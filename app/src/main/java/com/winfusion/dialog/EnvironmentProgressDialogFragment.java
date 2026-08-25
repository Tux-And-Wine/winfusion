package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.MutableLiveData;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.databinding.DialogEnvironmentProgressBinding;

/**
 * 环境配置进度对话框。
 * <p>
 * 用于应用首次启动时配置 Rootfs 与内置 WFP 包，
 * 与启动容器时的 {@link LaunchProgressDialogFragment} 相互独立。
 * 标题保存在 FragmentArguments 中，页面旋转重建后自动恢复；
 * 进度由 ViewModel 经 LiveData 驱动。
 * </p>
 */
public class EnvironmentProgressDialogFragment extends DialogFragment {

    private static final String KEY_TITLE = "title";

    private DialogEnvironmentProgressBinding binding;
    // 进度跨旋转保持：null 表示不确定模式
    private final MutableLiveData<Integer> progressData = new MutableLiveData<>();

    public EnvironmentProgressDialogFragment() {
        super();
    }

    /**
     * 设置标题；必须在 show 之前调用，标题随 Arguments 在重建后恢复。
     */
    public void setTitle(@NonNull String title) {
        if (getArguments() == null)
            setArguments(new Bundle());
        getArguments().putString(KEY_TITLE, title);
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

        Bundle args = getArguments();
        if (args != null && args.containsKey(KEY_TITLE))
            binding.textTitle.setText(args.getString(KEY_TITLE));

        // 重建后到收到下一次进度回调前，先按不确定模式展示，避免闪现 0%
        binding.progressLaunch.setIndeterminate(true);

        // 标准 MD3 对话框容器：圆角、配色、横竖屏尺寸均由 Material 主题接管
        Dialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
        dialog.setCancelable(false);
        // 限制对话框宽度（屏幕的 85%），避免内容过长时撑满屏幕
        dialog.getWindow().setLayout(
                (int) (requireContext().getResources().getDisplayMetrics().widthPixels * 0.85f),
                WindowManager.LayoutParams.WRAP_CONTENT);

        setupObservers();
        return dialog;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    public void setProgress(int progress) {
        progressData.postValue(Math.max(0, Math.min(progress, 100)));
    }

    public void setIndeterminate() {
        progressData.postValue(null);
    }

    private void setupObservers() {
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
