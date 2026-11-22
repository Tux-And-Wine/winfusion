package com.winfusion.feature.gst;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.launcher.log.WineLogFile;

import java.io.File;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一次解码自检的运行会话。
 * <p>
 * 进程由 {@link GstCommandRunner#start} 拉起，输出走两条路：
 * </p>
 * <ul>
 *   <li><b>完整日志</b>逐行写入 {@code /sdcard/Download/WinFusion/gst_debug.txt}；</li>
 *   <li><b>界面预览</b>只保留最近 {@value #MAX_UI_LINES} 行，供界面做 {@code tail} 式的
 *       局部显示——{@code GST_DEBUG=5} 以上每秒可能上万行，全量塞进 TextView 必然卡死。</li>
 * </ul>
 * <p>
 * 界面用轮询方式取态（{@link #lineCount()} 变化后重画），而不是让每行输出都往主线程投递
 * 一个任务：后者在高输出量下会瞬间把主线程消息队列堆爆，正是要避免的「卡死」。
 * </p>
 * <p>
 * 所有对外方法线程安全，可在任意线程调用。会话结束（进程退出）由内部线程标记，
 * 页面销毁时调用 {@link #close()} 结束进程并关闭日志文件。
 * </p>
 */
public final class GstSelfTestSession {

    private static final String TAG = "GstSelfTest";

    /** 界面预览保留的行数。 */
    private static final int MAX_UI_LINES = 400;

    /** 会话状态。 */
    public enum State {
        /** 进程运行中。 */
        RUNNING,
        /** 进程已退出（正常结束、超时或被停止）。 */
        FINISHED
    }

    private final Object lock = new Object();
    private final ArrayDeque<String> ring = new ArrayDeque<>();
    private final AtomicLong lineCount = new AtomicLong();

    @NonNull
    private final GstLogWriter writer;

    @NonNull
    private final String logPath;

    @Nullable
    private volatile GstCommandRunner.Handle handle;

    private volatile State state = State.RUNNING;
    private volatile boolean closed;

    private GstSelfTestSession(@NonNull GstLogWriter writer, @NonNull String logPath) {
        this.writer = writer;
        this.logPath = logPath;
    }

    /**
     * 启动一次自检。
     * <p>
     * 只做环境准备、拉起进程与起线程，不阻塞等待，可在主线程调用；
     * 打开日志文件由写线程负责（Android 10+ 需要走 MediaStore）。
     * </p>
     */
    @NonNull
    public static GstSelfTestSession start(@NonNull Context context,
                                           @NonNull GstSelfTestRequest request) {
        Context appContext = context.getApplicationContext();
        List<String> command = GstCommands.selfTest(request);
        String commandLine = GstCommandRunner.displayCommand(command);

        GstLogWriter writer = GstLogWriter.open(appContext,
                buildHeader(commandLine, request));
        GstSelfTestSession session = new GstSelfTestSession(writer, resolveLogPath());
        GstCommandRunner.Handle handle = GstCommandRunner.start(appContext,
                GstCommands.TIMEOUT_SELF_TEST_MS, command, request.environment(),
                session::onLine);
        session.attach(handle);
        return session;
    }

    /**
     * 停止进程（幂等）。结束后仍可读取已收到的输出。
     */
    public void stop() {
        GstCommandRunner.Handle running = handle;
        if (running != null)
            running.cancel();
    }

    /**
     * 结束会话：停止进程并关闭日志文件（幂等）。
     */
    public void close() {
        if (closed)
            return;
        closed = true;
        stop();
        writer.close();
    }

    /**
     * 是否已结束。
     */
    @NonNull
    public State state() {
        return state;
    }

    /**
     * 进程是否成功拉起；false 时用 {@link #failureMessage()} 看原因。
     */
    public boolean isStarted() {
        GstCommandRunner.Handle current = handle;
        return current != null && current.isStarted();
    }

    /**
     * 启动失败的原因；正常时为 null。
     */
    @Nullable
    public String failureMessage() {
        GstCommandRunner.Handle current = handle;
        return current == null ? null : current.failure();
    }

    /**
     * 是否因超时被强杀。
     */
    public boolean isTimedOut() {
        GstCommandRunner.Handle current = handle;
        return current != null && current.isTimedOut();
    }

    /**
     * 是否被 {@link #stop()} 主动停止。
     */
    public boolean isStopped() {
        GstCommandRunner.Handle current = handle;
        return current != null && current.isCancelled();
    }

    /**
     * 退出码；非正常结束时为 -1。
     */
    public int exitCode() {
        GstCommandRunner.Handle current = handle;
        return current == null ? -1 : current.exitCode();
    }

    /**
     * 已收到的输出行数（自检开始以来的总数，不限于界面保留的部分）。
     */
    public long lineCount() {
        return lineCount.get();
    }

    /**
     * 界面预览可用的最近若干行。
     */
    @NonNull
    public List<String> tail() {
        synchronized (lock) {
            return new ArrayList<>(ring);
        }
    }

    /**
     * 界面预览保留的最大行数。
     */
    public int tailCapacity() {
        return MAX_UI_LINES;
    }

    /**
     * 完整日志的路径（文件可能尚未创建或打开失败）。
     */
    @NonNull
    public String logPath() {
        return logPath;
    }

    /**
     * 日志文件是否打开失败（此时输出只留在界面里）。
     */
    public boolean isLogOpenFailed() {
        return writer.isOpenFailed();
    }

    /**
     * 已写入日志的字节数（近似值）。
     */
    public long logBytes() {
        return writer.writtenBytes();
    }

    /**
     * 因写盘跟不上而丢弃的行数。
     */
    public long droppedLines() {
        return writer.droppedLines();
    }

    /**
     * 日志是否因超过体积上限而停止写入。
     */
    public boolean isLogCapped() {
        return writer.isCapped();
    }

    /**
     * 日志文件的体积上限（MB）。
     */
    public int maxLogMb() {
        return GstLogWriter.MAX_FILE_MB;
    }

    private void attach(@NonNull GstCommandRunner.Handle running) {
        handle = running;
        Thread watcher = new Thread(() -> {
            running.awaitCompletion();
            writer.close();
            state = State.FINISHED;
        }, "gst-self-test-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    /**
     * 读取线程的回调：入队写文件 + 进界面缓冲。
     */
    private void onLine(@NonNull String line) {
        if (closed)
            return;
        lineCount.incrementAndGet();
        synchronized (lock) {
            ring.addLast(line);
            while (ring.size() > MAX_UI_LINES)
                ring.removeFirst();
        }
        writer.offer(line);
    }

    /**
     * 日志开头的说明段：命令行、自检参数、时间，以及结论的适用范围，方便日后对照。
     */
    @NonNull
    private static String buildHeader(@NonNull String commandLine,
                                      @NonNull GstSelfTestRequest request) {
        // 取值取自 request.environment()：它是进程真正收到的内容（解码器字段已合并成
        // GST_PLUGIN_FEATURE_RANK），与界面上填了两个框这件事对不上时以这里为准。
        Map<String, String> env = request.environment();

        StringBuilder builder = new StringBuilder();
        builder.append("gst-launch-1.0 decode self-test").append('\n');
        builder.append("time: ").append(new Date()).append('\n');
        builder.append("command: ").append(commandLine).append('\n');
        builder.append("video decoder: ")
                .append(request.videoDecoder().isEmpty() ? "(auto)" : request.videoDecoder())
                .append('\n');
        builder.append("audio decoder: ")
                .append(request.audioDecoder().isEmpty() ? "(auto)" : request.audioDecoder())
                .append('\n');
        appendEnv(builder, env, GstSelfTestRequest.ENV_DEBUG);
        appendEnv(builder, env, GstSelfTestRequest.ENV_FEATURE_RANK);
        builder.append("note: output below is gst-launch stdout+stderr, "
                + "kept only up to the size limit").append('\n');
        // 日志经常被单独拿走传阅，脱离界面也要能看出结论管到哪里
        builder.append("scope: this run only covers decoding with the plugins in this rootfs")
                .append('\n');
        builder.append("scope: (playbin + sync=false, nothing is presented); it does not")
                .append('\n');
        builder.append("scope: reflect playback performance under Wine, which also presents")
                .append('\n');
        builder.append("scope: the frames; measure that in a container");
        return builder.toString();
    }

    private static void appendEnv(@NonNull StringBuilder builder,
                                  @NonNull Map<String, String> env,
                                  @NonNull String name) {
        builder.append(name).append(": ")
                .append(env.getOrDefault(name, "(unset)")).append('\n');
    }

    /**
     * 日志文件的实际路径（与容器日志同目录，见 {@link WineLogFile}）。
     */
    @SuppressWarnings("deprecation")
    @NonNull
    private static String resolveLogPath() {
        File downloads;
        try {
            downloads = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to resolve the download directory.", e);
            return GstLogWriter.LOG_FILE_NAME;
        }
        return Paths.get(downloads.getAbsolutePath(), WineLogFile.DIRECTORY_NAME,
                GstLogWriter.LOG_FILE_NAME).toString();
    }
}
