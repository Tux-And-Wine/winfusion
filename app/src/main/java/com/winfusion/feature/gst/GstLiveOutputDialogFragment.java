package com.winfusion.feature.gst;

import android.app.Dialog;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogGstLiveOutputBinding;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

import java.util.List;
import java.util.Locale;

/**
 * 解码自检的实时输出弹窗。
 * <p>
 * 播放一开始就把输出显示出来（不经过任何加载动画）：进程还在跑的时候，
 * 输出就一直在滚。界面只保留并在意「最近若干行」——{@code GST_DEBUG=5} 以上
 * 每秒可能上万行，全量渲染必然卡死；完整日志由 {@link GstSelfTestSession} 写到
 * {@code /sdcard/Download/WinFusion/gst_debug.txt}，要通读用别的工具打开即可。
 * </p>
 * <p>
 * 刷新方式是<b>轮询</b>而不是逐行回调上屏：按固定间隔比对已收到的行数，
 * 变了才重画。高输出量下这是唯一不会把主线程消息队列堆爆的做法，
 * 空闲时也几乎没有开销（会话结束时轮询自行停止）。
 * </p>
 */
public class GstLiveOutputDialogFragment extends DialogFragment {

    /** 刷新间隔：够「实时」，又不至于把主线程占满。 */
    private static final long REFRESH_INTERVAL_MS = 250;

    private static final int MAX_DIALOG_DP = 560;
    private static final int MIN_SCROLL_DP = 140;
    private static final int MAX_SCROLL_DP = 480;
    private static final int CHROME_DP = 170;

    /** 距底部不超过这个距离就认为用户在「跟随最新输出」。 */
    private static final int FOLLOW_THRESHOLD_DP = 48;

    private DialogGstLiveOutputBinding binding;

    /** 会话由页面创建并持有；弹窗在进程重建等情况下可能拿到 null。 */
    @Nullable
    private GstSelfTestSession session;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean paused;
    private long renderedCount = -1;
    private int targetWidthPx;

    public GstLiveOutputDialogFragment() {
        super();
    }

