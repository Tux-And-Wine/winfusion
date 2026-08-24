package com.winfusion.dialog;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogLogBinding;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.launcher.log.WineLogFile;
import com.winfusion.utils.LifecycleUi;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 容器日志弹窗。
 * <p>
 * 实时展示容器日志，支持暂停滚动、清理、导出到
 * {@code /sdcard/Download/WinFusion/output_logs.txt} 与取消。
 * </p>
 */
public class LogDialogFragment extends DialogFragment {

    private static final String TAG = "LogDialogFragment";
    private static final int MAX_RENDERED_LINES = 2000;
    private static final int MAX_DIALOG_DP = 560;

    private DialogLogBinding binding;
    private WineLog wineLog;
    private boolean paused;
    private int renderedLines;
    private ExecutorService exportExecutor;
    private int targetWidthPx;

    private final WineLog.WineLogListener listener = new WineLog.WineLogListener() {
        @Override
        public void onLogLine(@NonNull String line) {
            LifecycleUi.post(LogDialogFragment.this, () -> appendLine(line));
        }

        @Override
        public void onLogCleared() {
            LifecycleUi.post(LogDialogFragment.this, () -> {
                if (binding == null)
                    return;
                binding.textLog.setText("");
                renderedLines = 0;
            });
        }
    };

    public LogDialogFragment() {
    }

    public LogDialogFragment(@Nullable WineLog wineLog) {
        this.wineLog = wineLog;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCancelable(true);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogLogBinding.inflate(getLayoutInflater());
        setupButtons();
        sizeToScreen();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        if (wineLog != null)
            wineLog.addListener(listener);
        Dialog dialog = getDialog();
        // 明确设计：点击空白处不关闭弹窗，只能通过"取消"按钮关闭
        if (dialog != null)
            dialog.setCanceledOnTouchOutside(false);
        if (dialog != null && dialog.getWindow() != null && targetWidthPx > 0) {
            dialog.getWindow().setLayout(targetWidthPx,
                    android.view.WindowManager.LayoutParams.WRAP_CONTENT);
            applyDialogColors();
        }
        renderSnapshot();
    }

    @Override
    public void onStop() {
        if (wineLog != null)
            wineLog.removeListener(listener);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        if (exportExecutor != null) {
            exportExecutor.shutdownNow();
            exportExecutor = null;
        }
        binding = null;
        super.onDestroy();
    }

    private void setupButtons() {
        binding.textPause.setOnClickListener(v -> togglePause());
        binding.textClear.setOnClickListener(v -> {
            if (wineLog != null)
                wineLog.clear();
        });
        binding.textExport.setOnClickListener(v -> exportLog());
        binding.textCancel.setOnClickListener(v -> dismiss());
    }

    private void togglePause() {
        paused = !paused;
        binding.textPause.setText(paused ? R.string.resume : R.string.pause);
        if (!paused) {
            // 恢复时跳到最新日志并跟随滚动
            renderSnapshot();
            scrollToBottom();
        }
    }

    private void renderSnapshot() {
        if (binding == null || wineLog == null)
            return;
        List<String> snapshot = wineLog.snapshot();
        StringBuilder builder = new StringBuilder(snapshot.size() * 32);
        for (String line : snapshot)
            builder.append(line).append('\n');
        binding.textLog.setText(builder.toString());
        renderedLines = snapshot.size();
        scrollToBottom();
    }

    private void appendLine(@NonNull String line) {
        if (binding == null || paused)
            return;
        if (renderedLines >= MAX_RENDERED_LINES)
            renderSnapshot();
        binding.textLog.append(line);
        binding.textLog.append("\n");
        renderedLines++;
        scrollToBottom();
    }

    private void scrollToBottom() {
        binding.scrollLog.post(() -> {
            if (binding == null)
                return;
            View content = binding.scrollLog.getChildAt(0);
            if (content == null)
                return;
            int scrollRange = Math.max(0, content.getHeight() +
                    binding.scrollLog.getPaddingTop() + binding.scrollLog.getPaddingBottom() -
                    binding.scrollLog.getHeight());
            binding.scrollLog.scrollTo(0, scrollRange);
        });
    }

