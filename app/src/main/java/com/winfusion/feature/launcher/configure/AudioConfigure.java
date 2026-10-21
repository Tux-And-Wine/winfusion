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

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class AudioConfigure extends Configure {

    private static final String TAG = "AudioConfigure";
    private static final String PULSE_DRIVER = "pulse";
    /**
     * Wine 侧音频驱动名（{@code HKCU\Software\Wine\Drivers} 的 {@code Audio}）：直连 AAudio 时用它。
     * <p>
     * 对应的模块是 wine 的 {@code wineaaudio.drv}：它自己持有 mmdevapi 的渲染缓冲，
     * AAudio 数据回调直接从这块缓冲取数，没有 winealsa 那个 10ms 定时器，也没有 ALSA 环。
     * </p>
     */
    private static final String AAUDIO_DRIVER = "aaudio";
    /** wine 模块目录形如 {@code aarch64-windows}，架构名随构建而变，找驱动时用它。 */
    private static final String WINE_MODULE_GLOB = "*-windows";
    private static final String AAUDIO_MODULE = "wineaaudio.drv";

    /** 环境变量名：Wine 侧内置合成器加载的音色库（.sf2 文件或存放 .sf2 的目录）。 */
    private static final String ENV_MIDI_SOUNDFONT = "WINE_MIDI_SOUNDFONT";
    /** 环境变量名：Wine 侧内置合成器的音频驱动（空表示不注入，由 Wine 侧自己挑）。 */
    private static final String ENV_MIDI_AUDIO_DRIVER = "WINE_MIDI_AUDIO_DRIVER";
    /** 环境变量名：Wine 侧内置合成器的 {@code synth.gain}。 */
    private static final String ENV_MIDI_GAIN = "WINE_MIDI_GAIN";
    /** 音量设置项的满档值：等于它就不必去动 sink，PulseAudio 的 sink 本来就是满的。 */
    private static final int VOLUME_FULL = 100;
    /**
     * 环境变量名：libpulse 客户端流的缓冲时长（毫秒）。
     * <p>
     * 读它的是容器里的 {@code libpulse.so}（"Failed to parse $PULSE_LATENCY_MSEC" 就是它的报错），
     * 不是 PulseAudio 守护进程：{@code winepulse.drv} 在 wine 进程内 dlopen libpulse 建流，libpulse 用
     * 这个值覆盖那次流请求的 tlength。所以它只对走 libpulse 的客户端生效 —— pulse 通路的
     * wine 渲染、以及 MIDI 合成器（同样在 wine 进程里走 libpulse），AAudio 直通不经过它。
     * </p>
     */
    private static final String ENV_PULSE_LATENCY = "PULSE_LATENCY_MSEC";
    /** 延迟滑块的下限：再小 libpulse 会抬回守护进程的最小请求量，下发也没用。 */
    private static final int LATENCY_MIN = 4;
    /** 延迟滑块的上限：留够压住挑剔设备的余量，再大就明显对不上口型了。 */
    private static final int LATENCY_MAX = 200;
    /** MIDI 后端选项里代表 PulseAudio 的那个值，与 {@code setting_options.xml} 的 midiDriverValues 一致。 */
    private static final String MIDI_DRIVER_PULSE = "pulseaudio";
    /** MIDI 后端选项里代表「自动」的值：不注入 {@code WINE_MIDI_AUDIO_DRIVER}，交给 Wine 自己挑。 */
    private static final String MIDI_DRIVER_AUTO = "auto";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        SettingOptions.AudioBackend backend =
                profile.getSettingWrapper().getContainerAudioBackend();
        SettingOptions.AudioPath path =
                profile.getSettingWrapper().getContainerAudioPath();

        Path rootfsDir = profile.getRootfs().getRootfsDir();
        // 容器主目录（rootfs/home/tux，是个指向 home/containers/<容器>/home 的符号链接）。
        // 守护进程、wine 里的 libpulse 客户端、pactl 三方必须都拿它当 HOME：认证 cookie 在
        // $HOME/.config/pulse/cookie，谁换一个 HOME 谁就会因为 cookie 对不上而连不上。
        Path homeDir = profile.getContainer().getUserHomeDir();

        if (path == SettingOptions.AudioPath.AAudio) {
            // 这条通路不起守护进程，下面 pulse 那一整套（cookie 目录、PULSE_*、pactl 音量）都不适用
            configureAAudioPath(profile, rootfsDir, backend);
            return;
        }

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
        applyPulseLatency(profile);

        int volumeGain = profile.getSettingWrapper().getContainerAudioVolumeGain();
        if (volumeGain != VOLUME_FULL) {
            String sinkName = switch (backend) {
                case AAudio -> PulseAudioServer.SINK_NAME_AAUDIO;
                case OpenSLES -> PulseAudioServer.SINK_NAME_SLES;
            };
            applyVolumeGain(rootfsDir, homeDir, sinkName, volumeGain);
        }

        setupMidiSynth(profile);
        applyWineAudioDriver(profile, PULSE_DRIVER);
    }

    /**
     * 直连 AAudio（wine 的 {@code wineaaudio.drv}）这条通路的容器配置。
     * <p>
     * 与 pulse 那条路互斥：这里<b>不启动</b> PulseAudio 守护进程，也不下发 {@code PULSE_*}；
     * Wine 侧用 {@code wineaaudio.drv}，由它把 mmdevapi 的渲染缓冲直接喂给 AAudio。
     * </p>
     * <p>
     * 驱动文件在不在不影响容器启动：wine 装在哪、装没装这个模块，都不该成为进不去容器的理由；
     * 缺了它 wine 会退回注册表候选列表里的其它后端，最多没声音。这里只留一条日志。
     * </p>
     */
    private void configureAAudioPath(@NonNull Profile profile, @NonNull Path rootfsDir,
                                     @NonNull SettingOptions.AudioBackend backend)
            throws LauncherException {
        Path driver = findAaudioModule(rootfsDir);
        if (driver == null) {
            Log.w(TAG, AAUDIO_MODULE + " not found, wine will fall back to another audio driver.");
        } else {
            Log.i(TAG, "Container audio path: AAudio, driver " + driver);
        }

        // 上一轮可能是 pulse 通路：那边起的守护进程会一直占着输出设备。没在跑时 stop() 是空操作。
        PulseAudioServer.stop(rootfsDir);

        // MIDI 合成器（wine 里的 fluidsynth）与 wine 自己的渲染驱动是两条独立的路：它要的是
        // 一个能连上的输出后端。选了 pulseaudio 就必须有守护进程，否则合成器建不出端口、
        // midiOutOpen 失败，播放器连窗口都进不去。这一条与"AAudio 直通"并不矛盾：wine 仍然
        // 直接喂 AAudio，pulse 只作为合成器的出口。
        ensureMidiOutput(profile, rootfsDir, backend);

        // 驱动里没有音量控制，滑块在这条路上不生效；照实说，别让它看着像生效了
        int volumeGain = profile.getSettingWrapper().getContainerAudioVolumeGain();
        if (volumeGain != VOLUME_FULL) {
            Log.i(TAG, "AAudio path has no volume control, gain " + volumeGain
                    + "% is ignored.");
        }

        setupMidiSynth(profile);
        applyWineAudioDriver(profile, AAUDIO_DRIVER);
    }

    /** 「自动」与旧版本留下的空串都表示不指定驱动，交给 Wine 自己挑。 */
    private static boolean isMidiAuto(@NonNull String driver) {
        return driver.isEmpty() || MIDI_DRIVER_AUTO.equals(driver);
    }

    /**
     * 按 MIDI 后端补齐它的输出通路。只有 {@code pulseaudio} 这一种需要额外动作：起守护进程并把
     * {@code PULSE_*} 指向它。{@code opensles} 走 rootfs 里的 libOpenSLES 代理，{@code auto}
     * 由 Wine 侧按 opensles → pulseaudio 的顺序自己挑，两种情况这里都不插手。
     * <p>
     * 起不来只记日志、不拦容器：那是 MIDI 没有声音，不该让人进不去系统。
     * </p>
     */
    private void ensureMidiOutput(@NonNull Profile profile, @NonNull Path rootfsDir,
                                  @NonNull SettingOptions.AudioBackend backend) {
        String midiDriver = profile.getSettingWrapper().getContainerAudioMIDIDriver();
        if (!MIDI_DRIVER_PULSE.equals(midiDriver)) {
            Log.i(TAG, "MIDI backend " + (isMidiAuto(midiDriver) ? "<auto>" : midiDriver)
                    + " needs no PulseAudio daemon.");
            return;
        }

        try {
            PulseAudioServer.start(rootfsDir, backend);
        } catch (Exception e) {
            Log.e(TAG, "MIDI backend is pulseaudio but PulseAudio failed to start; "
                    + "the synth will not get an output port.", e);
            return;
        }

        // 与 pulse 通路同一套环境：客户端只凭 XDG_RUNTIME_DIR 会算成 usr/tmp/pulse/native，
        // 而守护进程的 socket 在 usr/tmp/native。
        Path tmpDir = rootfsDir.resolve("usr/tmp");
        profile.getEnv().put("PULSE_RUNTIME_PATH", tmpDir.toString());
        profile.getEnv().put("PULSE_STATE_PATH", tmpDir.toString());
        // 合成器也是 libpulse 客户端：延迟这一项对它同样成立，别让 MIDI 拖一条厚缓冲
        applyPulseLatency(profile);

        Log.i(TAG, "MIDI backend is pulseaudio: PulseAudio started for the synth only, "
                + "wine still renders through " + AAUDIO_DRIVER + ".");
    }

    /**
     * 找 {@code wineaaudio.drv}：wine 装在自己的 prefix 下（{@code usr/opt/<包名>/lib/wine}），
     * 也可能是 {@code usr/lib/wine}，两种都试。只用来打日志，找不到不影响启动。
     */
    private Path findAaudioModule(@NonNull Path rootfsDir) {
        Path driver = findAaudioModuleIn(rootfsDir.resolve("usr/lib/wine"));
        if (driver != null)
            return driver;

        Path optDir = rootfsDir.resolve("usr/opt");
        if (!Files.isDirectory(optDir))
            return null;
        try (DirectoryStream<Path> prefixes = Files.newDirectoryStream(optDir)) {
            for (Path prefix : prefixes) {
                driver = findAaudioModuleIn(prefix.resolve("lib/wine"));
                if (driver != null)
                    return driver;
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to look for " + AAUDIO_MODULE + ".", e);
        }
        return null;
    }

    private Path findAaudioModuleIn(@NonNull Path wineDir) {
        if (!Files.isDirectory(wineDir))
            return null;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(wineDir, WINE_MODULE_GLOB)) {
            for (Path dir : dirs) {
                Path drv = dir.resolve(AAUDIO_MODULE);
                if (Files.isRegularFile(drv))
                    return drv;
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to look for " + AAUDIO_MODULE + ".", e);
        }
        return null;
    }

    /**
     * 把音频驱动名写进容器的 user.reg（{@code HKCU\Software\Wine\Drivers} 的 {@code Audio}）。
     * <p>
     * Wine 只在第一次建前缀时挑驱动，之后就读这个值；改设置项如果不改它，
     * 用户切了通路却还是老驱动，听起来就像设置没生效。
     * </p>
     */
    private void applyWineAudioDriver(@NonNull Profile profile, @NonNull String driver)
            throws LauncherException {
        try {
            Path userRegistry = profile.getContainer()
                    .getRegistryPath(WineRegExporter.RegType.User);
            if (Files.isRegularFile(userRegistry))
                WineRegistryConfigurator.applyAudioDriver(userRegistry, driver);
        } catch (Exception e) {
            Log.e(TAG, "Failed to configure audio.", e);
            throw new LauncherException("Failed to configure audio.", e);
        }
    }

    /**
     * 把设置页的延迟档位下发为 {@code PULSE_LATENCY_MSEC}。
     * <p>
     * 这是 libpulse 的客户端变量，不是守护进程的配置项：容器里的 {@code libpulse.so} 读到它之后，
     * 会拿它覆盖流的 tlength。所以同步下发就够了，不必重启守护进程，也不用改 {@code daemon.conf}。
     * </p>
     */
    private void applyPulseLatency(@NonNull Profile profile) {
        int latency = profile.getSettingWrapper().getContainerAudioLatency();
        // 0 及以下只可能来自手改过的旧配置：当成「不干预」，由 libpulse 用自己的默认值
        if (latency <= 0) {
            Log.i(TAG, "PulseAudio client latency: <libpulse default>");
            return;
        }
        int clamped = Math.max(LATENCY_MIN, Math.min(LATENCY_MAX, latency));
        profile.getEnv().put(ENV_PULSE_LATENCY, String.valueOf(clamped));
        Log.i(TAG, "PulseAudio client latency: " + clamped + " ms ("
                + ENV_PULSE_LATENCY + ")");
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
        // auto 不能注入：fluidsynth 不认识这个名字，注入后它会对所有后端都建失败
        if (!isMidiAuto(driver))
            profile.getEnv().put(ENV_MIDI_AUDIO_DRIVER, driver);

        int midiVolume = profile.getSettingWrapper().getContainerAudioMIDIVolumeGain();
        // 与 MIDI 测试页共用同一条换算，否则同一个数值在容器里和调试页里响度不一致
        profile.getEnv().put(ENV_MIDI_GAIN, String.format(Locale.ROOT, "%.3f",
                FluidSynthServer.gainForVolumeGain(midiVolume)));
        Log.i(TAG, "MIDI synth parameters injected: " + ENV_MIDI_SOUNDFONT + "="
                + (soundfonts.isEmpty() ? "<auto>" : joinSoundfonts(soundfonts))
                + ", " + ENV_MIDI_AUDIO_DRIVER + "="
                + (isMidiAuto(driver) ? "<auto>" : driver)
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
