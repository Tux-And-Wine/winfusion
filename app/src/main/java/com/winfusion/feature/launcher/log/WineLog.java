package com.winfusion.feature.launcher.log;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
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
 * 始终在内存中保留一份有界的最新日志，供日志弹窗实时展示；
 * 当开启"写入日志文件"时，还会通过独立的写入线程实时追加到
 * {@code /sdcard/Download/WinFusion/wine_logs.txt}，避免阻塞进程输出读取线程。
 * </p>
 */
public class WineLog {

    private static final String TAG = "WineLog";
    private static final int MAX_LINES = 5000;
    private static final int FILE_QUEUE_CAPACITY = 2048;
    private static final String SHUTDOWN_TOKEN = "\u0000WINEFUSION_LOG_SHUTDOWN";

    private final Object lock = new Object();
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final List<WineLogListener> listeners = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile BlockingQueue<String> fileQueue;
    private ExecutorService fileExecutor;
    private BufferedWriter fileWriter;

    /**
     * 写入一行日志。可从任意线程调用，内部会立即返回，文件写入不阻塞调用方。
     *
     * @param line 日志行
     */
    public void write(@NonNull String line) {
        if (closed.get())
            return;

        List<WineLogListener> snapshot;
        synchronized (lock) {
            if (closed.get())
                return;
            lines.addLast(line);
            if (lines.size() > MAX_LINES)
                lines.removeFirst();
            snapshot = new ArrayList<>(listeners);
        }

        BlockingQueue<String> queue = fileQueue;
        if (queue != null)
            enqueueFileWrite(queue, line);

        for (WineLogListener listener : snapshot)
            listener.onLogLine(line);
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
        synchronized (lock) {
            lines.clear();
            listeners.clear();
        }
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
                fileQueue = queue;
                fileWriter = writer;
                fileExecutor = Executors.newSingleThreadExecutor(newThreadFactory());
                fileExecutor.execute(() -> fileWriterLoop(queue, writer));
                Log.i(TAG, "Log file opened: " + WineLogFile.LOG_FILE_NAME);
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Failed to open log file: " + WineLogFile.LOG_FILE_NAME, e);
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

        if (queue != null)
            queue.offer(SHUTDOWN_TOKEN);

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

    private static void enqueueFileWrite(@NonNull BlockingQueue<String> queue,
                                         @NonNull String line) {
        if (!queue.offer(line)) {
            queue.poll();
            queue.offer(line);
        }
    }

    private static void fileWriterLoop(@NonNull BlockingQueue<String> queue,
                                       @NonNull BufferedWriter writer) {
        try {
            while (true) {
                String line;
                try {
                    line = queue.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (SHUTDOWN_TOKEN.equals(line))
                    break;
                try {
                    writer.write(line);
                    writer.newLine();
                    writer.flush();
                } catch (IOException e) {
                    Log.w(TAG, "Failed to write log line, skip.", e);
                }
            }
        } finally {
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
