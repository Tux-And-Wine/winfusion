package com.winfusion.core.shell;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.exception.ShellRuntimeException;

import java.io.BufferedReader;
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
     * 启动执行线程。
     *
     * @return 自身
     * @throws IOException           如果遇到读写错误
     * @throws ShellRuntimeException 如果执行线程正在运行
     */
    @NonNull
    public ShellExecutor exec() throws IOException {
        if (process == null) {
            ProcessBuilder builder = new ProcessBuilder();
            builder.environment().putAll(environment);
            builder.command(command);
            builder.directory(workingDir == null ? null : workingDir.toFile());
            process = builder.start();

            stdOutFuture = startStdOutFuture();
            stdErrFuture = startStdErrFuture();
            execFuture = startExecFuture();
        } else {
            throw new ShellRuntimeException("Process is already running.");
        }
        return this;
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
