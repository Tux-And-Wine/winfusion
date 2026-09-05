package com.winfusion.feature.launcher.audio;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.feature.setting.key.SettingOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Starts PulseAudio daemon from rootfs for Wine pulse clients.
 */
public final class PulseAudioServer {

    private static final String TAG = "PulseAudioServer";
    private static final AtomicReference<ShellExecutor> RUNNING = new AtomicReference<>();

    private static final String LINE_SLES = "load-module module-sles-sink";
    private static final String LINE_AAUDIO = "load-module module-aaudio-sink";

    public static final String SINK_NAME_AAUDIO = "aaudio_output";
    public static final String SINK_NAME_SLES = "sles_output";

    private PulseAudioServer() {
    }

    public static void start(@NonNull Path rootfsDir,
                             @NonNull SettingOptions.AudioBackend backend) throws Exception {
        stop();

        Path pulseaudioBin = rootfsDir.resolve("usr/bin/pulseaudio");
        if (!Files.isRegularFile(pulseaudioBin))
            throw new IOException("PulseAudio binary is not found: " + pulseaudioBin);

        Path tmpDir = rootfsDir.resolve("usr/tmp");
        Path libDir = rootfsDir.resolve("usr/lib");
        Path modulesDir = libDir.resolve("pulseaudio/modules");
        Path etcPulse = rootfsDir.resolve("usr/etc/pulse");
        Path defaultPa = etcPulse.resolve("default.pa");

        Files.createDirectories(tmpDir);

        ShellExecutor killExecutor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .setCommand(pulseaudioBin.toString(), "-k")
                .onStdOut(line -> Log.d(TAG, "kill: " + line))
                .onStdErr(line -> Log.d(TAG, "kill: " + line));
        try {
            killExecutor.exec();
            killExecutor.waitFor(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }

        writeSinkConfig(defaultPa, backend);

        Log.i(TAG, "PulseAudio binary: " + pulseaudioBin);
        Log.i(TAG, "PulseAudio module path: " + modulesDir);
        Log.i(TAG, "PulseAudio etc dir: " + etcPulse);
        Log.i(TAG, "PulseAudio default.pa: " + defaultPa);
        Log.i(TAG, "PulseAudio backend: " + backend);

        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", rootfsDir.resolve("home/tux").toString())
                .putEnv("LD_LIBRARY_PATH", libDir.toString())
                .putEnv("PULSE_CONFIG_PATH", etcPulse.toString())
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .putEnv("XDG_RUNTIME_DIR", tmpDir.toString())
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
                .onStdOut(line -> Log.d(TAG, line))
                .onStdErr(line -> Log.d(TAG, line))
                .onExit(code -> Log.i(TAG, "PulseAudio exited: " + code));

        RUNNING.set(executor);
        executor.exec();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (!executor.isRunning())
                throw new Exception("PulseAudio failed to start, check logcat for details.");
            Thread.sleep(100);
        }

        Log.i(TAG, "PulseAudio started successfully.");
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

    public static void stop() {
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
}
