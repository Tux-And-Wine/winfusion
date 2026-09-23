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
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class AudioConfigure extends Configure {

    private static final String TAG = "AudioConfigure";
    private static final String PULSE_DRIVER = "pulse";

    /** 环境变量名：Wine 侧内置合成器加载的音色库（.sf2）绝对路径。 */
    private static final String ENV_MIDI_SOUNDFONT = "WINE_MIDI_SOUNDFONT";
    /** 环境变量名：Wine 侧内置合成器的 {@code synth.gain}。 */
    private static final String ENV_MIDI_GAIN = "WINE_MIDI_GAIN";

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

        setupMidiSynth(profile);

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
     * 下发 MIDI 合成器的两个参数，MIDI 本身由 Wine 本体在容器进程内合成。
     * <p>
     * 链路：游戏 → winmm → 内置 {@code midimap.dll}（按名字加载的那一个）→ 同进程的
     * {@code midimap.so} → {@code dlopen} rootfs 的 {@code libfluidsynth.so} → opensles。
     * 整条链路都在 wine 进程里，winfusion 侧既没有网桥也不再有独立的合成器进程；
     * 调试页那份 rootfs 合成器（{@link FluidSynthServer}）仍然只服务于 MIDI 测试页。
     * </p>
     * <p>
     * 这里只做一件事：把设置页的音色库与 MIDI 音量<b>通过环境变量</b>送进容器 ——
     * Wine 侧读不到 Android 的 SharedPreferences，这是唯一的下发通道。两个变量都是可选增强，
     * 缺失时 Wine 侧按 {@code $WINFUSION_HOME/contents/soundfont} 自己找音色库（优先内置那个）、
     * 增益退回它自己的缺省值。
     * </p>
     */
    private void setupMidiSynth(@NonNull Profile profile) {
        Path soundfont = profile.getSoundfontPath();
        if (soundfont != null)
            profile.getEnv().put(ENV_MIDI_SOUNDFONT, soundfont.toString());
        else
            Log.i(TAG, "No MIDI SoundFont configured, Wine will look one up in contents/soundfont.");

        int midiGain = profile.getSettingWrapper().getContainerAudioMIDIVolumeGain();
        // 与 rootfs 侧合成器的 -g 共用同一个换算，否则同一个滑块在容器里和调试页里响度不一致
        profile.getEnv().put(ENV_MIDI_GAIN, String.format(Locale.ROOT, "%.3f",
                FluidSynthServer.gainForVolumeGain(midiGain)));
        Log.i(TAG, "MIDI synth parameters injected: " + ENV_MIDI_SOUNDFONT + "="
                + (soundfont != null ? soundfont : "<auto: contents/soundfont>")
                + ", " + ENV_MIDI_GAIN + "=" + profile.getEnv().get(ENV_MIDI_GAIN));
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
