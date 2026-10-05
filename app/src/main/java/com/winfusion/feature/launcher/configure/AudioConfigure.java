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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class AudioConfigure extends Configure {

    private static final String TAG = "AudioConfigure";
    private static final String PULSE_DRIVER = "pulse";

    /** 环境变量名：Wine 侧内置合成器加载的音色库（.sf2 文件或存放 .sf2 的目录）。 */
    private static final String ENV_MIDI_SOUNDFONT = "WINE_MIDI_SOUNDFONT";
    /** 环境变量名：Wine 侧内置合成器的音频驱动（空表示不注入，由 Wine 侧自己挑）。 */
    private static final String ENV_MIDI_AUDIO_DRIVER = "WINE_MIDI_AUDIO_DRIVER";
    /** 环境变量名：Wine 侧内置合成器的 {@code synth.gain}。 */
    private static final String ENV_MIDI_GAIN = "WINE_MIDI_GAIN";
    /** 音量设置项的满档值：等于它就不必去动 sink，PulseAudio 的 sink 本来就是满的。 */
    private static final int VOLUME_FULL = 100;

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        SettingOptions.AudioBackend backend =
                profile.getSettingWrapper().getContainerAudioBackend();

        Path rootfsDir = profile.getRootfs().getRootfsDir();
        // 容器主目录（rootfs/home/tux，是个指向 home/containers/<容器>/home 的符号链接）。
        // 守护进程、wine 里的 libpulse 客户端、pactl 三方必须都拿它当 HOME：认证 cookie 在
        // $HOME/.config/pulse/cookie，谁换一个 HOME 谁就会因为 cookie 对不上而连不上。
        Path homeDir = profile.getContainer().getUserHomeDir();

        Path pulseConfigDir = homeDir.resolve(".config/pulse");
        try {
            // 目标不存在是常态（第一次启动、或上一轮根本没起来），而 deleteDirectories 对不存在的
            // 路径会抛 IllegalArgumentException —— 那不是错误，别为它留一条 W 级日志扰乱判断
            if (Files.isDirectory(pulseConfigDir))
                FileUtils.deleteDirectories(pulseConfigDir);
        } catch (Exception e) {
            Log.w(TAG, "Failed to delete pulse config dir.", e);
        }

        try {
            PulseAudioServer.start(rootfsDir, backend);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start PulseAudio.", e);
            // 原因必须一起带进消息：错误弹窗只显示 message，而「为什么起不来」——守护进程自己最后
            // 几行输出（Daemon already running. / 模块加载失败 / 链接器报错）——全在 cause 里。
            String reason = e.getMessage();
            throw new LauncherException(reason == null || reason.isEmpty()
                    ? "Failed to start PulseAudio."
                    : "Failed to start PulseAudio: " + reason, e);
        }

        // 让容器里的 libpulse 客户端（winepulse.drv 走的是 pa_context_connect(NULL) 默认解析）
        // 与守护进程落在同一个 runtime 目录：守护进程带 PULSE_RUNTIME_PATH=<rootfs>/usr/tmp，
        // unix socket 就是 usr/tmp/native；而客户端只凭 XDG_RUNTIME_DIR 会自己算成
        // usr/tmp/pulse/native —— 差一级目录，表现就是「守护进程在跑，客户端永远连不上」。
        Path tmpDir = rootfsDir.resolve("usr/tmp");
        profile.getEnv().put("PULSE_RUNTIME_PATH", tmpDir.toString());
        profile.getEnv().put("PULSE_STATE_PATH", tmpDir.toString());

        int volumeGain = profile.getSettingWrapper().getContainerAudioVolumeGain();
        if (volumeGain != VOLUME_FULL) {
            String sinkName = switch (backend) {
                case AAudio -> PulseAudioServer.SINK_NAME_AAUDIO;
                case OpenSLES -> PulseAudioServer.SINK_NAME_SLES;
            };
            applyVolumeGain(rootfsDir, homeDir, sinkName, volumeGain);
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

    /**
     * 用 pactl 把守护进程的 sink 音量设成设置页那一档。
     * <p>
     * pactl 也是 libpulse 客户端：<b>HOME 必须与守护进程一致</b>（容器主目录），
     * 否则它会去别的 HOME 底下找 cookie（{@code $HOME/.config/pulse/cookie}），认证不过，
     * 这条命令就白跑了——日志里只会剩一句「Failed to set volume gain」。
     * </p>
     */
    private void applyVolumeGain(@NonNull Path rootfsDir,
                                  @NonNull Path homeDir,
                                  @NonNull String sinkName,
                                  int volume) {
        Path pactlBin = rootfsDir.resolve("usr/bin/pactl");
        if (!Files.isRegularFile(pactlBin)) {
            Log.w(TAG, "pactl not found, skip setting volume gain.");
            return;
        }

        // 设置页给的就是百分比本身（0 静音 / 100 满），夹一下只是防越界的旧值
        int clamped = Math.max(0, Math.min(VOLUME_FULL, volume));
        String volumeArg = clamped + "%";

        Path libDir = rootfsDir.resolve("usr/lib");
        Path tmpDir = rootfsDir.resolve("usr/tmp");

        ShellExecutor executor = new ShellExecutor()
                .setWorkingDir(rootfsDir)
                .putEnv("HOME", homeDir.toString())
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
     * 下发 MIDI 合成器的参数，MIDI 本身由 Wine 本体在容器进程内合成。
     * <p>
     * 链路：游戏 → winmm → 内置 {@code midimap.dll}（按名字加载的那一个）→ 同进程的
     * {@code midimap.so} → {@code dlopen} rootfs 的 {@code libfluidsynth.so}。
     * 整条链路都在 wine 进程里，winfusion 侧既没有网桥也不再有独立的合成器进程；
     * 调试页那份 rootfs 合成器（{@link FluidSynthServer}）仍然只服务于 MIDI 测试页。
     * </p>
     * <p>
     * 这里只做一件事：把设置页的几个 MIDI 参数<b>通过环境变量</b>送进容器 ——
     * Wine 侧读不到 Android 的 SharedPreferences，这是唯一的下发通道。
     * </p>
     * <ul>
     *     <li>{@code WINE_MIDI_SOUNDFONT}：要加载的音色库，是<b>用 {@code :} 分隔的一组绝对路径</b>。
     *         设置页勾中的那几个就是这里的那几个：勾一个就只加载它（隔离，方便对比听感），
     *         勾几个就一起加载（GM 主库 + GS 变体包这类组合）；Wine 侧不会自己加料。
     *         一个都没有时不注入，Wine 侧按自己那套目录找。</li>
     *     <li>{@code WINE_MIDI_AUDIO_DRIVER}：合成器输出用的音频驱动。选「自动」时<b>不注入</b>，
     *         由 Wine 侧按内置候选链挑；选了某个驱动就只用它，建不出来时合成器端口不出现。</li>
     *     <li>{@code WINE_MIDI_GAIN}：{@code synth.gain}，与 MIDI 测试页那个滑块同一条换算曲线。</li>
     * </ul>
     */
    private void setupMidiSynth(@NonNull Profile profile) {
        List<Path> soundfonts = profile.getSoundfontPaths();
        if (!soundfonts.isEmpty())
            profile.getEnv().put(ENV_MIDI_SOUNDFONT, joinSoundfonts(soundfonts));
        else
            Log.i(TAG, "No MIDI SoundFont configured, Wine will look one up in its own directories.");

        String driver = profile.getSettingWrapper().getContainerAudioMIDIDriver();
        if (!driver.isEmpty())
            profile.getEnv().put(ENV_MIDI_AUDIO_DRIVER, driver);

        int midiVolume = profile.getSettingWrapper().getContainerAudioMIDIVolumeGain();
        // 与 MIDI 测试页共用同一条换算，否则同一个数值在容器里和调试页里响度不一致
        profile.getEnv().put(ENV_MIDI_GAIN, String.format(Locale.ROOT, "%.3f",
                FluidSynthServer.gainForVolumeGain(midiVolume)));
        Log.i(TAG, "MIDI synth parameters injected: " + ENV_MIDI_SOUNDFONT + "="
                + (soundfonts.isEmpty() ? "<auto>" : joinSoundfonts(soundfonts))
                + ", " + ENV_MIDI_AUDIO_DRIVER + "="
                + (driver.isEmpty() ? "<auto>" : driver)
                + ", " + ENV_MIDI_GAIN + "=" + profile.getEnv().get(ENV_MIDI_GAIN));
    }

    /**
     * 音色库路径拼成 {@code WINE_MIDI_SOUNDFONT} 认的那一串：{@code :} 分隔，顺序即加载顺序。
     * 应用内的路径里不会有 {@code :}，所以不需要转义。
     */
    @NonNull
    private static String joinSoundfonts(@NonNull List<Path> soundfonts) {
        StringBuilder builder = new StringBuilder();
        for (Path soundfont : soundfonts) {
            if (builder.length() > 0)
                builder.append(':');
            builder.append(soundfont);
        }
        return builder.toString();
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
