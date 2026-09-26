package com.winfusion.feature.launcher.audio;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.ShellExecutor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Starts the FluidSynth MIDI synthesizer from rootfs as a standalone process.
 * <p>
 * 合成器直接跑 rootfs 里的 {@code usr/bin/fluidsynth}（与 {@link PulseAudioServer} 一样，
 * 都是把 rootfs 里的 bionic 二进制当普通进程拉起），音频输出用哪个驱动由调用方选
 * （{@link AudioDriver}：OpenSLES 直出，或走 PulseAudio 守护进程）；不再在应用进程里加载 libfluidsynth。
 * <p>
 * rootfs 里的 libfluidsynth.so 没有任何 MIDI 输入驱动（ALSA/OSS/WinMM 等全部没编进来），
 * 所以进程带 {@code -n} 启动，MIDI 事件由 fluidsynth 自己的 shell（stdin）接收，
 * 见 {@link #sendCommand(String)}。
 * </p>
 */
public final class FluidSynthServer {

    private static final String TAG = "FluidSynthServer";
    private static final AtomicReference<ShellExecutor> RUNNING = new AtomicReference<>();

    /** 合成器最近输出的行数上限。 */
    private static final int RECENT_OUTPUT_LIMIT = 300;

    /**
     * 调试页输出面板里的最近输出（有上限的环形缓冲）。
     * <p>
     * 写进去的有两路：合成器自己的 stdout + stderr，以及它的音频后端进程
     * （走 PulseAudio 时由 {@link #appendExternalOutput(String)} 并进来）。
     * 调试页（{@code MidiTestActivity}）靠它判断「到底哪一段没起来」——
     * 音频驱动建不出来、SoundFont 加载失败、pulse 模块加载失败这类问题只会出现在这里，
     * logcat 没开着就等于看不见。
     * 写入来自 {@link ShellExecutor} 的读取线程，读取来自界面线程，因此用缓冲自身当锁。
     * </p>
     */
    private static final ArrayDeque<String> RECENT_OUTPUT = new ArrayDeque<>();

    /** 最近一次启动用的命令行，供调试页展示；未启动过为 null。 */
    private static final AtomicReference<String> LAST_COMMAND = new AtomicReference<>();

    /**
     * 当前（最近一次启动的）合成器用的音频驱动；从未启动过或已停止为 null。
     * <p>
     * 调试页据此决定停掉合成器之后要不要顺手停掉 PulseAudio 守护进程，所以放在静态字段里：
     * 页面旋转重建后仍然读得到。
     * </p>
     */
    private static final AtomicReference<AudioDriver> CURRENT_DRIVER = new AtomicReference<>();

    /**
     * fluidsynth 的音频驱动，即命令行 {@code -a} 的取值。
     * <p>
     * 设备上真正可用的值取决于 rootfs 里的 libfluidsynth.so 编进了哪些驱动
     * （构建选项见 bionic-rootfs 的 {@code projects/fluidsynth/build.sh}），
     * 可核对 {@code fluidsynth --help | grep 'Valid values'}。要的驱动没编进产物时，
     * fluidsynth 建不出音频驱动、进程会立刻退出，调试页的输出面板里能看到它报的那一行。
     * </p>
     */
    public enum AudioDriver {
        /** 直接输出到 OpenSLES / SLES，不需要额外的音频服务。 */
        OpenSLES("opensles"),
        /** 走 PulseAudio：用这个驱动时<b>必须先有守护进程在跑</b>，见 {@link PulseAudioServer}。 */
        PulseAudio("pulseaudio");

        private final String name;

        AudioDriver(@NonNull String name) {
            this.name = name;
        }

        /** 传给 {@code -a} 的驱动名。 */
        @NonNull
        public String driverName() {
            return name;
        }
    }

    /** 容器主目录（相对 rootfs），给不单独指定 HOME 的调用方兜底。 */
    private static final String CONTAINER_HOME_RELATIVE = "home/tux";

    private FluidSynthServer() {
    }

    /**
     * 启动 MIDI 合成器。
     *
     * @param rootfsDir  rootfs 根目录
     * @param soundfont  音乐字体文件路径（应用数据目录内的绝对路径）
     * @param volume     MIDI 音量百分比，取值 0 ~ 100（0 静音）
     * @throws Exception 二进制缺失、SoundFont 不可读或进程启动即退出时抛出
     */
    public static void start(@NonNull Path rootfsDir, @NonNull Path soundfont,
                             int volume) throws Exception {
        startWithGain(rootfsDir, soundfont, gainForVolumeGain(volume), AudioDriver.OpenSLES,
                rootfsDir.resolve(CONTAINER_HOME_RELATIVE));
    }

    /**
     * 把设置页的「MIDI 音量」百分比换算成 fluidsynth 的 {@code synth.gain}。
     * <p>
     * 就是百分比除以 100：100% → 1.00，跟 MIDI 测试页滑块上显示的 1.00 是同一个数、
     * 同一条曲线（那边是 {@code gainPercent / 100f}）。这样同一个数值在容器里和在测试页里
     * 响度一致 —— 之前设置页走的是另一条带偏移的曲线（基准 0.2、±50%），同一个数值两边不一样响。
     * </p>
     *
     * @param volume MIDI 音量百分比，取值 0 ~ 100（0 静音）
     * @return 合成器增益，已夹进 fluidsynth 的合法区间
     */
    public static double gainForVolumeGain(int volume) {
        return clampGain(volume / 100.0);
    }

    /** fluidsynth 的合法增益区间是 0 < gain < 5，越界会被它拒绝并直接退出。 */
    private static double clampGain(double synthGain) {
        return Math.max(0.001, Math.min(5.0, synthGain));
    }

    /**
     * 以指定的合成器增益与音频驱动启动。
     * <p>
     * 与 {@link #start(Path, Path, int)} 的区别在两点：增益语义（这里要的是合成器增益本身，
     * fluidsynth 的 {@code synth.gain}，默认 0.2，可用 {@code gain} 命令在运行中改；
     * 那边要的是容器设置里的「音量增益」百分比）、以及能选驱动与 HOME。
     * 走 {@link AudioDriver#PulseAudio} 时 HOME 必须与守护进程的 HOME 一致
     * （见 {@link PulseAudioServer}）—— libpulse 的认证 cookie 在
     * {@code $HOME/.config/pulse/cookie}，两边不一致会直接连不上。
     * </p>
     *
     * @param synthGain 合成器增益，夹在 0.001 ~ 5（fluidsynth 的合法区间）
     * @param driver    音频驱动
     * @param homeDir   合成器进程的 HOME 目录
     * @throws Exception 二进制缺失、SoundFont 不可读或进程启动即退出时抛出
     */
    public static void startWithGain(@NonNull Path rootfsDir, @NonNull Path soundfont,
                                     double synthGain, @NonNull AudioDriver driver,
                                     @NonNull Path homeDir) throws Exception {
        stop();
        // 输出缓冲刻意不在这里清：走 PulseAudio 时守护进程先起，它那几行属于这一轮的现场。
        // 清空交给调用方在整条启动序列之前做（调试页见 MidiTestActivity.startSynth）。

        Path binary = rootfsDir.resolve("usr/bin/fluidsynth");
        if (!Files.isRegularFile(binary))
            throw new IOException("FluidSynth binary is not found: " + binary);
        if (!Files.isReadable(soundfont))
            throw new IOException("MIDI SoundFont is not readable: " + soundfont);

        Path libDir = rootfsDir.resolve("usr/lib");
        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Files.createDirectories(tmpDir);
        // HOME 先建出来：走 pulse 驱动时它就是守护进程用的那个临时 home，libpulse 要在下面找 cookie
        Files.createDirectories(homeDir);

        // fluidsynth 的合法增益区间是 0 < gain < 5，越界会被它拒绝并直接退出
        double clampedGain = clampGain(synthGain);
        String gain = String.format(Locale.ROOT, "%.3f", clampedGain);

        Log.i(TAG, "FluidSynth binary: " + binary);
        Log.i(TAG, "FluidSynth SoundFont: " + soundfont);
        Log.i(TAG, "FluidSynth audio driver: " + driver.driverName()
                + ", MIDI input: shell (stdin), gain: " + gain);
        Log.i(TAG, "FluidSynth HOME: " + homeDir);

        // 记下实际命令行并作为输出面板的第一行：调试页看到的就是「到底拿什么参数起的」
        LAST_COMMAND.set(binary + " -a " + driver.driverName() + " -n -g " + gain + " " + soundfont);
        appendOutput("$ " + LAST_COMMAND.get());

        // 不能加 -i：fluidsynth 在非 -i 时会一直从 stdin 读命令（shell），
        // 只要 stdin 不关闭进程就会常驻；加了 -i 则建好音频驱动后立刻退出。
        // 这个 shell 同时是唯一的 MIDI 入口：rootfs 的 fluidsynth 没编进任何 MIDI 输入驱动，
        // 所以用 -n 明确「不创建 MIDI 驱动」，音符通过 sendCommand() 写成 shell 命令送进来。
        // 若以后 fluidsynth 编进了 MIDI 输入驱动，把 -n 换成 "-m", "<驱动名>" 即可。
        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", homeDir.toString())
                .putEnv("LD_LIBRARY_PATH", libDir.toString())
                // PULSE_RUNTIME_PATH / XDG_RUNTIME_DIR 与 PulseAudioServer 启动守护进程时一致
                // （都是 rootfs 的 usr/tmp），libpulse 据此找 default socket；
                // 只有 HOME 可能不同（在 pulse 后端下它就是那个共享临时 home，用来对 cookie）
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .putEnv("XDG_RUNTIME_DIR", tmpDir.toString())
                .putEnv("LANG", "C.UTF-8")
                .putEnv("LC_ALL", "C.UTF-8")
                .setCommand(
                        binary.toString(),
                        "-a", driver.driverName(),
                        "-n",
                        "-g", gain,
                        soundfont.toString()
                )
                .onStdOut(FluidSynthServer::appendOutput)
                .onStdErr(FluidSynthServer::appendOutput)
                .onExit(code -> {
                    appendOutput("FluidSynth exited: " + code);
                    Log.i(TAG, "FluidSynth exited: " + code);
                });

        RUNNING.set(executor);
        CURRENT_DRIVER.set(driver);
        executor.exec();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (!executor.isRunning())
                throw new Exception("FluidSynth failed to start, check logcat for details.");
            Thread.sleep(100);
        }

        Log.i(TAG, "FluidSynth started successfully.");
    }

    /**
     * 停止合成器。合成器没有守护进程概念，直接杀掉子进程即可。
     * <p>
     * 音频驱动也一并忘掉（它只用来回答「停完之后还要不要顺手停掉 PulseAudio 守护进程」）。
     * </p>
     */
    public static void stop() {
        CURRENT_DRIVER.set(null);
        ShellExecutor executor = RUNNING.getAndSet(null);
        if (executor == null)
            return;
        try {
            if (!executor.stopAndWait(true, 1, TimeUnit.SECONDS))
                Log.w(TAG, "FluidSynth did not exit within 1 second.");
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
     * 当前（最近一次启动的）合成器用的音频驱动。
     * <p>
     * 与 {@link #isRunning()} 无关地保留到 {@link #stop()} 为止：合成器可能自己先退出了
     * （驱动建不出来之类），这时仍然要知道「它当初用的是 pulse，所以那个守护进程该一起收掉」。
     * </p>
     *
     * @return 音频驱动；从未启动过、或已经停过的时候为 null
     */
    @Nullable
    public static AudioDriver getCurrentAudioDriver() {
        return CURRENT_DRIVER.get();
    }

    /**
     * 取调试页输出面板里的最近输出（按到达顺序合并）。
     *
     * @return 最多 {@value RECENT_OUTPUT_LIMIT} 行；从未启动过时为空列表
     */
    @NonNull
    public static List<String> getRecentOutput() {
        synchronized (RECENT_OUTPUT) {
            return new ArrayList<>(RECENT_OUTPUT);
        }
    }

    /**
     * 清空输出记录。
     * <p>
     * 调用方在<b>整条启动序列开始之前</b>调用，免得上一轮（可能是失败的）输出混进这一轮。
     * {@link #startWithGain(Path, Path, double, AudioDriver, Path)} 刻意不清：走 PulseAudio 时
     * 守护进程先起，它那几行属于这一轮的现场，清了就再也看不到「pulse 起没起来」。
     * {@link #stop()} 也不清：进程为什么退出，答案通常就在它最后的输出里。
     * </p>
     */
    public static void clearRecentOutput() {
        synchronized (RECENT_OUTPUT) {
            RECENT_OUTPUT.clear();
        }
    }

    /**
     * 最近一次启动用的命令行，未启动过时返回 null。
     */
    @Nullable
    public static String getLastCommandLine() {
        return LAST_COMMAND.get();
    }

    /**
     * 把另一个进程（合成器的音频后端，如 PulseAudio 守护进程）的输出也并进同一个输出面板。
     * <p>
     * 共用一条缓冲，顺序就是真实的先后顺序；来源由调用方自己在行首标出（例如 {@code "[pulse] "}）。
     * </p>
     */
    public static void appendExternalOutput(@NonNull String line) {
        appendOutput(line);
    }

    /**
     * 记录一行输出：进 logcat，也进 {@link #RECENT_OUTPUT}（超出上限时丢最早的行）。
     */
    private static void appendOutput(@NonNull String line) {
        Log.d(TAG, line);
        synchronized (RECENT_OUTPUT) {
            if (RECENT_OUTPUT.size() >= RECENT_OUTPUT_LIMIT)
                RECENT_OUTPUT.removeFirst();
            RECENT_OUTPUT.addLast(line);
        }
    }

    /**
     * 向合成器的 shell（stdin）写一行命令。
     * <p>
     * rootfs 的 fluidsynth 没有任何 MIDI 输入驱动，MIDI 事件只能通过它自己的 shell 注入，
     * 命令语法与 fluidsynth 交互式 shell 完全一致（见 {@code help} 里的 event 一类），例如：
     * </p>
     * <ul>
     *     <li>{@code noteon 0 60 100} / {@code noteoff 0 60}</li>
     *     <li>{@code cc 0 7 100}（音量）/ {@code prog 0 0}（音色）</li>
     *     <li>{@code pitch_bend 0 8192} / {@code reset}</li>
     * </ul>
     *
     * @param command 单行命令，不需要自带换行符
     * @return 写入成功返回 true；合成器未运行时返回 false
     */
    public static boolean sendCommand(@NonNull String command) {
        ShellExecutor executor = RUNNING.get();
        return executor != null && executor.writeStdin(command);
    }
}
