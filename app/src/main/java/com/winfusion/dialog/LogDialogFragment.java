package com.winfusion.dialog;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentActivity;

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
import java.util.ArrayDeque;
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
    /** 我们自己往日志里写的行（启动 banner、写文件失败提示等）的行首标记。 */
    private static final String SELF_PREFIX = "[winfusion]";
    /** 行首时间戳 {@code [HH:mm:ss] } 的长度上限，用于快速跳过它。 */
    private static final int TIMESTAMP_MAX_LENGTH = 12;

    private DialogLogBinding binding;
    private WineLog wineLog;
    private boolean paused;
    private boolean showingHint;
    private int renderedLines;
    private ExecutorService exportExecutor;
    private int targetWidthPx;

    // 日志行按类别区分的底色（0 表示该类不上色）。
    // 只在 onCreateDialog 里读一次：这些是静态资源，逐行 getColor 会拖慢输出高峰时的渲染。
    private int colorErr;
    private int colorWarn;
    private int colorFixme;
    private int colorTrace;
    private int colorSelf;

    /**
     * 待渲染的日志行。
     * <p>
     * 日志行是从子进程的输出线程（{@code shell-io}）投递进来的，主线程成批取走渲染。
     * 这个队列与 {@link #pendingLock} 一起，把"每行一次 {@code post} + 每行一次 {@code append}"
     * 降成"每批一次"，是日志量大时不卡死的关键。
     * </p>
     */
    private final ArrayDeque<String> pendingLines = new ArrayDeque<>();
    private final Object pendingLock = new Object();
    /** 是否已有"刷新待渲染行"的任务排在主线程消息队列里（在同一时刻最多一个）。 */
    private boolean flushPosted;

    private final WineLog.WineLogListener listener = new WineLog.WineLogListener() {
        @Override
        public void onLogLine(@NonNull String line) {
            boolean postFlush;
            synchronized (pendingLock) {
                pendingLines.addLast(line);
                postFlush = !flushPosted;
                if (postFlush)
                    flushPosted = true;
            }
            // 一批里只有第一行真的投递任务，其余行等这次刷新一起渲染。
            // 逐行 post 时，容器输出高峰（WINEDEBUG 全开 / 大量 fixme）每秒能产生上万条消息，
            // 主线程光跑消息就卡死，View 更没机会完成一次布局。
            if (postFlush)
                LifecycleUi.post(LogDialogFragment.this, LogDialogFragment.this::flushPendingLines);
        }

        @Override
        public void onLogCleared() {
            synchronized (pendingLock) {
                pendingLines.clear();
                flushPosted = false;
            }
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

    /**
     * 提供当前容器的日志缓冲器。
     * <p>
     * 由承载容器的页面实现（例如 {@code WineActivity}）。弹窗不把实例在构造时定死，是因为
     * 有两条路会拿到"过期或干脆是 null"的实例：
     * <ul>
     *     <li>弹窗在容器真正启动之前就被打开——那一刻日志缓冲器还没建；</li>
     *     <li>配置变更/进程重建后系统用无参构造器把弹窗恢复出来——构造器参数已丢失。</li>
     * </ul>
     * 这两种情况下旧实现都会得到一个永远为空的弹窗，且因为
     * {@code fragmentManager.findFragmentByTag()} 会命中这个已存在的碎片而无法自愈。
     * </p>
     */
    public interface WineLogProvider {

        /**
         * 获取当前容器的日志缓冲器。
         *
         * @return 日志缓冲器；容器尚未创建时返回 null
         */
        @Nullable
        WineLog getWineLog();
    }

    /**
     * 解析日志缓冲器：构造时拿到的实例为空时，再向宿主页面要一次。
     */
    private void resolveWineLog() {
        if (wineLog != null)
            return;
        FragmentActivity activity = getActivity();
        if (activity instanceof WineLogProvider provider)
            wineLog = provider.getWineLog();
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
        loadLogColors(binding.getRoot().getContext());
        setupButtons();
        sizeToScreen();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        resolveWineLog();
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
        // 关闭期间不再积累待渲染行；重开时 renderSnapshot() 会按内存缓冲重建
        synchronized (pendingLock) {
            pendingLines.clear();
            flushPosted = false;
        }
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
        if (binding == null)
            return;
        List<String> snapshot = wineLog == null ? List.of() : wineLog.snapshot();
        if (snapshot.isEmpty()) {
            // 空弹窗最容易被当成"日志功能坏了"，这里明确写出当前是什么状态
            binding.textLog.setText(R.string.log_empty_hint);
            showingHint = true;
            renderedLines = 0;
        } else {
            // 只渲染尾部：内存缓冲有 5000 行，全塞进 TextView 会让每次布局都很贵，
            // 而用户看的是最新日志，旧行留着只会拖慢滚动。
            int from = Math.max(0, snapshot.size() - MAX_RENDERED_LINES);
            List<String> visible = snapshot.subList(from, snapshot.size());
            SpannableStringBuilder builder = new SpannableStringBuilder();
            for (String line : visible) {
                builder.append(colorizeLine(line));
                builder.append('\n');
            }
            binding.textLog.setText(builder);
            showingHint = false;
            renderedLines = visible.size();
        }
        scrollToBottom();
    }

    /**
     * 把这一轮攒下的日志一次性刷进文本框。
     * <p>
     * 关键在"一次"：一批几十上百行只做一次 {@code append}、一次布局、一次滚动，
     * 而不是每行各来一遍。
     * </p>
     */
    private void flushPendingLines() {
        List<String> batch;
        synchronized (pendingLock) {
            if (pendingLines.isEmpty()) {
                flushPosted = false;
                return;
            }
            batch = new ArrayList<>(pendingLines);
            pendingLines.clear();
            // 先解开"已投递"标记：本批渲染期间新到的行会再安排下一次刷新，
            // 于是天然形成"每个消息周期刷一批"的节流，不需要额外定时器。
            flushPosted = false;
        }
        if (binding == null || paused)
            return;
        if (showingHint) {
            // 状态说明不是日志行，第一批真日志到来时把它顶掉
            binding.textLog.setText("");
            showingHint = false;
        }
        // 一批拼成一个可带样式的段，最后只做一次 append：
        // append 的参数是 Spannable，TextView 会就地追加而不是整串重建，
        // 这是日志量大时仍然只付"增量"代价的前提。
        SpannableStringBuilder builder = new SpannableStringBuilder();
        for (String line : batch) {
            builder.append(colorizeLine(line));
            builder.append('\n');
        }
        binding.textLog.append(builder);
        renderedLines += batch.size();
        if (renderedLines > MAX_RENDERED_LINES)
            trimRenderedLines();
        scrollToBottom();
    }

    /**
     * 把文本框裁剪到最多 {@link #MAX_RENDERED_LINES} 行（丢头保尾）。
     * <p>
     * 旧实现在行数超限时调 {@code renderSnapshot()} 全量重建，而它会把自己的
     * {@code renderedLines} 设成快照总数（内存缓冲最多 5000 行）——于是缓冲一满就恒
     * ≥ 上限，<b>之后每来一行都触发一次全量重建</b>（复制 5000 行数组 + 拼接字符串 +
     * {@code setText} + 重新布局），输出高峰时直接卡死甚至 OOM。
     * 这里改成只做一次"丢头保尾"的裁剪，并且裁到上限的一半，让下次裁剪隔得更久。
     * </p>
     */
    private void trimRenderedLines() {
        final int keep = MAX_RENDERED_LINES / 2;
        CharSequence text = binding.textLog.getText();
        int index = text.length();
        int count = 0;
        while (index > 0 && count <= keep) {
            index--;
            if (text.charAt(index) == '\n')
                count++;
        }
        if (index <= 0)
            return;
        binding.textLog.setText(text.subSequence(index + 1, text.length()));
        renderedLines = Math.max(0, count - 1);
    }

    /**
     * 读取日志行高亮用的底色。只读一次。
     */
    private void loadLogColors(@NonNull Context context) {
        colorErr = ContextCompat.getColor(context, R.color.log_line_err);
        colorWarn = ContextCompat.getColor(context, R.color.log_line_warn);
        colorFixme = ContextCompat.getColor(context, R.color.log_line_fixme);
        colorTrace = ContextCompat.getColor(context, R.color.log_line_trace);
        colorSelf = ContextCompat.getColor(context, R.color.log_line_self);
    }

    /**
     * 按类别给一行日志加文字背景色，便于在大量输出里一眼分辨。
     * <p>
     * 时间戳与正文一起上色，整行形成一个色块；没有归类的行原样返回，
     * 连一个样式对象都不产生。判定只做前缀比较，是 O(1)，不引入正则。
     * </p>
     *
     * @param line 已带时间戳的日志行
     * @return 可直接渲染的文本
     */
    @NonNull
    private CharSequence colorizeLine(@NonNull String line) {
        int background = backgroundColorOf(line);
        if (background == 0)
            return line;
        SpannableString spannable = new SpannableString(line);
        spannable.setSpan(new BackgroundColorSpan(background), 0, line.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return spannable;
    }

    /**
     * 取一行日志对应的底色；不属于任何已知类别时返回 0。
     */
    private int backgroundColorOf(@NonNull String line) {
        int from = channelStart(line);
        if (line.startsWith("err:", from))
            return colorErr;
        if (line.startsWith("warn:", from))
            return colorWarn;
        if (line.startsWith("fixme:", from))
            return colorFixme;
        if (line.startsWith("trace:", from))
            return colorTrace;
        if (line.startsWith(SELF_PREFIX, from))
            return colorSelf;
        return 0;
    }

    /**
     * 找到日志正文的起点，也就是跳过行首的时间戳与 Wine 的线程号。
     * <p>
     * 打开 WINEDEBUG 后 Wine 的行首形如 {@code 0024:fixme:...}（4 位十六进制线程号），
     * 也有直接 {@code fixme:...} 的形式，两种都要能跳过。
     * </p>
     */
    private static int channelStart(@NonNull String line) {
        int from = 0;
        if (line.startsWith("[")) {
            int close = line.indexOf("] ", 1);
            if (close > 0 && close <= TIMESTAMP_MAX_LENGTH)
                from = close + 2;
        }
        if (from + 5 <= line.length() && line.charAt(from + 4) == ':'
                && isHexThreadId(line, from))
            from += 5;
        return from;
    }

    private static boolean isHexThreadId(@NonNull String line, int from) {
        for (int i = 0; i < 4; i++) {
            char c = line.charAt(from + i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex)
                return false;
        }
        return true;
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
        if (wineLog == null) {
            // 静默返回会让"导出"看起来是个坏按钮：这时连日志缓冲器都还没有（容器未启动）
            Toast.makeText(requireContext().getApplicationContext(),
                    R.string.log_export_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        // 只持有 application context 写文件，避免导出线程拖住 Activity
        Context appContext = requireContext().getApplicationContext();
        List<String> snapshot = new ArrayList<>(wineLog.snapshot());
        if (exportExecutor == null)
            exportExecutor = Executors.newSingleThreadExecutor(newThreadFactory());
        exportExecutor.execute(() -> {
            boolean success = writeExportFile(appContext, snapshot);
            LifecycleUi.post(LogDialogFragment.this, () -> {
                /* 回调回来时对话框可能已经关掉（容器退出、用户返回），fragment 处于
                 * detached 状态，这时 requireContext() 会抛 IllegalStateException，
                 * 直接把整个 App 打崩。所以只用前面取好的 application context。 */
                Context context = getContext();
                if (context == null)
                    return;
                Toast.makeText(context.getApplicationContext(),
                        success ? R.string.log_exported : R.string.log_export_failed,
                        Toast.LENGTH_SHORT).show();
            });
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
