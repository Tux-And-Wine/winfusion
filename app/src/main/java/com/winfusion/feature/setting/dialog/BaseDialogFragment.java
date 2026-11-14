package com.winfusion.feature.setting.dialog;

import android.content.DialogInterface;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

/**
 * 设置类对话框的公共基类。
 *
 * <p>只管生命周期回调的分发，不做任何尺寸干预。对话框的宽度、圆角、标题字号、
 * 按钮栏全部由 MD3 的 {@code materialAlertDialogTheme} 决定 —— 参考项目
 * （AppManager）里没有任何一处 {@code setLayout()} 调用，这里也不应该加。</p>
 */
public class BaseDialogFragment extends DialogFragment {

    private static final Runnable DEFAULT_RUNNABLE = () -> {
        // do nothing
    };

    protected Runnable onDismissCallback;

    public BaseDialogFragment() {
        super();
    }

    public BaseDialogFragment(@Nullable Runnable onDismissCallback) {
        this.onDismissCallback = onDismissCallback == null ? DEFAULT_RUNNABLE : onDismissCallback;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (onDismissCallback == null)
            dismissAllowingStateLoss();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        super.onDismiss(dialog);
        onDismissCallback.run();
    }
}
