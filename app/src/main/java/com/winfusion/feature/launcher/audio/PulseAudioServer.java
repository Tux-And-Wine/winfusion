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
import java.nio.file.Paths;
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
 *   <li>容器（{@code AudioSession}）：HOME 是容器主目录 {@code rootfs/home/tux}，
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
 * <p>
 * <b>收和起之间必须等</b>：{@code pulseaudio -k} 发完 SIGTERM 就返回，守护进程还要一段时间才真正
 * 退场（期间 pid 文件里的 pid 仍然活着）。这段窗口里把新守护进程拉起来，它会读到「守护进程已在运行」
 * 然后立刻退出——表现为随机的「Failed to start PulseAudio.」。所以 {@link #killDaemon} 会一直等到
 * pid 真的消失（{@link #KILL_WAIT_MS} 上限），{@link #start} 再兜一次重试。
 * </p>
 * <p>
 * <b>陈旧的 pid 文件必须由我们删，pulseaudio 自己修不好</b>：{@code pa_pid_file_create()}
 * （pulsecore/pid.c）只在 {@code kill(pid, 0)} 返回 {@code ESRCH}（那个 pid 已经不存在了）时才走
 * 「Stale PID file, overwriting.」这条自愈路径。可 pid 号是会被内核回收的：上一份守护进程留下的
 * pid 一旦落到了<b>别的应用</b>头上，{@code kill()} 得到的就是 {@code EPERM}（不是 ESRCH），
 * pulseaudio 于是转去读 {@code /proc/<pid>/stat}，而 Android 的 /proc 挂载带 hidepid=2，别的 uid
 * 的条目在它看来就是不存在（{@code ENOENT}，日志里写作「Unknown error 2」）⇒
 * {@code proc_name_ours()} 返回 -1 ⇒ 它认定「守护进程已在运行」、{@code pa_pid_file_create()} 直接
 * 失败——<b>而且此后每一次启动都会失败</b>，因为没有任何一方会去动那个 pid 文件。
 * 所以 {@link #killDaemon} 收尾会把没人认领的 {@code usr/tmp/pid} 删掉
 * （{@link #discardStaleRuntime}）。同一目录下的 {@code native} socket 则不用管：protocol 模块在
 * 建 server 之前自己会删陈旧 socket（{@code pa_unix_socket_remove_stale()}，{@code module-protocol-stub.c}），
 * 它是会自愈的那一个。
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

    /** 守护进程的 pid 文件名，落在 {@code $PULSE_RUNTIME_PATH}（{@code usr/tmp}）下。 */
    private static final String PID_FILE_NAME = "pid";

    public static final String SINK_NAME_AAUDIO = "aaudio_output";
    public static final String SINK_NAME_SLES = "sles_output";

    /** 守护进程的进程名（{@code /proc/<pid>/comm}），与 pulseaudio 自身 proc_name_ours() 同一条判据。 */
    private static final String DAEMON_PROC_NAME = "pulseaudio";

    /**
     * {@code pulseaudio -k} 之后，等旧守护进程真正退场的最长时间。
     * <p>
     * {@code -k} 只是把 SIGTERM 发出去就返回，守护进程是<b>异步</b>收尾的（要 join 各线程、
     * 卸模块、删 socket 与 pid 文件）。不在这里等它，新守护进程就会在毫秒级之后撞上还没退场的
     * 那一份：{@code pa_pid_file_create()} 看到 pid 文件里那个进程还活着，直接
     * 「Daemon already running.」+ 退出。
     * </p>
     */
    private static final long KILL_WAIT_MS = 3000;

    /**
     * 等守护进程就绪的上限。
     * <p>
     * 成功判据是「unix socket 建出来」（见 {@code startOnce}），正常几百毫秒就返回；
     * 这个上限只在它一直没 bind 时兜底 —— 进程还活着就仍按成功处理。
     * </p>
     */
    private static final long START_VERIFY_MS = 3000;

    /**
     * 就绪判据用的 unix socket 文件名，落在 {@code $PULSE_RUNTIME_PATH}（{@code usr/tmp}）下。
     * <p>
     * 守护进程在 protocol 模块里 bind 完这个 socket 才算能接客户端，所以它出现即表示就绪。
     * </p>
     */
    private static final String NATIVE_SOCKET_NAME = "native";

    /** 等就绪时的轮询间隔：20ms 粒度足够，不会空转太多。 */
    private static final long READY_POLL_MS = 20;

    /** 启动尝试次数：第一次失败最常见的原因就是上一份守护进程还没退干净。 */
    private static final int START_ATTEMPTS = 2;

    /** 失败时带进异常消息的守护进程输出行数（这些行只打在 D 级，翻 logcat 最容易漏）。 */
    private static final int RECENT_OUTPUT_LINES = 5;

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
        // 守护进程最近几行输出：启动失败时把它们带进异常消息。它们本来也会进 logcat，但都是 D 级
        // ——"Daemon already running." 恰好就是这种最容易漏掉的行。
        List<String> recent = new ArrayList<>();
        Exception failure = null;

        for (int attempt = 1; attempt <= START_ATTEMPTS; attempt++) {
            synchronized (recent) {
                recent.clear();
            }
            try {
                startOnce(rootfsDir, backend, homeDir, onOutput, recent);
                return;
            } catch (Exception e) {
                failure = e;
                if (attempt < START_ATTEMPTS)
                    Log.w(TAG, "PulseAudio start attempt " + attempt + " of " + START_ATTEMPTS
                            + " failed, retrying.", e);
            }
        }

        throw describeFailure(failure, recent);
    }

    /**
     * 启动一次守护进程：先把旧的收干净，再 exec 新的，然后观察 {@link #START_VERIFY_MS} 毫秒。
     * <p>
     * 「观察窗口内进程还活着」是这里唯一的成功判据：pulseaudio 没有就绪通知可等，而它配置有问题、
     * 或 pid 文件里那一份还活着时都是<b>立刻退出</b>（几百毫秒内），这个窗口足够把两种情况分出来。
     * </p>
     *
     * @param recent 守护进程输出的滚动缓冲，调用方在失败时用它解释原因
     */
    private static void startOnce(@NonNull Path rootfsDir,
                                  @NonNull SettingOptions.AudioBackend backend,
                                  @Nullable Path homeDir,
                                  @Nullable Consumer<String> onOutput,
                                  @NonNull List<String> recent) throws Exception {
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

        // 输出同时进三个地方：logcat（D 级）、调用方回调、以及失败时用来解释原因的滚动缓冲
        Consumer<String> lineConsumer = line -> {
            remember(recent, line);
            logLine(onOutput, line);
        };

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
                .onStdOut(lineConsumer)
                .onStdErr(lineConsumer)
                .onExit(code -> {
                    remember(recent, "PulseAudio exited: " + code);
                    Log.i(TAG, "PulseAudio exited: " + code);
                    if (onOutput != null)
                        onOutput.accept("PulseAudio exited: " + code);
                });

        // 陈旧 socket 先删掉再拉守护进程。判据是「socket 出现」，而上一轮异常退出留下的那个
        // 会让判据一开始就成立、于是没等就绪就往下走。stop() 已经把守护进程收掉了，
        // 这个文件此刻是死的，删它不会影响任何活着的进程。
        Path nativeSocket = tmpDir.resolve(NATIVE_SOCKET_NAME);
        try {
            Files.deleteIfExists(nativeSocket);
        } catch (IOException e) {
            Log.w(TAG, "Failed to remove stale PulseAudio socket, continuing: " + nativeSocket, e);
        }

        RUNNING.set(executor);
        CURRENT_BACKEND.set(backend);
        CURRENT_HOME.set(home);
        executor.exec();

        // 就绪即返回：守护进程 bind 出 unix socket 就能接客户端了，不必死等到窗口结束。
        // 改造前这里是无条件等满 3 秒，而这段等待在 Configure 链上是串行阻塞的 ——
        // 正常启动也要白等，直接拖在启动进度条上。
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(START_VERIFY_MS);
        boolean ready = false;
        while (System.nanoTime() < deadline) {
            if (!executor.isRunning())
                throw new Exception("exited within " + START_VERIFY_MS + " ms of start.");
            if (Files.exists(nativeSocket)) {
                ready = true;
                break;
            }
            Thread.sleep(READY_POLL_MS);
        }

        if (ready) {
            Log.i(TAG, "PulseAudio started successfully.");
        } else {
            // 没等到 socket 但进程还活着：改造前这种情况也按成功处理，保持一致 ——
            // 一个还没 bind 完的守护进程不该让整个容器起不来。
            Log.w(TAG, "PulseAudio is running but " + nativeSocket + " did not appear within "
                    + START_VERIFY_MS + " ms, continuing anyway.");
        }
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
     * 往滚动缓冲里记一行守护进程的输出，只保留最后 {@link #RECENT_OUTPUT_LINES} 行。
     * <p>
     * 调用方是 ShellExecutor 的输出读取线程，所以这里必须自己同步。
     * </p>
     */
    private static void remember(@NonNull List<String> recent, @NonNull String line) {
        synchronized (recent) {
            recent.add(line);
            while (recent.size() > RECENT_OUTPUT_LINES)
                recent.remove(0);
        }
    }

    /**
     * 把「失败原因 + 守护进程最后几行输出」拼成一条能直接看懂的消息。
     * <p>
     * 这条消息会一路冒到 {@code AudioSession}（或 MIDI 测试页），最后由错误弹窗显示给用户。
     * 只写一句 "PulseAudio failed to start" 的话，用户手里就只剩「logcat 里没有 pulseaudio 的异常」
     * 这一条线索 —— 而真正的原因（{@code Daemon already running.} / 模块加载失败 / 链接器报错）
     * 恰恰是只打在 D 级的那几行。调用方会在前面加上自己的前缀（"Failed to start PulseAudio: "），
     * 所以这里不要把「启动失败」再写一遍。
     * </p>
     */
    @NonNull
    private static Exception describeFailure(@Nullable Exception cause, @NonNull List<String> recent) {
        String detail;
        synchronized (recent) {
            detail = String.join("\n", recent);
        }

        String message = cause == null || cause.getMessage() == null
                ? "the daemon produced no output."
                : cause.getMessage();
        if (!detail.isEmpty())
            message = message + "\n" + detail;
        return new Exception(message, cause);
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
     *       {@code FileAlreadyExistsException}，一路冒到 {@code AudioSession} 就把整轮容器启动打掉；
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
     * 停止 PulseAudio：先执行 {@code pulseaudio -k} 让守护进程自己退出（并等它真的退场，见
     * {@link #killDaemon}），再回收由本进程拉起的那个子进程。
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
     * 把上一份守护进程收掉，并清掉它留下的、已经没人认领的运行时残留。
     * <p>
     * 两件事缺一不可：{@code pulseaudio -k} 只让还<b>活着</b>的守护进程退出，它不管 pid 文件；
     * 而一个指向「已经被内核回收给别人」的 pid 的 pid 文件会让 pulseaudio 自己永远起不来
     * （见类注释里那段），所以收尾必须再走一遍 {@link #discardStaleRuntime}。
     * </p>
     * <p>
     * 环境要与守护进程一致，否则 {@code -k} 会一路走偏：
     * {@code PULSE_RUNTIME_PATH} 决定它去哪个目录找 pid 文件，
     * {@code PULSE_CONFIG_PATH}（或 HOME）决定它去读哪份 client.conf。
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

        Path pidFile = tmpDir.resolve(PID_FILE_NAME);

        // 「pid 文件里那个 pid 现在确实还是我们的守护进程」是动 -k 的唯一前提，两个理由：
        //   * 反过来时（文件不在、或里面那个 pid 已经不是 pulseaudio），-k 只会白跑一趟，多一条
        //     「Failed to kill daemon: Unknown error 3」的噪声——那是 ESRCH，含义正是「没有守护
        //     进程可杀」，属于上一轮已经收干净了；
        //   * 更要紧的是 **pulseaudio -k 是照着 pid 文件盲发 SIGTERM 的**（daemon/main.c 给它传的
        //     procname 是 NULL，它自己不校验里面那个 pid 是不是 pulseaudio）。pid 文件里躺着一个
        //     被回收的、属于容器里别的进程的 pid 时，盲发就会把无辜进程打死。
        int pid = readDaemonPid(pidFile);
        if (pid > 0) {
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

            // -k 只负责把 SIGTERM 发出去，它自己立刻就退出了；守护进程还在异步收尾。
            // 不等它，新守护进程几毫秒后就会撞上它，换来一个「Daemon already running.」+ 立刻退出。
            awaitDaemonExit(pid);
        } else {
            Log.i(TAG, Files.isRegularFile(pidFile)
                    ? "PID file " + pidFile + " does not name a running PulseAudio daemon, skipping kill."
                    : "No PulseAudio daemon to stop.");
        }

        // 收完再清残留：这一步才是「上一份守护进程留下的 pid 文件让后面的启动永远失败」的解药。
        discardStaleRuntime(tmpDir);
    }

    /**
     * 清掉 runtime 目录里已经没人认领的残留：{@code pid} 文件。
     * <p>
     * 判据只有一条：<b>pid 文件里写的那个进程，现在还是不是我们的守护进程</b>
     * （{@link #readDaemonPid} 会拿 {@code /proc/<pid>/comm} 认一遍）。是（多半是上面等它退场等超时了）
     * 就什么都不动 —— 这份运行时状态归它；不是就说明这份 pid 文件只是上一个进程留下的垃圾，删掉。
     * </p>
     * <p>
     * <b>为什么这个清理不能让 pulseaudio 自己做</b>：它只有在 {@code kill(pid, 0)} 返回 ESRCH 时
     * 才知道那个 pid 是陈旧的；pid 被内核回收给别的应用之后这个前提就不成立，它会一直以为
     * 「守护进程已在运行」，于是每次启动都失败。详见类注释。
     * </p>
     * <p>
     * 同目录下的 {@code native} socket <b>这里不删</b>：protocol 模块在建 server 之前自己会删陈旧
     * socket（{@code pa_unix_socket_remove_stale()}，{@code module-protocol-stub.c}），它不卡启动。
     * </p>
     */
    private static void discardStaleRuntime(@NonNull Path tmpDir) {
        Path pidFile = tmpDir.resolve(PID_FILE_NAME);
        if (readDaemonPid(pidFile) > 0) {
            Log.w(TAG, "PulseAudio daemon is still alive, leaving the runtime state alone.");
            return;
        }

        deleteIfExists(pidFile);
    }

    /**
     * 删一个残留文件；删不掉只记一条 W。
     * <p>
     * 清残留失败不该把整轮启动打掉：真起不来时守护进程会在自己的输出里说得更清楚，比在这里抛异常
     * 好定位得多（那几行会随失败消息一起出现在弹窗里）。
     * </p>
     */
    private static void deleteIfExists(@NonNull Path path) {
        try {
            if (Files.deleteIfExists(path))
                Log.i(TAG, "Removed stale " + path + ".");
        } catch (IOException e) {
            Log.w(TAG, "Failed to remove " + path + ".", e);
        }
    }

    /**
     * 从 pid 文件里读出守护进程的 pid，并确认那个 pid 现在真的是个 pulseaudio。
     * <p>
     * 它同时是「这个 runtime 目录现在到底有没有活着的守护进程」的唯一判据（{@link #killDaemon} 用它
     * 决定要不要动 {@code -k}，{@link #discardStaleRuntime} 用它决定能不能清残留）。
     * </p>
     *
     * @return 确认活着的守护进程 pid；文件不在、内容坏了、或那个 pid 已经被内核回收给了别的进程时
     *         返回 -1
     */
    private static int readDaemonPid(@NonNull Path pidFile) {
        try {
            String text = new String(Files.readAllBytes(pidFile), StandardCharsets.UTF_8).trim();
            int pid = Integer.parseInt(text.split("\\s+")[0]);
            return isDaemonAlive(pid) ? pid : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * pid 现在是不是一个活着的 pulseaudio 进程。
     * <p>
     * 判据与 pulseaudio 自己的 {@code proc_name_ours()}（pulsecore/pid.c）一致：光看
     * {@code /proc/<pid>} 在不在不够 —— pid 会被内核回收，凭空等一个陌生进程只会白等。
     * </p>
     */
    private static boolean isDaemonAlive(int pid) {
        if (pid <= 0)
            return false;
        Path proc = Paths.get("/proc", Integer.toString(pid));
        if (!Files.isDirectory(proc))
            return false;
        try {
            String comm = new String(Files.readAllBytes(proc.resolve("comm")),
                    StandardCharsets.UTF_8).trim();
            return DAEMON_PROC_NAME.equals(comm);
        } catch (IOException e) {
            // 读不到 comm（权限、或进程正好在这两句之间退出）时保守地当作它还活着。两个调用方都
            // 只吃这个方向的好处：awaitDaemonExit 最多多等 KILL_WAIT_MS，discardStaleRuntime 则
            // 宁可不删 —— 绝不会把一份还活着的守护进程的运行时状态当垃圾清掉。
            return true;
        }
    }

    /** 等守护进程真正退场，最多 {@link #KILL_WAIT_MS}；超时只记一条 W，不往上抛。 */
    private static void awaitDaemonExit(int pid) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(KILL_WAIT_MS);
        while (System.nanoTime() < deadline) {
            if (!isDaemonAlive(pid)) {
                Log.i(TAG, "Previous PulseAudio daemon " + pid + " has exited.");
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        Log.w(TAG, "PulseAudio daemon " + pid + " is still alive after "
                + KILL_WAIT_MS + " ms, starting anyway.");
    }
}