    /**
     * 弹窗尺寸一开始就固定为屏幕内尽可能大的大小。
     * 日志文本框（ScrollView）使用固定像素高度，不随日志内容变化；
     * 根布局宽度显式指定，保证底部按钮的 layout_weight 正常分配。
     */
    private void sizeToScreen() {
        android.content.res.Resources resources = requireContext().getResources();
        float density = resources.getDisplayMetrics().density;
        int widthDp = Math.round(resources.getDisplayMetrics().widthPixels / density);
        int heightDp = Math.round(resources.getDisplayMetrics().heightPixels / density);

        // 日志文本框固定高度：横屏竖屏都按屏幕自适应，但一旦确定就是固定值。
        // 小标题+文字操作栏占位更少，日志区能获得更大高度。
        int scrollDp = Math.max(140, Math.min(480, heightDp - 170));
        int scrollHeightPx = Math.round(scrollDp * density);
        ViewGroup.LayoutParams scrollParams = binding.scrollLog.getLayoutParams();
        scrollParams.height = scrollHeightPx;
        binding.scrollLog.setLayoutParams(scrollParams);

        targetWidthPx = Math.round(Math.min(MAX_DIALOG_DP, widthDp - 16) * density);

        // 注意：ViewBinding 根视图未挂载时 getLayoutParams() 为 null，必须新建 LayoutParams
        LinearLayout.LayoutParams rootParams =
                new LinearLayout.LayoutParams(targetWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT);
        binding.getRoot().setLayoutParams(rootParams);
    }

    /**
     * 按当前深色/浅色模式选择中性背景色（不用主题色，避免偏蓝），
     * 并显式锁定日志文字颜色，保证深色模式下白字配深底、浅色模式下黑字配浅底。
     */
    private void applyDialogColors() {
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null || binding == null)
            return;
        boolean dark = isDarkMode();
        // 窗口背景约 75% 不透明度，日志区保持完全不透明以保证日志可读性
        int windowColor = dark ? 0xC01C1C1C : 0xC0F0F0F0;
        int logAreaColor = dark ? 0xFF242424 : 0xFFE9E9E9;
        int textColor = dark ? 0xFFD6D6D6 : 0xFF1F1F1F;

        binding.scrollLog.setBackgroundColor(logAreaColor);
        binding.textLog.setTextColor(textColor);

        GradientDrawable background = new GradientDrawable();
        background.setColor(windowColor);
        background.setCornerRadius(dp(28));
        dialog.getWindow().setBackgroundDrawable(background);
    }

    private boolean isDarkMode() {
        int mode = requireContext().getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private int dp(int value) {
        return Math.round(value * requireContext().getResources().getDisplayMetrics().density);
    }

    private void exportLog() {
        if (wineLog == null)
            return;
        // 只持有 application context 写文件，避免导出线程拖住 Activity
        Context appContext = requireContext().getApplicationContext();
        List<String> snapshot = new ArrayList<>(wineLog.snapshot());
        if (exportExecutor == null)
            exportExecutor = Executors.newSingleThreadExecutor(newThreadFactory());
        exportExecutor.execute(() -> {
            boolean success = writeExportFile(appContext, snapshot);
            LifecycleUi.post(LogDialogFragment.this, () ->
                    Toast.makeText(requireContext().getApplicationContext(),
                            success ? R.string.log_exported : R.string.log_export_failed,
                            Toast.LENGTH_SHORT).show());
        });
    }

    private static boolean writeExportFile(@NonNull Context context,
                                           @NonNull List<String> lines) {
        try (OutputStream outputStream = WineLogFile.openTruncated(context,
                WineLogFile.OUTPUT_FILE_NAME);
             BufferedWriter writer = new BufferedWriter(
                     new OutputStreamWriter(outputStream, StandardCharsets.UTF_8))) {
            for (String line : lines) {
                writer.write(line);
                writer.newLine();
            }
            writer.flush();
            return true;
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Failed to export log.", e);
            return false;
        }
    }

    @NonNull
    private static ThreadFactory newThreadFactory() {
        final AtomicLong id = new AtomicLong();
        return runnable -> {
            Thread thread = new Thread(runnable, "winfusion-log-export-" + id.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