    public GstLiveOutputDialogFragment(@Nullable GstSelfTestSession session) {
        this.session = session;
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (binding == null)
                return;
            GstSelfTestSession current = session;
            if (current == null) {
                updateStatus(null);
                return;
            }
            long count = current.lineCount();
            if (!paused && count != renderedCount) {
                renderedCount = count;
                renderTail(current.tail());
            }
            updateStatus(current);
            if (current.state() == GstSelfTestSession.State.RUNNING)
                handler.postDelayed(this, REFRESH_INTERVAL_MS);
            else
                updateActionState(current);
        }
    };

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogGstLiveOutputBinding.inflate(getLayoutInflater());
        sizeToScreen();
        setupActions();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        // 与容器日志弹窗一致：点空白不关闭，避免误触丢掉正在滚动的现场
        if (dialog != null)
            dialog.setCanceledOnTouchOutside(false);
        if (dialog != null && dialog.getWindow() != null && targetWidthPx > 0)
            dialog.getWindow().setLayout(targetWidthPx,
                    WindowManager.LayoutParams.WRAP_CONTENT);
        applyLogAreaColors();

        GstSelfTestSession current = session;
        if (current == null) {
            updateStatus(null);
            updateActionState(null);
            return;
        }
        renderedCount = -1;
        handler.post(refresh);
    }

    @Override
    public void onStop() {
        handler.removeCallbacks(refresh);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        binding = null;
        super.onDestroy();
    }

    private void setupActions() {
        binding.textPause.setOnClickListener(v -> togglePause());
        binding.textStop.setOnClickListener(v -> {
            GstSelfTestSession current = session;
            if (current != null)
                current.stop();
        });
        binding.textCopy.setOnClickListener(v -> {
            GstSelfTestSession current = session;
            if (current == null)
                return;
            TextUtils.copyTextToClipboard(requireContext().getApplicationContext(),
                    current.logPath());
            UiUtils.showShortToast(requireContext(), R.string.gst_live_log_copied);
        });
        binding.textCancel.setOnClickListener(v -> {
            // 关窗口不等于停解码：进程继续跑、日志继续写，所以明确说一声，
            // 免得用户以为已经结束（菜单里再点一次自检就能切回这个窗口）
            GstSelfTestSession current = session;
            if (current != null && current.state() == GstSelfTestSession.State.RUNNING)
                UiUtils.showShortToast(requireContext(), R.string.gst_live_dismiss_running);
            dismiss();
        });
    }

    private void togglePause() {
        paused = !paused;
        if (binding == null)
            return;
        binding.textPause.setText(paused ? R.string.resume : R.string.pause);
        if (!paused) {
            // 恢复时立刻补上暂停期间累积的输出，并跟到最新
            GstSelfTestSession current = session;
            if (current != null) {
                renderedCount = current.lineCount();
                renderTail(current.tail());
                scrollToBottom();
            }
        }
    }

    /**
     * 把界面预览换成给定的行集合。
     */
    private void renderTail(@NonNull List<String> lines) {
        if (binding == null)
            return;
        // 先判断是否在底部：setText 之后内容高度就变了，再判断会失真
        boolean follow = isNearBottom();
        StringBuilder builder = new StringBuilder(lines.size() * 48);
        for (String line : lines)
            builder.append(line).append('\n');
        binding.textLog.setText(builder);
        if (follow)
            scrollToBottom();
    }

    /**
     * 状态行：运行状态 + 行数 + 完整日志的去向 + 写盘侧的异常，
     * 末尾固定附一句结论适用范围（自检只覆盖解码）。
     */
    private void updateStatus(@Nullable GstSelfTestSession current) {
        if (binding == null)
            return;
        if (current == null) {
            binding.textStatus.setText(R.string.gst_live_no_session);
            return;
        }

        StringBuilder status = new StringBuilder(statusHeadline(current));
        if (current.isLogOpenFailed()) {
            status.append('\n').append(getString(R.string.gst_self_test_log_failed));
        } else {
            status.append('\n').append(getString(R.string.gst_self_test_log_hint,
                    current.logPath()));
            if (current.logBytes() > 0) {
                status.append('\n').append(getString(R.string.gst_self_test_log_size,
                        formatSize(current.logBytes())));
            }
        }
        if (current.isLogCapped()) {
            status.append('\n').append(getString(R.string.gst_self_test_log_capped,
                    current.maxLogMb()));
        }
        long dropped = current.droppedLines();
        if (dropped > 0) {
            status.append('\n').append(getString(R.string.gst_self_test_log_dropped, dropped));
        }
        // 紧跟在日志路径后面：日志会被拿走传阅，结论的适用范围必须跟它待在一起，
        // 否则「自检通过」很容易被当成「容器里播得动」。
        status.append('\n').append(getString(R.string.gst_self_test_perf_note_short));
        binding.textStatus.setText(status);
    }

    @NonNull
    private String statusHeadline(@NonNull GstSelfTestSession current) {
        if (!current.isStarted()) {
            String reason = current.failureMessage();
            return getString(R.string.gst_self_test_status_failed,
                    reason == null ? "" : reason);
        }
        long lines = current.lineCount();
        if (current.state() == GstSelfTestSession.State.RUNNING) {
            return getString(R.string.gst_self_test_status_running, lines,
                    current.tailCapacity());
        }
        if (current.isTimedOut()) {
            return getString(R.string.gst_self_test_status_timeout,
                    GstCommands.TIMEOUT_SELF_TEST_MS / 1000, lines);
        }
        if (current.isStopped())
            return getString(R.string.gst_self_test_status_stopped, lines);
        return getString(R.string.gst_self_test_status_finished, current.exitCode(), lines);
    }

    /**
     * 结束后「暂停」和「停止」都没有意义了，置灰以免误点。
     */
    private void updateActionState(@Nullable GstSelfTestSession current) {
        if (binding == null)
            return;
        boolean running = current != null
                && current.state() == GstSelfTestSession.State.RUNNING;
        setActionEnabled(binding.textPause, running);
        setActionEnabled(binding.textStop, running);
    }

    private static void setActionEnabled(@NonNull View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.4f);
    }

    private boolean isNearBottom() {
        if (binding == null)
            return true;
        View content = binding.scrollLog.getChildAt(0);
        if (content == null)
            return true;
        int threshold = Math.round(FOLLOW_THRESHOLD_DP
                * getResources().getDisplayMetrics().density);
        int range = content.getHeight() + binding.scrollLog.getPaddingTop()
                + binding.scrollLog.getPaddingBottom() - binding.scrollLog.getHeight();
        return range - binding.scrollLog.getScrollY() <= threshold;
    }

    private void scrollToBottom() {
        if (binding == null)
            return;
        binding.scrollLog.post(() -> {
            if (binding == null)
                return;
            View content = binding.scrollLog.getChildAt(0);
            if (content == null)
                return;
            int range = Math.max(0, content.getHeight() + binding.scrollLog.getPaddingTop()
                    + binding.scrollLog.getPaddingBottom() - binding.scrollLog.getHeight());
            binding.scrollLog.scrollTo(0, range);
        });
    }

    /**
     * 弹窗尺寸一次算好：日志区用固定像素高度（内容再长也不改变弹窗大小），
     * 根布局显式给宽度，底部按钮的排布才正常。
     */
    private void sizeToScreen() {
        float density = getResources().getDisplayMetrics().density;
        int widthDp = Math.round(getResources().getDisplayMetrics().widthPixels / density);
        int heightDp = Math.round(getResources().getDisplayMetrics().heightPixels / density);

        int scrollDp = Math.max(MIN_SCROLL_DP,
                Math.min(MAX_SCROLL_DP, heightDp - CHROME_DP));
        ViewGroup.LayoutParams scrollParams = binding.scrollLog.getLayoutParams();
        scrollParams.height = Math.round(scrollDp * density);
        binding.scrollLog.setLayoutParams(scrollParams);

        targetWidthPx = Math.round(Math.min(MAX_DIALOG_DP, widthDp - 16) * density);
        // ViewBinding 的根视图此时还没挂载，getLayoutParams() 为 null，必须新建
        binding.getRoot().setLayoutParams(new LinearLayout.LayoutParams(targetWidthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * 日志区按当前明暗模式给一组中性配色，保证等宽文字在任何主题下都清晰。
     */
    private void applyLogAreaColors() {
        if (binding == null)
            return;
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        binding.scrollLog.setBackgroundColor(dark ? 0xFF242424 : 0xFFE9E9E9);
        binding.textLog.setTextColor(dark ? 0xFFD6D6D6 : 0xFF1F1F1F);
    }

    @NonNull
    private String formatSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
