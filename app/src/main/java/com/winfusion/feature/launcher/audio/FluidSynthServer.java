package com.winfusion.feature.launcher.audio;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shell.ShellExecutor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
        stop();

        Path binary = rootfsDir.resolve("usr/bin/fluidsynth");
        if (!Files.isRegularFile(binary))
            throw new IOException("FluidSynth binary is not found: " + binary);
        if (!Files.isReadable(soundfont))
            throw new IOException("MIDI SoundFont is not readable: " + soundfont);

        Path libDir = rootfsDir.resolve("usr/lib");
        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Path homeDir = rootfsDir.resolve("home/tux");
        Files.createDirectories(tmpDir);

        String gain = String.format(Locale.ROOT, "%.3f",
                BASE_GAIN * (1.0 + volumeGain / 100.0));

        Log.i(TAG, "FluidSynth binary: " + binary);
        Log.i(TAG, "FluidSynth SoundFont: " + soundfont);
        Log.i(TAG, "FluidSynth audio driver: " + AUDIO_DRIVER
                + ", MIDI input: shell (stdin), gain: " + gain);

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
                .onStdOut(line -> Log.d(TAG, line))
                .onStdErr(line -> Log.d(TAG, line))
                .onExit(code -> Log.i(TAG, "FluidSynth exited: " + code));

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
