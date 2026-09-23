package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.audio.FluidSynthServer;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.setting.key.SettingOptions;

import com.winfusion.utils.FileUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

public class AudioConfigure extends Configure {

    private static final String TAG = "AudioConfigure";
    private static final String PULSE_DRIVER = "pulse";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        SettingOptions.AudioBackend backend =
                profile.getSettingWrapper().getContainerAudioBackend();

        Path pulseConfigDir = profile.getRootfs().getRootfsDir()
                .resolve("home/tux/.config/pulse");
        try {
            FileUtils.deleteDirectories(pulseConfigDir);
        } catch (Exception e) {
            Log.w(TAG, "Failed to delete pulse config dir.", e);
        }

        try {
            PulseAudioServer.start(profile.getRootfs().getRootfsDir(), backend);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start PulseAudio.", e);
            throw new LauncherException("Failed to start PulseAudio.", e);
        }

        int volumeGain = profile.getSettingWrapper().getContainerAudioVolumeGain();
        if (volumeGain != 0) {
            String sinkName = switch (backend) {
                case AAudio -> PulseAudioServer.SINK_NAME_AAUDIO;
                case OpenSLES -> PulseAudioServer.SINK_NAME_SLES;
            };
            applyVolumeGain(profile.getRootfs().getRootfsDir(), sinkName, volumeGain);
        }

        startMidiSynth(profile);

        try {
            Path userRegistry = profile.getContainer()
                    .getRegistryPath(WineRegExporter.RegType.User);
            if (Files.isRegularFile(userRegistry))
                WineRegistryConfigurator.applyAudioDriver(userRegistry, PULSE_DRIVER);
        } catch (Exception e) {
            Log.e(TAG, "Failed to configure audio.", e);
            throw new LauncherException("Failed to configure audio.", e);
        }
    }

    private void applyVolumeGain(@NonNull Path rootfsDir,
                                  @NonNull String sinkName,
                                  int gain) {
        Path pactlBin = rootfsDir.resolve("usr/bin/pactl");
        if (!Files.isRegularFile(pactlBin)) {
            Log.w(TAG, "pactl not found, skip setting volume gain.");
            return;
        }

        int volume = Math.max(0, Math.min(150, 100 + gain));
        String volumeArg = volume + "%";

        Path libDir = rootfsDir.resolve("usr/lib");
        Path tmpDir = rootfsDir.resolve("usr/tmp");

        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", rootfsDir.toString())
                .putEnv("LD_LIBRARY_PATH", libDir.toString())
                .putEnv("PULSE_RUNTIME_PATH", tmpDir.toString())
                .putEnv("PULSE_STATE_PATH", tmpDir.toString())
                .setCommand(pactlBin.toString(), "set-sink-volume", sinkName, volumeArg)
                .onStdOut(line -> Log.d(TAG, "pactl: " + line))
                .onStdErr(line -> Log.d(TAG, "pactl: " + line));
        try {
            executor.exec();
            executor.waitFor(3, TimeUnit.SECONDS);
            Log.i(TAG, "Set sink " + sinkName + " volume to " + volumeArg);
        } catch (Exception e) {
            Log.w(TAG, "Failed to set volume gain.", e);
        }
    }

    /**
     * 启动 MIDI 合成器（rootfs 里的 fluidsynth 进程）。
     * <p>
     * SoundFont 已由 {@link SoundfontConfigure} 校验并写进 {@link Profile}，
     * 未配置 SoundFont 时不启动合成器（与旧的 MIDI 驱动行为一致）。
     * </p>
     */
    private void startMidiSynth(@NonNull Profile profile) throws LauncherException {
        Path soundfont = profile.getSoundfontPath();
        if (soundfont == null) {
            Log.i(TAG, "No MIDI SoundFont configured, skip starting FluidSynth.");
            return;
        }

        int midiGain = profile.getSettingWrapper().getContainerAudioMIDIVolumeGain();
        try {
            FluidSynthServer.start(profile.getRootfs().getRootfsDir(), soundfont, midiGain);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start FluidSynth.", e);
            throw new LauncherException("Failed to start FluidSynth.", e);
        }
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        return 0;
    }

    @Override
    public int stageResId() {
        return R.string.audio;
    }

}
