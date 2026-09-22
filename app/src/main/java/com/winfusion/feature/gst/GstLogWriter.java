package com.winfusion.feature.gst;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.feature.launcher.log.WineLogFile;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自检日志的落盘器：把所有输出逐行写到
 * {@code /sdcard/Download/WinFusion/gst_debug.txt}（与容器日志同目录，见 {@link WineLogFile}）。
 * <p>
 * 逐行写盘放到独立线程上，调用方 {@link #offer} 立即返回、永不阻塞读取线程——
 * {@code GST_DEBUG=5} 以上输出量极大，一旦让写盘拖住管道排空，被执行命令本身也会被拖慢。
 * 三个上限共同保证「不会把 App 拖死、也不会把存储写满」：
 * </p>
 * <ul>
 *   <li>队列容量 {@value #QUEUE_CAPACITY} 行，写盘跟不上时丢弃<b>最旧</b>的行
 *       （保留最新的现场更利于定位问题），丢弃条数可查；</li>
 *   <li>文件体积上限 {@value #MAX_FILE_BYTES} 字节，达到后写一条说明即停止写入；</li>
 *   <li>空闲与批量两种时机刷缓冲，保证用户用别的工具 {@code tail} 时能看到实时内容。</li>
 * </ul>
 * <p>
 * 打开文件本身（Android 10+ 走 MediaStore）也在写线程上做，因此 {@link #open}
 * 可以在主线程安全调用。
 * </p>
 */
final class GstLogWriter {

    /** 日志文件名，落在 {@code /sdcard/Download/WinFusion/} 下。 */
    static final String LOG_FILE_NAME = "gst_debug.txt";

    private static final String TAG = "GstLogWriter";

    private static final int QUEUE_CAPACITY = 32768;
    /** 日志文件体积上限（MB）。 */
    static final int MAX_FILE_MB = 32;
    private static final long MAX_FILE_BYTES = MAX_FILE_MB * 1024L * 1024;
    private static final int FLUSH_EVERY_LINES = 100;
    private static final long FLUSH_INTERVAL_MS = 500;
    private static final long CLOSE_TIMEOUT_MS = 3000;
    private static final int CLOSE_OFFER_ATTEMPTS = 8;
    private static final String SHUTDOWN_TOKEN = "\u0000GST_LOG_SHUTDOWN";

    private final BlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread thread;
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final Object closeLock = new Object();

    private volatile boolean closed;
    private volatile boolean openFailed;
    private volatile boolean capped;

    private GstLogWriter(@NonNull Context context, @NonNull String header) {
        this.thread = new Thread(() -> run(context, header), "gst-log-writer");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /**
     * 创建落盘器并立即开始写文件（文件已存在则清空，即每次自检一份）。
     *
     * @param context 上下文（内部只取 application context）
     * @param header  写在最前面的说明行（命令行、时间、环境），可多行
     */
    @NonNull
    static GstLogWriter open(@NonNull Context context, @NonNull String header) {
        return new GstLogWriter(context.getApplicationContext(), header);
    }

    /**
     * 追加一行；队列满时丢弃最旧的一行并计数。任何线程可调用，不阻塞。
     */
    void offer(@NonNull String line) {
        if (closed)
            return;
        if (!queue.offer(line)) {
            queue.poll();
            if (!queue.offer(line))
                return;
            dropped.incrementAndGet();
        }
    }

    /**
     * 收尾：写完队列里剩下的内容后关闭文件。幂等，可在任意线程调用。
     */
    void close() {
        boolean first;
        synchronized (closeLock) {
            first = !closed;
            closed = true;
        }
        if (!first)
            return;
        // 结束标记必须排在队尾，前面已入队的行才会先落盘（关闭时丢尾巴最难查）。
        // 队列满时先挪出最旧的行给它腾位置——此时生产者已被 closed 挡住，不会再有新行进来。
        for (int attempt = 0; attempt < CLOSE_OFFER_ATTEMPTS; attempt++) {
            if (queue.offer(SHUTDOWN_TOKEN))
                break;
            queue.poll();
        }
        try {
            thread.join(CLOSE_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive())
            thread.interrupt();
    }

    /** 打开文件是否失败过。 */
    boolean isOpenFailed() {
        return openFailed;
    }

    /** 已写入的字节数（UTF-8 下的近似值）。 */
    long writtenBytes() {
        return bytes.get();
    }

    /** 因写盘跟不上而丢弃的行数。 */
    long droppedLines() {
        return dropped.get();
    }

    /** 是否因超过体积上限而停止写入。 */
    boolean isCapped() {
        return capped;
    }

    private void run(@NonNull Context context, @NonNull String header) {
        BufferedWriter writer = null;
        try {
            writer = openWriter(context);
            writeHeader(writer, header);
        } catch (IOException | RuntimeException e) {
            openFailed = true;
            Log.e(TAG, "Failed to open " + LOG_FILE_NAME + ", output stays in the UI only.", e);
        }
        try {
            drain(writer);
        } finally {
            closeQuietly(writer);
        }
    }

    @NonNull
    private static BufferedWriter openWriter(@NonNull Context context) throws IOException {
        OutputStream stream = WineLogFile.openTruncated(context, LOG_FILE_NAME);
        return new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8));
    }

    private void writeHeader(@NonNull BufferedWriter writer, @NonNull String header)
            throws IOException {
        for (String line : header.split("\n", -1)) {
            writer.write("# " + line);
            writer.newLine();
        }
        writer.flush();
    }

    /**
     * 排空队列直到收到结束标记；{@code writer} 为 null 时只排空、不写文件。
     */
    private void drain(BufferedWriter writer) {
        long lastFlush = System.currentTimeMillis();
        int pending = 0;
        while (true) {
            String line;
            try {
                line = queue.poll(FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (line == null) {
                // 空闲：把缓冲刷出去，用户此刻用 tail 就能看到最新内容
                lastFlush = flush(writer, lastFlush);
                pending = 0;
                continue;
            }
            if (SHUTDOWN_TOKEN.equals(line))
                break;
            if (writer == null || capped)
                continue;
            try {
                writer.write(line);
                writer.newLine();
                pending++;
                long total = bytes.addAndGet(line.length() + 1L);
                if (total >= MAX_FILE_BYTES) {
                    capped = true;
                    writer.write("# " + LOG_FILE_NAME + " reached the size limit, "
                            + "no further output is written.");
                    writer.newLine();
                    lastFlush = flush(writer, lastFlush);
                    pending = 0;
                } else if (pending >= FLUSH_EVERY_LINES
                        || System.currentTimeMillis() - lastFlush >= FLUSH_INTERVAL_MS) {
                    lastFlush = flush(writer, lastFlush);
                    pending = 0;
                }
            } catch (IOException e) {
                Log.w(TAG, "Failed to write a log line, skipped.", e);
            }
        }

        long lost = dropped.get();
        if (writer != null && lost > 0) {
            try {
                writer.write("# " + lost + " lines were dropped: the disk writer could not "
                        + "keep up with the producer.");
                writer.newLine();
            } catch (IOException e) {
                Log.w(TAG, "Failed to write the drop summary.", e);
            }
        }
        flush(writer, lastFlush);
    }

    private static long flush(BufferedWriter writer, long lastFlush) {
        if (writer == null)
            return lastFlush;
        try {
            writer.flush();
        } catch (IOException e) {
            Log.w(TAG, "Failed to flush the log file.", e);
        }
        return System.currentTimeMillis();
    }

    private static void closeQuietly(BufferedWriter writer) {
        if (writer == null)
            return;
        try {
            writer.close();
        } catch (IOException e) {
            Log.w(TAG, "Failed to close the log file.", e);
        }
    }
}
