package com.winfusion.core.shell;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.exception.ShellRuntimeException;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 终端执行器类，用于执行终端命令。
 */
public class ShellExecutor {

    private static final String TAG = "Shell";

    /**
     * 读取子进程输出 / 等待子进程结束所用的线程池。
     * <p>
     * <b>绝不能用 {@link CompletableFuture#runAsync(Runnable)} 的默认线程池</b>
     * （不传 Executor 时就是 {@code ForkJoinPool.commonPool()}）：那个池只有
     * {@code CPU 核数 - 1} 个线程，而且线程被 {@code BufferedReader.readLine()} 阻塞时
     * <b>不会</b>补新线程（ForkJoinPool 的补偿机制只对 {@code ManagedBlocker} 生效）。
     * </p>
     * <p>
     * 本应用同时挂着多个「一直不退」的子进程：weston、pulseaudio、fluidsynth、wine，
     * <b>每个都要占 2 个读线程 + 1 个 waitFor 线程</b>。四个就是 12 个永久阻塞的线程，
     * 远超 commonPool 的线程数，于是<b>最后提交的那个（wine）永远排不到线程</b>——
     * 现象正是「容器跑得好好的，日志里却一个字都没有」（{@code onStdOut} 回调一次都没被调用，
     * 内存缓冲与日志文件自然全空）。
     * </p>
     * <p>
     * 这里用一个自己管理的 cached pool：按需建线程、不会互相饿死，空闲线程自动回收，
     * 且都是 daemon 线程不影响进程退出。
     * </p>
     */
    private static final ExecutorService IO_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "shell-io");
        thread.setDaemon(true);
        return thread;
    });

    private final HashMap<String, String> environment = new HashMap<>();
    private final ArrayList<String> command = new ArrayList<>();
    private final Object stdInLock = new Object();
    private Path workingDir;
    private boolean mergeErrorStream;
    private boolean discardOutput;
    private volatile Process process;
    private CompletableFuture<Void> stdOutFuture;
    private CompletableFuture<Void> stdErrFuture;
    private CompletableFuture<Integer> execFuture;
    private Consumer<String> stdOutConsumer;
    private Consumer<String> stdErrConsumer;
    private Consumer<Integer> exitConsumer;

    /**
     * 设定命令。
     *
     * @param command 命令数组
     * @return 自身
     */
    @NonNull
    public ShellExecutor setCommand(@NonNull String... command) {
        this.command.clear();
        for (String c : command) {
            if (c != null && !c.isBlank())
                this.command.add(c);
        }
        return this;
    }

    /**
     * 获取命令。
     *
     * @return 命令数组
     */
    @NonNull
    public String[] getCommand() {
        return command.toArray(new String[0]);
    }

    /**
     * 添加环境变量。
     *
     * @param varName  变量名
     * @param varValue 变量值
     * @return 自身
     */
    @NonNull
    public ShellExecutor putEnv(@NonNull String varName, @NonNull String varValue) {
        environment.put(varName, varValue);
        return this;
    }

    /**
     * 添加环境变量。
     *
     * @param envMap 变量映射表
     * @return 自身
     */
    @NonNull
    public ShellExecutor putEnv(@NonNull Map<String, String> envMap) {
        environment.putAll(envMap);
        return this;
    }

    /**
     * 删除一个环境变量。
     *
     * @param envName 变量名
     * @return 自身
     */
    @NonNull
    public ShellExecutor removeEnv(@NonNull String envName) {
        environment.remove(envName);
        return this;
    }

    /**
     * 获取环境变量值。
     *
     * @param varName 变量名
     * @return 如果变量存在则返回变量值，否则返回 null
     */
    @Nullable
    public String getEnv(@NonNull String varName) {
        return environment.get(varName);
    }

    /**
     * 设置工作目录。
     *
     * @param workingDir 工作目录路径
     * @return 自身
     */
    @NonNull
    public ShellExecutor setWorkingDir(@NonNull Path workingDir) {
        this.workingDir = workingDir;
        return this;
    }

    /**
     * 获取当前工作目录。
     *
     * @return 如果已设定工作目录则返回路径，否则返回 null
     */
    @Nullable
    public Path getWorkingDir() {
        return workingDir;
    }

    /**
     * 设置标准输出回调。
     *
     * @param stdOutConsumer 标准输出回调
     * @return 自身
     */
    @NonNull
    public ShellExecutor onStdOut(@Nullable Consumer<String> stdOutConsumer) {
        this.stdOutConsumer = stdOutConsumer;
        return this;
    }

    /**
     * 设置错误输出回调。
     *
     * @param stdErrConsumer 错误输出回调
     * @return 自身
     */
    @NonNull
    public ShellExecutor onStdErr(@Nullable Consumer<String> stdErrConsumer) {
        this.stdErrConsumer = stdErrConsumer;
        return this;
    }

    /**
     * 设置返回值回调。
     *
     * @param exitConsumer 返回值回调
     * @return 自身
     */
    @NonNull
    public ShellExecutor onExit(@Nullable Consumer<Integer> exitConsumer) {
        this.exitConsumer = exitConsumer;
        return this;
    }

    /**
     * 设置是否在子进程侧把 stderr 合并进 stdout（真正的 {@code 2>&1}）。
     * <p>
     * 走的是 {@link ProcessBuilder#redirectErrorStream(boolean)}：libcore 在 fork 之后、exec
     * 之前对子进程做一次 {@code dup2}，两个 fd 指向同一个管道。所以合并后<b>先后顺序是真实的</b>，
     * 不像在应用侧把两条流都塞进同一个 consumer 那样，跨流顺序取决于两条读线程谁先抢到行。
     * </p>
     * <p>
     * 代价：合并之后 {@link #onStdErr} 注册的回调不会再被调用（stderr 已经不存在独立的流了）。
     * 调用方若还需要区分两条流，就别开这个开关。
     * </p>
     *
     * @param mergeErrorStream 是否合并 stderr 到 stdout
     * @return 自身
     */
    @NonNull
    public ShellExecutor setMergeErrorStream(boolean mergeErrorStream) {
        this.mergeErrorStream = mergeErrorStream;
        return this;
    }

    /**
     * 设置是否把子进程的输出整体丢弃。
     * <p>
     * 开启后 {@link #exec()} 会在 {@link ProcessBuilder} 层做 {@code redirectErrorStream(true)}
     * + {@code redirectOutput(/dev/null)}，等价于 shell 里的 {@code >/dev/null 2>&1}：
     * 内核直接把两个 fd 指向空设备，应用侧不再派读线程，也不再有任何字符串被创建。
     * </p>
     * <p>
     * <b>不要再自己去「不读管道」代替这个开关</b>：只把 {@code onStdOut} 设为 null 而不读流，
     * 子进程写到 64KB 管道缓冲满之后就会永久阻塞在 {@code write} 上，表现是容器卡死、
     * 连窗口都不出。要么读、要么重定向到 {@code /dev/null}，没有第三条路。
     * </p>
     * <p>
     * 开启后 {@link #onStdOut} / {@link #onStdErr} 注册的回调永远不会被调用。
     * </p>
     *
     * @param discardOutput 是否丢弃输出
     * @return 自身
     */
    @NonNull
    public ShellExecutor setDiscardOutput(boolean discardOutput) {
        this.discardOutput = discardOutput;
        return this;
    }

    /**
     * 启动执行线程。
     *
     * @return 自身
     * @throws IOException           如果遇到读写错误
     * @throws ShellRuntimeException 如果执行线程正在运行
     */
    @NonNull
    public ShellExecutor exec() throws IOException {
        if (process == null) {
            ProcessBuilder builder = newProcessBuilder();
            boolean discarded = discardOutput && redirectToDevNull(builder);
            try {
                process = builder.start();
            } catch (IOException e) {
                if (!discarded)
                    throw e;
                // /dev/null 在个别 ROM 上可能打不开。这是「关日志」这个可选开关的副作用，
                // 绝不能让它把容器启动拖垮 —— 退回普通管道，由读线程兜底。
                Log.w(TAG, "Failed to redirect output to /dev/null, fall back to pipes.", e);
                process = newProcessBuilder().start();
                discarded = false;
            }

            // 输出已经在内核层指向空设备，没有可读的内容，也就不派读线程。
            // 两条流已合并时同样没有独立的 stderr 流可读，只派 stdout 那一条。
            if (!discarded) {
                stdOutFuture = startStdOutFuture();
                if (!mergeErrorStream)
                    stdErrFuture = startStdErrFuture();
            }
            execFuture = startExecFuture();
        } else {
            throw new ShellRuntimeException("Process is already running.");
        }
        return this;
    }

    @NonNull
    private ProcessBuilder newProcessBuilder() {
        ProcessBuilder builder = new ProcessBuilder();
        builder.environment().putAll(environment);
        builder.command(command);
        builder.directory(workingDir == null ? null : workingDir.toFile());
        if (mergeErrorStream)
            builder.redirectErrorStream(true);
        return builder;
    }

    /**
     * 把 stdout 与 stderr 一并接到 {@code /dev/null}（等效 {@code >/dev/null 2>&1}）。
     * <p>
     * 先 {@code redirectErrorStream(true)} 让两个流在子进程里就合并成一个，再重定向这一次输出：
     * 只重定向 stdout 而放着 stderr 不管，那条管道照样要人读，省不下线程也省不下内存。
     * </p>
     *
     * @return 配置成功返回 true；{@code /dev/null} 不可用时返回 false，调用方按普通管道处理
     */
    private static boolean redirectToDevNull(@NonNull ProcessBuilder builder) {
        File devNull = new File("/dev/null");
        if (!devNull.exists() || !devNull.canWrite())
            return false;
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.to(devNull));
        return true;
    }

    /**
     * 子进程是否在运行。
     *
     * @return 如果执行线程正在运行则返回 true，如果未创建或者已经结束则返回 false
     */
    public boolean isRunning() {
        return process != null && process.isAlive();
    }

    /**
     * 向子进程的标准输入写入一行内容（自动补换行符）并刷新。
     * <p>
     * 用于驱动那种「从 stdin 读命令、一直挂着不退」的子进程（例如 fluidsynth 的 shell）。
     * 子进程退出后（内部 process 字段被置空）会直接返回 false，不会抛异常。
     * </p>
     *
     * @param line 要写入的一行内容，不需要自带换行符
     * @return 写入成功返回 true；子进程未运行或写入失败返回 false
     */
    public boolean writeStdin(@NonNull String line) {
        Process activeProcess = process;
        if (activeProcess == null || !activeProcess.isAlive())
            return false;
        synchronized (stdInLock) {
            try {
                OutputStream stream = activeProcess.getOutputStream();
                stream.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                stream.flush();
                return true;
            } catch (IOException e) {
                Log.d(TAG, "std_in write failed.", e);
                return false;
            }
        }
    }

    /**
     * 停止执行线程。
     *
     * @param force 是否强制停止
     */
    public void stop(boolean force) {
        Process activeProcess = process;
        if (activeProcess != null) {
            if (force)
                activeProcess.destroyForcibly();
            else
                activeProcess.destroy();
        }
    }

    public boolean stopAndWait(boolean force, long timeout, @NonNull TimeUnit unit)
            throws InterruptedException {
        Process activeProcess = process;
        if (activeProcess == null)
            return true;
        if (force)
            activeProcess.destroyForcibly();
        else
            activeProcess.destroy();
        return activeProcess.waitFor(timeout, unit);
    }

    public boolean waitFor(long timeout, @NonNull TimeUnit unit) throws InterruptedException {
        Process activeProcess = process;
        return activeProcess == null || activeProcess.waitFor(timeout, unit);
    }

    /**
     * 等待执行线程完成，并返回结果。
     *
     * @return 结果
     * @throws InterruptedException  如果遇到中断错误
     * @throws ShellRuntimeException 如果执行线程未创建
     */
    public int waitFor() throws InterruptedException {
        if (execFuture == null)
            throw new ShellRuntimeException("Process is not running.");
        return execFuture.join();
    }

    @NonNull
    private CompletableFuture<Void> startStdOutFuture() {
        return CompletableFuture.runAsync(
                () -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (stdOutConsumer != null)
                                stdOutConsumer.accept(line);
                        }
                    } catch (InterruptedIOException e) {
                        Log.d(TAG, "stdout read interrupted due to process destroy.");
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                },
                IO_EXECUTOR
        ).exceptionally(
                e -> {
                    Log.d(TAG, "std_out exception.", e);
                    return null;
                }
        );
    }

    @NonNull
    private CompletableFuture<Void> startStdErrFuture() {
        return CompletableFuture.runAsync(
                () -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (stdErrConsumer != null)
                                stdErrConsumer.accept(line);
                        }
                    } catch (InterruptedIOException e) {
                        Log.d(TAG, "stderr read interrupted due to process destroy.");
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                },
                IO_EXECUTOR
        ).exceptionally(e -> {
            Log.d(TAG, "std_err exception.", e);
            return null;
        });
    }

    @NonNull
    private CompletableFuture<Integer> startExecFuture() {
        return CompletableFuture.supplyAsync(() -> {
            int exitCode;
            try {
                exitCode = process.waitFor();
                stdOutFuture = null;
                stdErrFuture = null;
                process = null;
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return exitCode;
        }, IO_EXECUTOR).handle((i, e) -> {
            if (e != null) {
                Log.d(TAG, "exec exception.", e);
                i = 0;
            }
            if (exitConsumer != null)
                exitConsumer.accept(i);
            return i;
        });
    }
}
