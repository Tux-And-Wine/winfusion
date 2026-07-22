package com.winfusion.feature.launcher.audio;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Starts a PulseAudio daemon with AAudio sink for Wine pulse clients.
 */
public final class PulseAudioServer {

    private static final String TAG = "PulseAudioServer";
    private static final String ASSET_MODULES = "builtin/pulseaudio.tzst";
    private static final String BINARY_NAME = "libpulseaudio.so";
    private static final String SOCKET_RELATIVE = "tmp/.sound/PS0";
    private static final AtomicReference<ShellExecutor> RUNNING = new AtomicReference<>();

    private PulseAudioServer() {
    }

    @NonNull
    public static Path socketPath(@NonNull Path filesDir) {
        return filesDir.resolve(SOCKET_RELATIVE);
    }

    public static void start(@NonNull Context context, @NonNull Path filesDir,
                             @Nullable CompressCallback progressCallback)
            throws IOException, InterruptedException {
        stop();

        Path workDir = filesDir.resolve("pulseaudio");
        Path modulesDir = workDir.resolve("modules/arm64");
        Path configFile = workDir.resolve("default.pa");
        Path socket = socketPath(filesDir);
        Path socketDir = socket.getParent();
        String nativeLibraryDir = context.getApplicationInfo().nativeLibraryDir;
        Path binary = Paths.get(nativeLibraryDir, BINARY_NAME);

        if (!Files.isRegularFile(binary))
            throw new IOException("PulseAudio binary is missing: " + binary);

        Files.createDirectories(workDir);
        Files.createDirectories(socketDir);
        Files.deleteIfExists(socket);
        FileUtils.chmod(workDir, 0771);
        FileUtils.chmod(socketDir, 0771);

        installModules(context, workDir, progressCallback);
        if (!Files.isRegularFile(modulesDir.resolve("module-aaudio-sink.so")))
            throw new IOException("PulseAudio AAudio module is missing.");

        String config = String.join("\n",
                "load-module module-native-protocol-unix auth-anonymous=1 "
                        + "auth-cookie-enabled=0 socket=\"" + socket + "\"",
                "load-module module-aaudio-sink rate=44100 volume=1.0 performance_mode=0",
                "set-default-sink AAudioSink",
                ""
        );
        Files.write(configFile, config.getBytes(StandardCharsets.UTF_8));

        String systemLibPath = "/system/lib64";
        String ldLibraryPath = String.format(Locale.US, "%s:%s:%s",
                systemLibPath, nativeLibraryDir, modulesDir);

        // -p overrides the compile-time module path baked into pulseaudio
        // (e.g. /job/.../lib/pulse-13.0/modules) so modules load from app files.
        Path runtimeDir = workDir.resolve("runtime");
        Path stateDir = workDir.resolve("state");
        Path configDir = workDir.resolve("config");
        Files.createDirectories(runtimeDir);
        Files.createDirectories(stateDir);
        Files.createDirectories(configDir);
        FileUtils.chmod(runtimeDir, 0700);
        FileUtils.chmod(stateDir, 0700);
        FileUtils.chmod(configDir, 0700);

        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(workDir)
                .putEnv("LD_LIBRARY_PATH", ldLibraryPath)
                .putEnv("HOME", workDir.toString())
                .putEnv("TMPDIR", filesDir.resolve("tmp").toString())
                .putEnv("PULSE_RUNTIME_PATH", runtimeDir.toString())
                .putEnv("PULSE_STATE_PATH", stateDir.toString())
                .putEnv("PULSE_CONFIG_PATH", configDir.toString())
                .putEnv("XDG_RUNTIME_DIR", runtimeDir.toString())
                .putEnv("LANG", "C.UTF-8")
                .putEnv("LC_ALL", "C.UTF-8")
                .setCommand(
                        binary.toString(),
                        "--system=false",
                        "--disable-shm=true",
                        "--fail=false",
                        "-n",
                        "-p", modulesDir.toString(),
                        "--file=" + configFile,
                        "--daemonize=false",
                        "--use-pid-file=false",
                        "--exit-idle-time=-1",
                        "--log-target=stderr",
                        "--log-level=info"
                )
                .onStdOut(line -> Log.d(TAG, line))
                .onStdErr(line -> Log.w(TAG, line))
                .onExit(code -> Log.i(TAG, "PulseAudio exited: " + code));

        RUNNING.set(executor);
        executor.exec();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (!executor.isRunning())
                throw new IOException("PulseAudio failed to stay running.");
            if (Files.exists(socket))
                return;
            Thread.sleep(50);
        }
        if (!Files.exists(socket))
            Log.w(TAG, "PulseAudio socket not visible yet: " + socket);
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

    public static long getInstallArchiveSize(@NonNull Context context, @NonNull Path filesDir)
            throws IOException {
        Path workDir = filesDir.resolve("pulseaudio");
        Path modulesDir = workDir.resolve("modules/arm64");
        Path stamp = workDir.resolve("modules.stamp");
        Path marker = modulesDir.resolve("module-aaudio-sink.so");
        String installedStamp = "";
        if (Files.isRegularFile(stamp))
            installedStamp = new String(Files.readAllBytes(stamp), StandardCharsets.UTF_8).trim();
        if (Files.isRegularFile(marker) && assetStamp(context).equals(installedStamp))
            return 0;
        return FileUtils.getAssetFileSize(context, ASSET_MODULES);
    }

    private static void installModules(@NonNull Context context, @NonNull Path workDir,
                                       @Nullable CompressCallback progressCallback)
            throws IOException {
        Path modulesDir = workDir.resolve("modules/arm64");
        Path stamp = workDir.resolve("modules.stamp");
        String assetStamp = assetStamp(context);
        String installedStamp = "";
        if (Files.isRegularFile(stamp)) {
            try {
                installedStamp = new String(Files.readAllBytes(stamp), StandardCharsets.UTF_8)
                        .trim();
            } catch (IOException ignored) {
                installedStamp = "";
            }
        }
        Path marker = modulesDir.resolve("module-aaudio-sink.so");
        if (Files.isRegularFile(marker) && assetStamp.equals(installedStamp))
            return;

        Path modulesRoot = workDir.resolve("modules");
        if (Files.isDirectory(modulesRoot)) {
            try (Stream<Path> stream = Files.walk(modulesRoot)) {
                stream.sorted((a, b) -> b.compareTo(a))
                        .forEach(path -> {
                            try {
                                Files.deleteIfExists(path);
                            } catch (IOException ignored) {
                            }
                        });
            }
        }

        try (InputStream in = context.getAssets().open(ASSET_MODULES)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, in, workDir,
                    FileUtils.getAssetFileSize(context, ASSET_MODULES), progressCallback);
        } catch (Exception e) {
            throw new IOException("Failed to extract PulseAudio modules.", e);
        }
        if (Files.isDirectory(modulesRoot)) {
            try (Stream<Path> stream = Files.walk(modulesRoot)) {
                stream.filter(Files::isRegularFile)
                        .forEach(path -> FileUtils.chmod(path, 0755));
            }
        }
        Files.write(stamp, assetStamp.getBytes(StandardCharsets.UTF_8));
    }

    @NonNull
    private static String assetStamp(@NonNull Context context) throws IOException {
        try (InputStream in = context.getAssets().open(ASSET_MODULES)) {
            long size = 0;
            long checksum = 0;
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                size += read;
                for (int i = 0; i < read; i++)
                    checksum = checksum * 31 + (buffer[i] & 0xff);
            }
            return size + ":" + Long.toHexString(checksum);
        }
    }
}
