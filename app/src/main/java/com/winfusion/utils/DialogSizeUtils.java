package com.winfusion.utils;

import android.app.Dialog;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;

/**
 * 对话框尺寸响应式适配工具。
 * <p>
 * 在 {@link DialogFragment#onStart()} 中调用 {@link #fitToScreen(DialogFragment)}，
 * 按屏幕宽度自动设置对话框宽度，保证 360dp 小屏到 2k 大屏均有合理显示效果。
 * 宽度上限 560dp，两侧各留 16dp margin；小屏时对话框随屏幕宽度等比缩放。
 * </p>
 */
public final class DialogSizeUtils {

    private static final int MAX_DIALOG_WIDTH_DP = 560;
    private static final int DIALOG_HORIZONTAL_MARGIN_DP = 16;

    private DialogSizeUtils() {

    }

    /**
     * 按屏幕宽度自适应对话框宽度，高度保持 WRAP_CONTENT。
     * <p>
     * 仅在 {@code onStart()} 中调用一次，读取 DisplayMetrics 无额外开销。
     * </p>
     *
     * @param fragment 当前 DialogFragment 实例
     */
    public static void fitToScreen(@NonNull DialogFragment fragment) {
        Dialog dialog = fragment.getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;

        int widthPx = calculateWidthPx(fragment);
        dialog.getWindow().setLayout(widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private static int calculateWidthPx(@NonNull DialogFragment fragment) {
        float density = fragment.requireContext().getResources().getDisplayMetrics().density;
        int screenWidthDp = Math.round(
                fragment.requireContext().getResources().getDisplayMetrics().widthPixels / density);
        int maxMarginTotal = DIALOG_HORIZONTAL_MARGIN_DP * 2;
        int targetWidthDp = Math.min(MAX_DIALOG_WIDTH_DP, screenWidthDp - maxMarginTotal);
        return Math.round(targetWidthDp * density);
    }
}
