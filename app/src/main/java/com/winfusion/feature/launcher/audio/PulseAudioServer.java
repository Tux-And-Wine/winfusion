package com.winfusion.feature.launcher.audio;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.feature.setting.key.SettingOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Starts PulseAudio daemon from rootfs for Wine pulse clients.
 * <p>
 * 它有两个消费方，差别只在 {@code HOME}：
 * </p>
 * <ul>
 *   <li>容器（{@code AudioConfigure}）：HOME 是容器主目录 {@code rootfs/home/tux}，
 *       客户端是 Wine 的 {@code winepulse.drv}；</li>
 *   <li>MIDI 测试页（选 PulseAudio 驱动时）：HOME 是共享临时 home（{@link com.winfusion.core.fs.ToolHome}），
 *       客户端是同一页拉起的 FluidSynth。</li>
 * </ul>
 * <p>
 * 两边都必须让守护进程与客户端带着<b>同一个 HOME</b>：libpulse 的认证 cookie 在
 * {@code $HOME/.config/pulse/cookie}，不一致会直接连不上。而运行时目录
 * （{@code PULSE_RUNTIME_PATH} / {@code PULSE_STATE_PATH} / {@code XDG_RUNTIME_DIR}）
 * 两种用法都是 rootfs 的 {@code usr/tmp}，与 {@code pulseaudio -k} 的取值保持一致。
 * </p>
 * <p>
 * <b>已知耦合</b>：正因为 runtime 目录是共用的，<b>两个消费方只能有一个的守护进程活着</b>
 * —— 谁 {@link #start} 谁就会在开头用 {@code -k} 把对方那份收掉（调试页的「测前先停容器」
 * 就是这个意思）。反过来，{@link #stop(Path)} 也会照着同一个 pid 文件动手，
 * 所以在调试页点「停止」会把<b>容器</b>的音频一起停掉。要让两边并存，得把调试页的
 * runtime 目录挪进它自己的临时 home（{@code <临时 home>/run}），与容器的 {@code usr/tmp} 分开。
 * </p>
 */
public final class PulseAudioServer {

    private static final String TAG = "PulseAudioServer";
    private static final AtomicReference<ShellExecutor> RUNNING = new AtomicReference<>();

    /**
     * 当前（最近一次启动的）守护进程挂的 sink 模块。
     * <p>
     * 与 {@link #isRunning()} 无关地保留到 {@link #stop(Path)} 为止：调试页据此回填自己的选择
     * （页面会随旋转重建，选择丢了就会显示成默认值，与守护进程实际挂的那个不一致）。
     * </p>
     */
    private static final AtomicReference<SettingOptions.AudioBackend> CURRENT_BACKEND =
            new AtomicReference<>();

    /**
     * 当前（最近一次启动的）守护进程的 HOME。
     * <p>
     * 只有 {@link #killDaemon} 用它：{@code pulseaudio -k} 是个客户端，除了按
     * {@code PULSE_RUNTIME_PATH} 找 pid 文件，还要读 client.conf，而 client.conf 的查找链是
     * {@code PULSE_CLIENTCONFIG → $PULSE_CONFIG_PATH/client.conf → $HOME/.pulse|$HOME/.config/pulse}。
     * 不给 HOME 就会退到进程环境里那个 HOME —— 它不一定是我们给守护进程用的那个。
     * </p>
     */
    private static final AtomicReference<Path> CURRENT_HOME = new AtomicReference<>();

    private static final String LINE_SLES = "load-module module-sles-sink";
    private static final String LINE_AAUDIO = "load-module module-aaudio-sink";

    /** 容器主目录（相对 rootfs）：不另外指定 HOME 的调用方（容器）用它兜底。 */
    private static final String CONTAINER_HOME_RELATIVE = "home/tux";

    public static final String SINK_NAME_AAUDIO = "aaudio_output";
    public static final String SINK_NAME_SLES = "sles_output";

    private PulseAudioServer() {
    }

    public static void start(@NonNull Path rootfsDir,
                             @NonNull SettingOptions.AudioBackend backend) throws Exception {
        start(rootfsDir, backend, null, null);
    }

    /**
     * 启动 PulseAudio 守护进程，并指定它的 HOME 与逐行输出回调。
     *
     * @param rootfsDir rootfs 根目录
     * @param backend   sink 后端模块（aaudio / opensles）
     * @param homeDir   守护进程的 HOME；{@code null} 表示容器主目录（{@code rootfs/home/tux}）。
     *                  <b>客户端必须带着同一个 HOME</b> 启动，否则 cookie 对不上、连不上。
     * @param onOutput  每行输出的回调（在输出读取线程上调用）；{@code null} 表示只写 logcat
     */
    public static void start(@NonNull Path rootfsDir,
                             @NonNull SettingOptions.AudioBackend backend,
                             @Nullable Path homeDir,
                             @Nullable Consumer<String> onOutput) throws Exception {
        stop(rootfsDir);

        Path pulseaudioBin = rootfsDir.resolve("usr/bin/pulseaudio");
        if (!Files.isRegularFile(pulseaudioBin))
            throw new IOException("PulseAudio binary is not found: " + pulseaudioBin);

        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Path libDir = rootfsDir.resolve("usr/lib");
        Path modulesDir = libDir.resolve("pulseaudio/modules");
        Path etcPulse = rootfsDir.resolve("usr/etc/pulse");
        Path defaultPa = etcPulse.resolve("default.pa");
        Path home = homeDir != null ? homeDir : rootfsDir.resolve(CONTAINER_HOME_RELATIVE);

        ensureDirectory(tmpDir);
        // HOME 得先存在：守护进程要在它下面建 .config/pulse 与认证 cookie
        ensureDirectory(home);

        writeSinkConfig(defaultPa, backend);

        Log.i(TAG, "PulseAudio binary: " + pulseaudioBin);
        Log.i(TAG, "PulseAudio module path: " + modulesDir);
        Log.i(TAG, "PulseAudio etc dir: " + etcPulse);
        Log.i(TAG, "PulseAudio default.pa: " + defaultPa);
        Log.i(TAG, "PulseAudio HOME: " + home);
        Log.i(TAG, "PulseAudio backend: " + backend);

        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", home.toString())
                .putEnv("LD_LIBRARY_PATH", libDir.toString())
                .putEnv("PULSE_CONFIG_PATH", etcPulse.toString())
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .putEnv("XDG_RUNTIME_DIR", tmpDir.toString())
                // pulse 在优化构建里会自己置上 LD_BIND_NOW 再 exec 自己一次（daemon/main.c:566-585），
                // 目的是把重定位在启动期一次做完、给实时线程一个确定的运行环境。我们这条路径上
                // /proc/self/exe 与编译期 PA_BINARY（client.conf 里写死的 /data/data/com.winfusion/...）
                // 对不上，它只能打一条 W（cannot self execute. Are you playing games?）然后继续。
                // 由我们直接置上同一个变量：效果一样，还少一条吓人的日志。
                .putEnv("LD_BIND_NOW", "1")
                .putEnv("LANG", "C.UTF-8")
                .putEnv("LC_ALL", "C.UTF-8")
                .setCommand(
                        pulseaudioBin.toString(),
                        "--system=false",
                        "--disable-shm=true",
                        "--fail=false",
                        "-n",
                        "-p", modulesDir.toString(),
                        "-F", defaultPa.toString(),
                        "--exit-idle-time=-1",
                        "--log-target=stderr",
                        "--log-level=info"
                )
                .onStdOut(line -> logLine(onOutput, line))
                .onStdErr(line -> logLine(onOutput, line))
                .onExit(code -> {
                    Log.i(TAG, "PulseAudio exited: " + code);
                    if (onOutput != null)
                        onOutput.accept("PulseAudio exited: " + code);
                });

        RUNNING.set(executor);
        CURRENT_BACKEND.set(backend);
        CURRENT_HOME.set(home);
        executor.exec();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (!executor.isRunning())
                throw new Exception("PulseAudio failed to start, check logcat for details.");
            Thread.sleep(100);
        }

        Log.i(TAG, "PulseAudio started successfully.");
    }

    /**
     * 记一行守护进程输出：始终进 logcat，调用方给了回调就再转发一份
     * （MIDI 测试页把它的输出并进自己的输出面板，不然「pulse 为什么没起来」只能去翻 logcat）。
     */
    private static void logLine(@Nullable Consumer<String> onOutput, @NonNull String line) {
        Log.d(TAG, line);
        if (onOutput != null)
            onOutput.accept(line);
    }

    /**
     * 尽力而为地准备一个目录：已存在就原样留着，建不出来只记一条警告，绝不往上抛。
     * <p>
     * 两处用到的地方都不能「建不出来就中止启动」：
     * </p>
     * <ul>
     *   <li>{@code usr/tmp}（运行时目录）：守护进程自己也会建它
     *       （{@code pa_get_runtime_dir()} 里的 {@code pa_make_secure_dir(..., true)}）；</li>
     *   <li>{@code home}：对容器来说是 {@code rootfs/home/tux} —— 一个指向
     *       {@code rootfs/home/containers/<容器>/home} 的<b>符号链接</b>。目标还没建出来时它是悬空的，
     *       而 {@link Files#createDirectories} 遇到「路径存在但不是目录」会抛
     *       {@code FileAlreadyExistsException}，一路冒到 {@code AudioConfigure} 就把整轮容器启动打掉；
     *       缺一个 HOME 只是守护进程写不了 cookie，它自己会报得更清楚。</li>
     * </ul>
     * <p>
     * 因此这里先看 {@code NOFOLLOW_LINKS} 的「存在」（悬空软链也算存在，直接放行），
     * 再兜住异常。
     * </p>
     */
    private static void ensureDirectory(@NonNull Path dir) {
        try {
            if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS))
                return;
            Files.createDirectories(dir);
        } catch (IOException e) {
            Log.w(TAG, "Failed to create " + dir + ", continuing anyway.", e);
        }
    }

    private static void writeSinkConfig(@NonNull Path defaultPa,
                                         @NonNull SettingOptions.AudioBackend backend) {
        try {
            List<String> lines = Files.exists(defaultPa)
                    ? new ArrayList<>(Files.readAllLines(defaultPa, StandardCharsets.UTF_8))
                    : new ArrayList<>();

            lines.removeIf(l -> {
                String t = l.trim();
                return t.equals(LINE_SLES) || t.equals("#" + LINE_SLES)
                        || t.equals(LINE_AAUDIO) || t.equals("#" + LINE_AAUDIO);
            });

            switch (backend) {
                case AAudio -> {
                    lines.add(LINE_AAUDIO);
                    lines.add("#" + LINE_SLES);
                }
                case OpenSLES -> {
                    lines.add(LINE_SLES);
                    lines.add("#" + LINE_AAUDIO);
                }
            }

            Files.write(defaultPa, lines, StandardCharsets.UTF_8);
            Log.i(TAG, "Wrote sink config to " + defaultPa);
        } catch (IOException e) {
            Log.e(TAG, "Failed to write sink config.", e);
        }
    }

    /**
     * 停止 PulseAudio：先执行 {@code pulseaudio -k} 让守护进程自己退出，再回收子进程。
     *
     * @param rootfsDir rootfs 根目录
     */
    public static void stop(@NonNull Path rootfsDir) {
        killDaemon(rootfsDir);
        CURRENT_BACKEND.set(null);
        CURRENT_HOME.set(null);
        ShellExecutor executor = RUNNING.getAndSet(null);
        if (executor == null)
            return;
        try {
            if (!executor.stopAndWait(true, 1, TimeUnit.SECONDS))
                Log.w(TAG, "PulseAudio did not exit within 1 second.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.stop(true);
        }
    }

    public static boolean isRunning() {
        ShellExecutor executor = RUNNING.get();
        return executor != null && executor.isRunning();
    }

    /**
     * 当前（最近一次启动的）守护进程挂的 sink 模块。
     *
     * @return sink 后端；从未启动过、或已经停过的时候为 null
     */
    @Nullable
    public static SettingOptions.AudioBackend getCurrentSinkBackend() {
        return CURRENT_BACKEND.get();
    }

    /**
     * 执行 {@code pulseaudio -k}，让正在运行的守护进程退出。
     * <p>
     * 环境要与守护进程一致，否则 {@code -k} 会一路走偏：
     * {@code PULSE_RUNTIME_PATH} 决定它去哪个目录找 pid 文件，
     * {@code PULSE_CONFIG_PATH}（或 HOME）决定它去读哪份 client.conf。
     * </p>
     * <p>
     * <b>它报错不等于出问题</b>：pid 文件不存在时 {@code pa_pid_file_kill()} 把 ENOENT 映射成
     * ESRCH（pulsecore/pid.c:333-347），日志里就是
     * 「Failed to kill daemon: Unknown error 3」——含义是「没有守护进程可杀」，
     * 也就是上一轮已经收干净了，属于正常情况。
     * </p>
     *
     * @param rootfsDir rootfs 根目录
     */
    private static void killDaemon(@NonNull Path rootfsDir) {
        Path pulseaudioBin = rootfsDir.resolve("usr/bin/pulseaudio");
        if (!Files.isRegularFile(pulseaudioBin))
            return;

        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Path home = CURRENT_HOME.get();
        if (home == null)
            home = rootfsDir.resolve(CONTAINER_HOME_RELATIVE);

        ShellExecutor killExecutor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", home.toString())
                .putEnv("LD_LIBRARY_PATH", rootfsDir.resolve("usr/lib").toString())
                .putEnv("PULSE_CONFIG_PATH", rootfsDir.resolve("usr/etc/pulse").toString())
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .putEnv("XDG_RUNTIME_DIR", tmpDir.toString())
                // 同上：别让 -k 自己再 exec 一次自己（那条 W 只是噪声）
                .putEnv("LD_BIND_NOW", "1")
                .setCommand(pulseaudioBin.toString(), "-k")
                .onStdOut(line -> Log.d(TAG, "kill: " + line))
                .onStdErr(line -> Log.d(TAG, "kill: " + line));
        try {
            killExecutor.exec();
            killExecutor.waitFor(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }
}
