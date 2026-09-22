package com.winfusion.feature.gst;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.manager.Rootfs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 执行 rootfs 内的命令。
 * <p>
 * 两种用法共用同一套进程管理：
 * </p>
 * <ul>
 *   <li>{@link #run} —— 阻塞取回全部输出，用于 gst-inspect 这类短命令；</li>
 *   <li>{@link #start} —— 立即返回 {@link Handle}，输出逐行回调给调用方，
 *       命令在后台跑、可随时 {@link Handle#cancel()}，用于 gst-launch 解码自检
 *       （播放期间就要能实时看到输出，不能等命令结束）。</li>
 * </ul>
 * <p>
 * 用 {@link ProcessBuilder} 直接拉起 bionic 二进制（与容器、wine 的启动方式一致），
 * 不走 shell，因此参数里的空格、引号都不会被二次解释。输出量有上限（gst-launch 的
 * debug 输出可能极大），达到上限后不再追加，避免把整个输出留在内存里。
 * </p>
 */
public final class GstCommandRunner {

    private static final String TAG = "GstCommand";

    /** 单次命令最多保留的输出行数（仅 {@link #run} 的内存缓冲）。 */
    private static final int MAX_LINES = 20000;

    /** 强杀后等待读取线程收尾的时间。 */
    private static final long READER_JOIN_TIMEOUT_MS = 500;

    /** 强杀后等待进程真正退出的时间。 */
    private static final long KILL_WAIT_SECONDS = 2;

    private GstCommandRunner() {
    }

    /**
     * 逐行输出回调。
     */
    public interface LineListener {

        /**
         * 收到一行输出（stdout 与 stderr 混排）。
         * <p>
         * <b>由读取线程调用</b>，实现方需自行保证线程安全，并且必须尽快返回：
         * 回调里做慢操作会让管道排空变慢，进而把被执行的命令一起拖住。
         * </p>
         *
         * @param line 一行输出（不含行尾换行符）
         */
        void onLine(@NonNull String line);
    }

    /**
     * 命令执行结果。
     *
     * @param commandLine 便于展示的完整命令行
     * @param started     进程是否成功拉起
     * @param timedOut    是否因超时被强杀
     * @param exitCode    退出码；非正常结束时为 -1
     * @param truncated   输出是否因超过上限被截断
     * @param lines       合并后的 stdout/stderr 输出
     */
    public record Result(@NonNull String commandLine, boolean started, boolean timedOut,
                         int exitCode, boolean truncated, @NonNull List<String> lines) {

        public boolean isSuccess() {
            return started && !timedOut && exitCode == 0;
        }

        @NonNull
        public String text() {
            return String.join("\n", lines);
        }
    }

    /**
     * 正在执行的命令。
     * <p>
     * {@link #cancel()} 只是强杀进程，之后 {@link #awaitCompletion()} 仍会正常返回；
     * 退出码、是否超时、是否被取消都在返回后读取。
     * </p>
     */
    public static final class Handle {

        @NonNull
        private final String commandLine;

        @Nullable
        private final Process process;

        private final boolean started;

        @Nullable
        private final String failure;

        private final CountDownLatch finished = new CountDownLatch(1);

        private volatile boolean timedOut;
        private volatile boolean cancelled;
        private volatile int exitCode = -1;

        private Handle(@NonNull String commandLine, @Nullable Process process, boolean started,
                       @Nullable String failure) {
            this.commandLine = commandLine;
            this.process = process;
            this.started = started;
            this.failure = failure;
            if (process == null)
                finished.countDown();
        }

        /**
         * 启动失败（没找到二进制、环境准备失败等）的句柄。
         */
        @NonNull
        static Handle failed(@NonNull String commandLine, @NonNull String reason) {
            return new Handle(commandLine, null, false, reason);
        }

        /**
         * 已拉起的进程：立刻开始收输出，并在后台等待结束。
         */
        @NonNull
        static Handle started(@NonNull String commandLine, @NonNull Process process, long timeoutMs,
                              @NonNull LineListener listener) {
            Handle handle = new Handle(commandLine, process, true, null);
            Thread stdOut = handle.startReader(process.getInputStream(), listener, "gst-stdout");
            Thread stdErr = handle.startReader(process.getErrorStream(), listener, "gst-stderr");
            handle.startReaper(process, timeoutMs, stdOut, stdErr);
            return handle;
        }

        /**
         * 进程是否成功拉起。
         */
        public boolean isStarted() {
            return started;
        }

        /**
         * 启动失败的原因；成功启动时为 null。
         */
        @Nullable
        public String failure() {
            return failure;
        }

        /**
         * 是否因超时被强杀。
         */
        public boolean isTimedOut() {
            return timedOut;
        }

        /**
         * 是否被 {@link #cancel()} 主动取消。
         */
        public boolean isCancelled() {
            return cancelled;
        }

        /**
         * 退出码；非正常结束时为 -1。
         */
        public int exitCode() {
            return exitCode;
        }

        @NonNull
        public String commandLine() {
            return commandLine;
        }

        /**
         * 强杀进程。幂等，可在任意线程调用。
         */
        public void cancel() {
            cancelled = true;
            Process running = process;
            if (running != null)
                running.destroyForcibly();
        }

        /**
         * 阻塞直到进程退出且输出全部读完。
         * <p>
         * 被中断时也会让出控制（中断标志已恢复），不会永久阻塞调用线程。
         * </p>
         */
        public void awaitCompletion() {
            try {
                finished.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void startReaper(@NonNull Process process, long timeoutMs,
                                 @NonNull Thread stdOut, @NonNull Thread stdErr) {
            Thread reaper = new Thread(() -> {
                boolean exited = false;
                try {
                    exited = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (!exited) {
                    timedOut = true;
                    process.destroyForcibly();
                }
                joinQuietly(stdOut);
                joinQuietly(stdErr);
                exitCode = exitCodeOf(process, exited);
                finished.countDown();
            }, "gst-reaper");
            reaper.setDaemon(true);
            reaper.start();
        }

        /**
         * 进程是否还活着由内部判断：已退出才读退出码，避免 IllegalThreadStateException。
         */
        private static int exitCodeOf(@NonNull Process process, boolean exited) {
            if (!exited) {
                // 强杀后给系统一点收尾时间，仍不退出就按 -1 处理
                try {
                    if (!process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS))
                        return -1;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
            }
            try {
                return process.exitValue();
            } catch (IllegalThreadStateException e) {
                return -1;
            }
        }

        @NonNull
        private Thread startReader(@NonNull InputStream stream, @NonNull LineListener listener,
                                   @NonNull String name) {
            Thread thread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null)
                        listener.onLine(line);
                } catch (IOException e) {
                    // 进程被强杀时管道会中断，属预期情况
                    Log.d(TAG, name + " read stopped: " + e);
                } catch (RuntimeException e) {
                    // 回调方抛异常不能让读取线程静默死掉，否则管道会一直堵着
                    Log.e(TAG, name + " listener failed.", e);
                }
            }, name);
            thread.setDaemon(true);
            thread.start();
            return thread;
        }
    }

    /**
     * 执行命令并等待结束。
     *
     * @param context   上下文（用于取 GStreamer 环境变量）
     * @param timeoutMs 超时毫秒数，超时后强杀
     * @param command   命令与参数
     */
    @NonNull
    public static Result run(@NonNull Context context, long timeoutMs,
                             @NonNull List<String> command) {
        return run(context, timeoutMs, command, Collections.emptyMap());
    }

    /**
     * 执行命令并等待结束，并追加环境变量。
     *
     * @param env 额外环境变量（如 {@code GST_DEBUG}）；空值项由调用方过滤
     */
    @NonNull
    public static Result run(@NonNull Context context, long timeoutMs,
                             @NonNull List<String> command,
                             @NonNull Map<String, String> env) {
        ArrayList<String> lines = new ArrayList<>();
        Handle handle = start(context, timeoutMs, command, env, line -> {
            synchronized (lines) {
                if (lines.size() < MAX_LINES)
                    lines.add(line);
            }
        });
        handle.awaitCompletion();

        if (!handle.isStarted()) {
            String reason = handle.failure();
            return new Result(handle.commandLine(), false, false, -1, false,
                    Collections.singletonList(reason == null ? "Failed to start." : reason));
        }
        boolean truncated;
        List<String> snapshot;
        synchronized (lines) {
            truncated = lines.size() >= MAX_LINES;
            snapshot = List.copyOf(lines);
        }
        return new Result(handle.commandLine(), true, handle.isTimedOut(), handle.exitCode(),
                truncated, snapshot);
    }

    /**
     * 拉起命令并立即返回句柄；输出通过 {@code listener} 逐行送出。
     * <p>
     * 本方法只做「准备环境 + 拉起进程 + 起读取线程」，不含阻塞等待，
     * 因此可以在主线程调用（句柄随后会由内部线程推进到结束）。
     * </p>
     *
     * @param env      追加的环境变量
     * @param listener 输出回调
     */
    @NonNull
    public static Handle start(@NonNull Context context, long timeoutMs,
                               @NonNull List<String> command,
                               @NonNull Map<String, String> env,
                               @NonNull LineListener listener) {
        String commandLine = displayCommand(command);
        if (command.isEmpty())
            return Handle.failed(commandLine, "Empty command.");

        Map<String, String> environment;
        try {
            environment = GstEnvironment.buildEnv(context, env);
        } catch (IOException e) {
            Log.e(TAG, "Failed to prepare GStreamer environment.", e);
            return Handle.failed(commandLine,
                    "Failed to prepare environment: " + e.getMessage());
        }

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().putAll(environment);
        // 工作目录固定在 rootfs 的 tmp：它是可写的，且与容器运行时用同一个位置
        Path workingDir = Rootfs.INSTANCE.getTmpDir();
        if (Files.isDirectory(workingDir))
            builder.directory(workingDir.toFile());

        Process process;
        try {
            process = builder.start();
        } catch (IOException | SecurityException e) {
            Log.e(TAG, "Failed to start command: " + commandLine, e);
            return Handle.failed(commandLine, "Failed to start: " + e);
        }
        return Handle.started(commandLine, process, timeoutMs, listener);
    }

    private static void joinQuietly(@NonNull Thread thread) {
        try {
            thread.join(READER_JOIN_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 还原成便于阅读的命令行，仅用于界面展示。
     */
    @NonNull
    public static String displayCommand(@NonNull List<String> command) {
        StringBuilder builder = new StringBuilder();
        for (String part : command) {
            if (builder.length() > 0)
                builder.append(' ');
            if (part.indexOf(' ') >= 0)
                builder.append('"').append(part).append('"');
            else
                builder.append(part);
        }
        return builder.toString();
    }
}
