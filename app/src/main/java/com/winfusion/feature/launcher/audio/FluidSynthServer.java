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
 * 都是把 rootfs 里的 bionic 二进制当普通进程拉起），音频输出用 OpenSLES（SLES）后端；
 * 不再在应用进程里加载 libfluidsynth。
 * <p>
 * rootfs 里的 libfluidsynth.so（2.6.1）只编进了 {@code opensles} 与 {@code file} 两个音频驱动，
 * 且没有任何 MIDI 输入驱动（ALSA/OSS/WinMM 等全部没编进来），所以进程带 {@code -n} 启动，
 * MIDI 事件由 fluidsynth 自己的 shell（stdin）接收，见 {@link #sendCommand(String)}。
 * </p>
 */
public final class FluidSynthServer {

    private static final String TAG = "FluidSynthServer";
    private static final AtomicReference<ShellExecutor> RUNNING = new AtomicReference<>();

    /** 合成器最近输出的行数上限。 */
    private static final int RECENT_OUTPUT_LIMIT = 300;

    /**
     * 合成器最近的 stdout + stderr（有上限的环形缓冲）。
     * <p>
     * 调试页（{@code MidiTestActivity}）靠它判断合成器到底说了什么：音频驱动没建起来、
     * SoundFont 加载失败这类问题只会出现在这里，logcat 没开着就等于看不见。
     * 写入来自 {@link ShellExecutor} 的读取线程，读取来自界面线程，因此用缓冲自身当锁。
     * </p>
     */
    private static final ArrayDeque<String> RECENT_OUTPUT = new ArrayDeque<>();

    /** 最近一次启动用的命令行，供调试页展示；未启动过为 null。 */
    private static final AtomicReference<String> LAST_COMMAND = new AtomicReference<>();

    /**
     * 音频驱动名。
     * <p>
     * rootfs 的 fluidsynth 是 bionic 构建，只编进了 {@code opensles}（OpenSLES / SLES）
     * 与 {@code file} 两个音频驱动，ALSA 与 PulseAudio 都没有编进来，
     * 因此这里只能是 opensles。
     * </p>
     */
    private static final String AUDIO_DRIVER = "opensles";
    /** fluidsynth 的默认主增益（synth.gain = 0.2）。 */
    private static final double BASE_GAIN = 0.2;

    private FluidSynthServer() {
    }

    /**
     * 启动 MIDI 合成器。
     *
     * @param rootfsDir  rootfs 根目录
     * @param soundfont  音乐字体文件路径（应用数据目录内的绝对路径）
     * @param volumeGain MIDI 音量增益，取值 -50 ~ 50
     * @throws Exception 二进制缺失、SoundFont 不可读或进程启动即退出时抛出
     */
    public static void start(@NonNull Path rootfsDir, @NonNull Path soundfont,
                             int volumeGain) throws Exception {
        startWithGain(rootfsDir, soundfont, gainForVolumeGain(volumeGain));
    }

    /**
     * 把设置页的「MIDI 音量增益」百分比换算成 fluidsynth 的 {@code synth.gain}。
     * <p>
     * 这个映射现在有两个消费方：本类（rootfs 侧独立合成器，走 {@code -g} 参数）与
     * {@code AudioConfigure}（容器里 Wine 本体的内置合成器，走 {@code WINE_MIDI_GAIN} 环境变量）。
     * 放在这里是为了让两边永远是同一条曲线 —— 否则同一个滑块在容器里和调试页里响度不一致。
     * </p>
     *
     * @param volumeGain MIDI 音量增益，取值 -50 ~ 50
     * @return 合成器增益，已夹进 fluidsynth 的合法区间
     */
    public static double gainForVolumeGain(int volumeGain) {
        return clampGain(BASE_GAIN * (1.0 + volumeGain / 100.0));
    }

    /** fluidsynth 的合法增益区间是 0 < gain < 5，越界会被它拒绝并直接退出。 */
    private static double clampGain(double synthGain) {
        return Math.max(0.001, Math.min(5.0, synthGain));
    }

    /**
     * 以指定的合成器增益启动（对应命令行的 {@code -g}）。
     * <p>
     * 与 {@link #start(Path, Path, int)} 的区别只在增益语义：这里要的是合成器增益本身
     * （fluidsynth 的 {@code synth.gain}，默认 0.2，可用 {@code gain} 命令在运行中改），
     * 而那边要的是容器设置里的「音量增益」百分比。调试页需要直接钉住一个音量值，
     * 好把「音量为 0 附近」和「合成器根本没出声」两件事分开。
     * </p>
     *
     * @param synthGain 合成器增益，夹在 0.001 ~ 5（fluidsynth 的合法区间）
     * @throws Exception 二进制缺失、SoundFont 不可读或进程启动即退出时抛出
     */
    public static void startWithGain(@NonNull Path rootfsDir, @NonNull Path soundfont,
                                     double synthGain) throws Exception {
        stop();
        // 上一轮的输出（很可能是失败的现场）不留给这一轮；stop() 之后清，顺序不能反
        clearRecentOutput();

        Path binary = rootfsDir.resolve("usr/bin/fluidsynth");
        if (!Files.isRegularFile(binary))
            throw new IOException("FluidSynth binary is not found: " + binary);
        if (!Files.isReadable(soundfont))
            throw new IOException("MIDI SoundFont is not readable: " + soundfont);

        Path libDir = rootfsDir.resolve("usr/lib");
        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Path homeDir = rootfsDir.resolve("home/tux");
        Files.createDirectories(tmpDir);

        // fluidsynth 的合法增益区间是 0 < gain < 5，越界会被它拒绝并直接退出
        double clampedGain = clampGain(synthGain);
        String gain = String.format(Locale.ROOT, "%.3f", clampedGain);

        Log.i(TAG, "FluidSynth binary: " + binary);
        Log.i(TAG, "FluidSynth SoundFont: " + soundfont);
        Log.i(TAG, "FluidSynth audio driver: " + AUDIO_DRIVER
                + ", MIDI input: shell (stdin), gain: " + gain);

        // 记下实际命令行并作为输出面板的第一行：调试页看到的就是「到底拿什么参数起的」
        LAST_COMMAND.set(binary + " -a " + AUDIO_DRIVER + " -n -g " + gain + " " + soundfont);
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
                // 这版 fluidsynth 没编 pulseaudio/alsa 音频驱动，只有 opensles；
                // 这几项先留着，以后换后端（或换成走 pulse 的合成器）时不必再补
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .putEnv("XDG_RUNTIME_DIR", tmpDir.toString())
                .putEnv("LANG", "C.UTF-8")
                .putEnv("LC_ALL", "C.UTF-8")
                .setCommand(
                        binary.toString(),
                        "-a", AUDIO_DRIVER,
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
     */
    public static void stop() {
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
     * 取合成器最近的输出（stdout 与 stderr 按到达顺序合并）。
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
     * 调试页在每次启动前调用，免得上一轮（可能是失败的）输出混进这一轮。
     * {@link #stop()} 刻意不清空：进程为什么退出，答案通常就在它最后的输出里。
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
     * 记录一行合成器输出：进 logcat，也进 {@link #RECENT_OUTPUT}（超出上限时丢最早的行）。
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
