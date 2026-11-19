package com.winfusion.feature.launcher.log;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 容器日志缓冲器。
 * <p>
 * 始终在内存中保留一份有界的最新日志（最近 {@value #MAX_LINES} 行），供日志弹窗实时展示；
 * 当开启"写入日志文件"时，还会通过独立的写入线程实时追加到
 * {@code /sdcard/Download/WinFusion/wine_logs.txt}，避免阻塞进程输出读取线程。
 * </p>
 * <p>
 * 两条出口的保留语义不同，诊断时不要当成同一份日志：内存与弹窗每一行都送达，
 * 但只留最近 {@value #MAX_LINES} 行；文件持续追加、不受弹窗开关影响，但输出快过
 * 存储 IO 时队列会丢最旧行，丢行以计数标记的形式写进文件（见 {@code dropMarker}）。
 * </p>
 */
public class WineLog {

    private static final String TAG = "WineLog";
    private static final int MAX_LINES = 5000;
    private static final int FILE_QUEUE_CAPACITY = 2048;
    /**
     * 累积多少行就 flush 一次。
     * <p>
     * 逐行 {@code flush()} 时，容器输出高峰（每秒几千行）会让写入线程一直堵在存储 IO 上，
     * 2048 的队列很快溢出并开始丢旧行；攒批之后 IO 次数下降两个数量级。
     * </p>
     */
    private static final int FLUSH_THRESHOLD = 128;
    /** 没有新行时最多等这么久，就把残留内容刷出去（避免最后几行迟迟不落盘）。 */
    private static final long FLUSH_INTERVAL_MS = 200;
    private static final String SHUTDOWN_TOKEN = "\u0000WINEFUSION_LOG_SHUTDOWN";
    /**
     * 每行日志前缀的时间戳格式（{@code [HH:mm:ss]}）。
     * <p>
     * {@link DateTimeFormatter} 是线程安全的，多个输出线程可以共用；
     * 这里不用 {@code SimpleDateFormat}（非线程安全，得额外拿 ThreadLocal 兜着）。
     * </p>
     */
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US);

    private final Object lock = new Object();
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final List<WineLogListener> listeners = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 文件队列的丢行计数。丢行只发生在文件这条路上：内存缓冲与监听器
     * 每一行都送达，不受影响。计数攒着，等队列腾出空位就补一条标记进
     * 文件——诊断时看到的缺口因此有解释，而不是无声消失。
     */
    private final Object fileDropLock = new Object();
    private long fileDroppedLines;
    private long fileDroppedReported;

    private volatile BlockingQueue<String> fileQueue;
    private ExecutorService fileExecutor;
    private BufferedWriter fileWriter;

    /**
     * 写入一行日志。可从任意线程调用，内部会立即返回，文件写入不阻塞调用方。
     * <p>
     * 这里统一给每行加上 {@code [HH:mm:ss]} 时间戳，之后内存快照、日志文件、
     * 导出文件都是同一份文本，不会出现"界面有时间、文件没有"的不一致。
     * </p>
     *
     * @param line 日志行
     */
    public void write(@NonNull String line) {
        if (closed.get())
            return;

        String stamped = "[" + LocalTime.now().format(TIME_FORMAT) + "] " + line;

        List<WineLogListener> snapshot;
        synchronized (lock) {
            if (closed.get())
                return;
            lines.addLast(stamped);
            if (lines.size() > MAX_LINES)
                lines.removeFirst();
            snapshot = new ArrayList<>(listeners);
        }

        BlockingQueue<String> queue = fileQueue;
        if (queue != null)
            enqueueFileWrite(queue, stamped);

        for (WineLogListener listener : snapshot)
            listener.onLogLine(stamped);
    }

    /**
     * 清空内存中的日志。
     */
    public void clear() {
        List<WineLogListener> snapshot;
        synchronized (lock) {
            lines.clear();
            snapshot = new ArrayList<>(listeners);
        }
        for (WineLogListener listener : snapshot)
            listener.onLogCleared();
    }

    /**
     * 获取当前日志的完整快照。
     *
     * @return 日志行列表
     */
    @NonNull
    public List<String> snapshot() {
        synchronized (lock) {
            return new ArrayList<>(lines);
        }
    }

    /**
     * 开启或关闭日志文件写入。
     *
     * @param context   上下文
     * @param fileWrite 是否写入文件
     */
    public void setFileWriteEnabled(@NonNull Context context, boolean fileWrite) {
        if (fileWrite)
            openFile(context);
        else
            closeFile();
    }

    /**
     * 添加日志监听器。
     *
     * @param listener 监听器
     */
    public void addListener(@NonNull WineLogListener listener) {
        synchronized (lock) {
            if (!listeners.contains(listener))
                listeners.add(listener);
        }
    }

    /**
     * 移除日志监听器。
     *
     * @param listener 监听器
     */
    public void removeListener(@NonNull WineLogListener listener) {
        synchronized (lock) {
            listeners.remove(listener);
        }
    }

    /**
     * 释放资源。清空内存日志、关闭文件写入线程与流。
     */
    public void close() {
        if (!closed.compareAndSet(false, true))
            return;
        closeFile();
        List<WineLogListener> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(listeners);
            lines.clear();
            listeners.clear();
        }
        /* 通知一声再散：绑着的弹窗据此清掉显示，诚实表达"这份日志结束了"，
         * 而不是冻在旧内容上让人以为容器还在产出。 */
        for (WineLogListener listener : snapshot)
            listener.onLogCleared();
    }

    private void openFile(@NonNull Context context) {
        if (closed.get() || fileQueue != null)
            return;
        try {
            OutputStream outputStream = WineLogFile.openTruncated(context, WineLogFile.LOG_FILE_NAME);
            final BlockingQueue<String> queue = new LinkedBlockingQueue<>(FILE_QUEUE_CAPACITY);
            final BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            synchronized (this) {
                if (closed.get()) {
                    try {
                        writer.close();
                    } catch (IOException e) {
                        Log.w(TAG, "Failed to close log writer.", e);
                    }
                    return;
                }
                synchronized (fileDropLock) {
                    fileDroppedLines = 0;
                    fileDroppedReported = 0;
                }
                fileQueue = queue;
                fileWriter = writer;
                fileExecutor = Executors.newSingleThreadExecutor(newThreadFactory());
                fileExecutor.execute(() -> fileWriterLoop(queue, writer));
                Log.i(TAG, "Log file opened: " + WineLogFile.LOG_FILE_NAME);
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Failed to open log file: " + WineLogFile.LOG_FILE_NAME, e);
            // 打开失败只在 logcat 里留痕时，用户看到的是"根本没写文件"却无从得知原因，
            // 所以同时往内存日志里补一行——日志弹窗打开就能看到这条。
            write("[winfusion] cannot write log file /sdcard/Download/"
                    + WineLogFile.DIRECTORY_NAME + "/" + WineLogFile.LOG_FILE_NAME
                    + ": " + e);
        }
    }

    private void closeFile() {
        final BlockingQueue<String> queue;
        final ExecutorService executor;
        final BufferedWriter writer;
        synchronized (this) {
            queue = fileQueue;
            executor = fileExecutor;
            writer = fileWriter;
            fileQueue = null;
            fileExecutor = null;
            fileWriter = null;
        }

        if (queue != null) {
            /* 收尾时把还没报出去的丢行计数补进文件：这是最后一班车，
             * 之后写入线程就退了，欠账再没机会落盘。 */
            synchronized (fileDropLock) {
                long unreported = fileDroppedLines - fileDroppedReported;
                if (unreported > 0 && queue.offer(dropMarker(unreported, fileDroppedLines)))
                    fileDroppedReported = fileDroppedLines;
            }
            queue.offer(SHUTDOWN_TOKEN);
        }

        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(2, TimeUnit.SECONDS))
                    executor.shutdownNow();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        }

        if (writer != null) {
            try {
                writer.close();
            } catch (IOException e) {
                Log.e(TAG, "Failed to close log file.", e);
            }
        }
    }

    private void enqueueFileWrite(@NonNull BlockingQueue<String> queue,
                                  @NonNull String line) {
        synchronized (fileDropLock) {
            if (!queue.offer(line)) {
                queue.poll();
                queue.offer(line);
                fileDroppedLines++;
            }
            /* 标记本身也走这条队列：压力大时塞不进去就算了，压力一缓解
             * 下一次写入就会把攒下的计数补进去，不会永久欠账。 */
            long unreported = fileDroppedLines - fileDroppedReported;
            if (unreported > 0 && queue.offer(dropMarker(unreported, fileDroppedLines)))
                fileDroppedReported = fileDroppedLines;
        }
    }

    @NonNull
    private static String dropMarker(long delta, long total) {
        return "[" + LocalTime.now().format(TIME_FORMAT) + "] [winfusion] log file: dropped "
                + delta + " lines since last report (" + total
                + " total), output faster than storage";
    }

    private static void fileWriterLoop(@NonNull BlockingQueue<String> queue,
                                       @NonNull BufferedWriter writer) {
        int unflushed = 0;
        try {
            while (true) {
                String line;
                try {
                    // 带超时的取：攒够一批就落盘，长时间没日志时也能把残留刷出去
                    line = queue.poll(FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (line == null) {
                    if (unflushed > 0) {
                        try {
                            writer.flush();
                        } catch (IOException e) {
                            Log.w(TAG, "Failed to flush log writer.", e);
                        }
                        unflushed = 0;
                    }
                    continue;
                }
                if (SHUTDOWN_TOKEN.equals(line))
                    break;
                try {
                    writer.write(line);
                    writer.newLine();
                    if (++unflushed >= FLUSH_THRESHOLD) {
                        writer.flush();
                        unflushed = 0;
                    }
                } catch (IOException e) {
                    Log.w(TAG, "Failed to write log line, skip.", e);
                }
            }
        } finally {
            try {
                writer.flush();
            } catch (IOException e) {
                Log.w(TAG, "Failed to flush log writer.", e);
            }
            try {
                writer.close();
            } catch (IOException e) {
                Log.e(TAG, "Failed to close log writer.", e);
            }
        }
    }

    @NonNull
    private static ThreadFactory newThreadFactory() {
        final AtomicLong id = new AtomicLong();
        return runnable -> {
            Thread thread = new Thread(runnable, "winfusion-log-" + id.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * 日志事件监听器。
     */
    public interface WineLogListener {

        /**
         * 新增一行日志。
         *
         * @param line 日志行
         */
        void onLogLine(@NonNull String line);

        /**
         * 日志被清空。
         */
        void onLogCleared();
    }
}
