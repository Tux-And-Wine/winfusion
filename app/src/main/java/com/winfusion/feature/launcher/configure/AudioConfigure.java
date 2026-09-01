package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.utils.FileUtils;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class AudioConfigure extends Configure {

    private static final String PLUGIN_NAME = "libasound_module_pcm_winfusion.so";
    private static final String CONFIG_ASSET = "builtin/alsa/winfusion.conf";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        SettingOptions.AudioDriver driver =
                profile.getSettingWrapper().getContainerAudioDriver();
        if (driver != SettingOptions.AudioDriver.ALSA &&
                driver != SettingOptions.AudioDriver.PulseAudio) {
            profile.getSettingWrapper().setContainerAudioDriver(SettingOptions.AudioDriver.ALSA);
            driver = SettingOptions.AudioDriver.ALSA;
            profile.saveConfig();
        }
        if (profile.getSettingWrapper().getContainerAudioBackend() !=
                SettingOptions.AudioBackend.AAudio) {
            profile.getSettingWrapper().setContainerAudioBackend(
                    SettingOptions.AudioBackend.AAudio);
            profile.saveConfig();
        }

        try {
            if (driver == SettingOptions.AudioDriver.PulseAudio)
                configurePulse(profile, context);
            else
                configureAlsa(profile, context);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LauncherException("Failed to configure audio.", e);
        } catch (Exception e) {
            throw new LauncherException("Failed to configure audio.", e);
        }
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (profile.getSettingWrapper().getContainerAudioDriver() !=
                SettingOptions.AudioDriver.PulseAudio)
            return 0;
        try {
            return PulseAudioServer.getInstallArchiveSize(context, profile.getFilesDir());
        } catch (Exception e) {
            throw new LauncherException("Failed to inspect PulseAudio modules.", e);
        }
    }

    @Override
    public int stageResId() {
        return R.string.audio;
    }

    private void configureAlsa(@NonNull Profile profile, @NonNull Context context)
            throws Exception {
        PulseAudioServer.stop();
        installAlsaRuntime(profile.getRootfs(), context);
        setupAlsaEnvironment(profile);
        setupRegistry(profile, "alsa");
    }

    private void configurePulse(@NonNull Profile profile, @NonNull Context context)
            throws Exception {
        Path filesDir = profile.getFilesDir();
        PulseAudioServer.start(context, filesDir, getProgressCallback());
        try {
            Path socket = PulseAudioServer.socketPath(filesDir);
            Map<String, String> env = profile.getEnv();
            env.put("PULSE_SERVER", "unix:" + socket);
            env.put("PULSE_LATENCY_MSEC", "60");
            env.remove("ALSA_CONFIG_PATH");
            env.remove("ALSA_CONFIG_DIR");
            env.remove("ALSA_PLUGIN_DIR");
            setupRegistry(profile, "pulse");
        } catch (Exception e) {
            PulseAudioServer.stop();
            throw e;
        }
    }

    private void installAlsaRuntime(@NonNull Rootfs rootfs, @NonNull Context context)
            throws Exception {
        Path usr = rootfs.getRootfsDir().resolve("usr");
        Path libraryDirectory = usr.resolve("lib");
        Path pluginDirectory = libraryDirectory.resolve("alsa-lib");
        Path configDirectory = usr.resolve("share/alsa");
        Path library = libraryDirectory.resolve("libasound.so");
        Path soname = libraryDirectory.resolve("libasound.so.2");
        Path pluginSource = Paths.get(context.getApplicationInfo().nativeLibraryDir,
                PLUGIN_NAME);
        Path pluginTarget = pluginDirectory.resolve(PLUGIN_NAME);
        Path pluginTemporary = pluginDirectory.resolve(PLUGIN_NAME + ".tmp");

        if (!Files.isRegularFile(library))
            throw new IllegalStateException("ALSA library is not installed: " + library);
        if (!Files.isRegularFile(pluginSource))
            throw new IllegalStateException("ALSA plugin is not installed: " + pluginSource);
        Files.createDirectories(pluginDirectory);
        Files.createDirectories(configDirectory);
        Files.copy(pluginSource, pluginTemporary, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(pluginTemporary, pluginTarget, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(pluginTemporary, pluginTarget, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pluginTemporary);
        }
        FileUtils.copyFileFromAssets(context, CONFIG_ASSET,
                configDirectory.resolve("winfusion.conf"));
        if (!Files.exists(soname)) {
            if (Files.exists(soname, LinkOption.NOFOLLOW_LINKS))
                Files.delete(soname);
            Files.createSymbolicLink(soname, Paths.get("libasound.so"));
        }
    }

    private void setupAlsaEnvironment(@NonNull Profile profile) {
        Path usr = profile.getRootfs().getRootfsDir().resolve("usr");
        Map<String, String> env = profile.getEnv();

        env.put("ALSA_CONFIG_PATH", usr.resolve("share/alsa/winfusion.conf").toString());
        env.put("ALSA_CONFIG_DIR", usr.resolve("share/alsa").toString());
        env.put("ALSA_PLUGIN_DIR", usr.resolve("lib/alsa-lib").toString());
        env.remove("PULSE_SERVER");
        env.remove("PULSE_LATENCY_MSEC");
    }

    private void setupRegistry(@NonNull Profile profile, @NonNull String audioDriver)
            throws Exception {
        Path userRegistry = profile.getContainer().getWinePrefixDir().resolve("user.reg");
        String expected = "\"Audio\"=\"" + audioDriver + "\"";
        if (Files.isRegularFile(userRegistry)) {
            for (String line : Files.readAllLines(userRegistry)) {
                if (line.trim().equals(expected))
                    return;
            }
        }
        if (profile.getWineBinaryPath() == null ||
                (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
            throw new IllegalStateException("Wine must be configured before audio.");
        ShellExecutor command = new ShellExecutor()
                .putEnv(profile.getEnv());
        if (profile.isArm64EC()) {
            command.setCommand(
                    profile.getWineBinaryPath().toString(),
                    "reg", "add", "HKCU\\Software\\Wine\\Drivers",
                    "/v", "Audio", "/t", "REG_SZ", "/d", audioDriver, "/f"
            );
        } else {
            command.setCommand(
                    profile.getBox64BinaryPath().toString(),
                    profile.getWineBinaryPath().toString(),
                    "reg", "add", "HKCU\\Software\\Wine\\Drivers",
                    "/v", "Audio", "/t", "REG_SZ", "/d", audioDriver, "/f"
            );
        }
        command.exec();
        if (!command.waitFor(30, TimeUnit.SECONDS)) {
            command.stopAndWait(true, 1, TimeUnit.SECONDS);
            throw new IllegalStateException("Wine registry update timed out.");
        }
        int result = command.waitFor();
        if (result != 0)
            throw new IllegalStateException("Wine registry update failed: " + result);
    }
}
