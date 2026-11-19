package com.winfusion.dialog;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogLogBinding;
import com.winfusion.feature.launcher.log.LogLineAdapter;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.launcher.log.WineLogFile;
import com.winfusion.utils.DialogSizeUtils;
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
 * <p>
 * 渲染走 {@link LogLineAdapter}（RecyclerView 虚拟化）：日志行从子进程输出线程成批投递，
 * 主线程每批只做一次 {@code notifyItemRangeInserted}，布局成本只跟可见行有关。
 * 旧实现用单个 TextView 承载上千行带样式文本，每次追加都整串重排，输出高峰时主线程
 * 被渲染占满，界面卡死乃至 ANR 闪退——那是要避免的反模式。
 * </p>
 */
public class LogDialogFragment extends DialogFragment {

    private static final String TAG = "LogDialogFragment";

    private DialogLogBinding binding;
    private WineLog wineLog;
    private LogLineAdapter adapter;
    private boolean paused;
    private ExecutorService exportExecutor;

    /**
     * 待渲染的日志行。
     * <p>
     * 日志行是从子进程的输出线程（{@code shell-io}）投递进来的，主线程成批取走渲染。
     * 这个队列与 {@link #pendingLock} 一起，把"每行一次 {@code post} + 每行一次刷新"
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
                if (binding == null || adapter == null)
                    return;
                adapter.clear();
                updateEmptyHint();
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
     * 解析日志缓冲器：以宿主页面手里的当前实例为准。
     * <p>
     * 构造时拿到的引用可能已经过期：容器收尾会关掉旧实例并换一个新的
     * （{@code Launcher.clean()}），非空不代表还活着。所以每次 onStart 都向
     * 宿主重新要一次，拿到不同的实例就换绑；宿主还没有（容器未启动）时
     * 保留原值，等下次 onStart 再试。
     * </p>
     */
    private void resolveWineLog() {
        FragmentActivity activity = getActivity();
        if (!(activity instanceof WineLogProvider provider))
            return;
        WineLog current = provider.getWineLog();
        if (current == null || current == wineLog)
            return;
        if (wineLog != null)
            wineLog.removeListener(listener);
        wineLog = current;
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
        adapter = new LogLineAdapter(binding.getRoot().getContext());
        binding.listLog.setLayoutManager(new LinearLayoutManager(requireContext()));
        // 列表区域固定占满日志区，内容增减不改变它自身尺寸；逐项动画在高频插入时会堆积，关掉。
        binding.listLog.setHasFixedSize(true);
        binding.listLog.setItemAnimator(null);
        binding.listLog.setAdapter(adapter);
        setupButtons();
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
        if (dialog != null && binding != null)
            DialogSizeUtils.fitToScreen(dialog, binding.getRoot());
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
        adapter = null;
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
        }
    }

    private void renderSnapshot() {
        if (binding == null || adapter == null)
            return;
        List<String> snapshot = wineLog == null ? List.of() : wineLog.snapshot();
        adapter.replaceAll(snapshot);
        updateEmptyHint();
        scrollToBottom();
    }

    /**
     * 把这一轮攒下的日志一次性刷进列表。
     * <p>
     * 关键在"一次"：一批几十上百行只做一次 {@code notifyItemRangeInserted}、一次布局、
     * 一次滚动，而不是每行各来一遍。RecyclerView 只绑定可见行，批次再大渲染成本也恒定。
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
        if (binding == null || adapter == null || paused)
            return;
        adapter.appendBatch(batch);
        updateEmptyHint();
        scrollToBottom();
    }

    /** 列表为空时显示状态说明，避免空弹窗被当成"日志功能坏了"。 */
    private void updateEmptyHint() {
        if (binding == null || adapter == null)
            return;
        binding.textEmptyHint.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    /**
     * 跟随到最新一行。{@code scrollToPosition} 会把目标行带入视口，
     * 配合追加时的 {@code notifyItemRangeInserted} 在同一次布局里生效。
     */
    private void scrollToBottom() {
        if (binding == null || adapter == null || adapter.getItemCount() == 0)
            return;
        binding.listLog.scrollToPosition(adapter.getItemCount() - 1);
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
