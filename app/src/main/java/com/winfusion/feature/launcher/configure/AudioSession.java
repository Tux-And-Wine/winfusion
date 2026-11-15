package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.winfusion.R;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.manager.Constants;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 容器音频这一步：决定走哪条输出通路、把守护进程与音色库准备好、把驱动名写进注册表。
 *
 * <p>
 * 两条输出通路互斥：
 * </p>
 * <ul>
 *     <li><b>PulseAudio</b>：起 rootfs 里的 {@code usr/bin/pulseaudio}，wine 侧用
 *         {@code winepulse.drv} 经 libpulse 连它；音量由 {@code pactl} 调 sink。</li>
 *     <li><b>AAudio 直通</b>：不起守护进程，wine 用 {@code wineaaudio.drv} 直接喂 AAudio。
 *         这条路上没有音量控制（驱动里没有那一层）。</li>
 * </ul>
 *
 * <p>
 * 音色库也在这里解析：{@link com.winfusion.feature.launcher.LaunchPlan} 组环境时要读
 * {@link Profile#getSoundfontPaths()}，所以必须在起 wine 之前把勾选的那些校验成绝对路径。
 * </p>
 *
 * <p>
 * 这里不写环境变量 —— {@code PULSE_*}、{@code WINE_MIDI_*} 都由 LaunchPlan 一处算。
 * 本类只管「进程与文件」：起没起守护进程、注册表里写哪个驱动。
 * </p>
 */
public class AudioSession extends Configure {

    private static final String TAG = "AudioSession";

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

    /** 音量设置项的满档值：等于它就不必去动 sink，PulseAudio 的 sink 本来就是满的。 */
    private static final int VOLUME_FULL = 100;
    /** MIDI 后端选项里代表 PulseAudio 的那个值，与 {@code setting_options.xml} 的 midiDriverValues 一致。 */
    private static final String MIDI_DRIVER_PULSE = "pulseaudio";
    /** MIDI 后端选项里代表「自动」的值：不指定驱动，交给 Wine 自己挑。 */
    private static final String MIDI_DRIVER_AUTO = "auto";

    /** 设置里可能残留的旧值：更早的版本用 {@code builtin} 表示内置音色库。 */
    private static final String LEGACY_BUILTIN = "builtin";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        // 先解析音色库：后面组环境时要读它，且与音频通路选择无关。
        resolveSoundfonts(profile);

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
            configureAAudioPath(profile, context, rootfsDir, backend);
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
            /* 音频守护进程起不来只意味着容器里没声音，不该拦住启动：以前这里抛异常，
             * 结果是弹一个必须确认、点完就退出的对话框，用户连进去改音频设置的机会
             * 都没有。这里降级成一条警告，把原因一并带上（守护进程自己最后几行输出
             * 在 cause 里），剩下的步骤也不再往下走——后面全都是对它的操作。 */
            Log.e(TAG, "Failed to start PulseAudio.", e);
            String reason = e.getMessage();
            warn(context.getString(R.string.launch_warning_audio)
                    + (reason == null || reason.isEmpty() ? "" : ": " + reason));
            return;
        }

        int volumeGain = profile.getSettingWrapper().getContainerAudioVolumeGain();
        if (volumeGain != VOLUME_FULL) {
            String sinkName = switch (backend) {
                case AAudio -> PulseAudioServer.SINK_NAME_AAUDIO;
                case OpenSLES -> PulseAudioServer.SINK_NAME_SLES;
            };
            applyVolumeGain(rootfsDir, homeDir, sinkName, volumeGain);
        }

        applyWineAudioDriver(profile, context, PULSE_DRIVER,
                R.string.launch_warning_audio);
    }

    /**
     * 直连 AAudio（wine 的 {@code wineaaudio.drv}）这条通路的容器配置。
     * <p>
     * 与 pulse 那条路互斥：这里<b>不启动</b> PulseAudio 守护进程供 wine 用；wine 侧用
     * {@code wineaaudio.drv}，由它把 mmdevapi 的渲染缓冲直接喂给 AAudio。
     * </p>
     * <p>
     * 驱动文件在不在不影响容器启动：wine 装在哪、装没装这个模块，都不该成为进不去容器的理由；
     * 缺了它 wine 会退回注册表候选列表里的其它后端，最多没声音。这里只留一条日志。
     * </p>
     */
    private void configureAAudioPath(@NonNull Profile profile, @NonNull Context context,
                                     @NonNull Path rootfsDir,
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

        // AAudio 直通不需要起任何守护进程，这里只是把驱动名写进注册表；
        // 写不进去的后果与 pulse 那条不同（wine 会沿用旧驱动），文案也分开。
        applyWineAudioDriver(profile, context, AAUDIO_DRIVER,
                R.string.launch_warning_audio_driver);
    }

    /**
     * 把设置页勾选的音色库解析成一组可用的绝对路径。
     * <p>
     * 设置里存的是逗号分隔的文件名，都是 {@code contents/soundfont} 下的文件；这里逐个校验
     * （存在、可读、.sf2、没有跑出该目录）。勾几个就加载几个，勾一个就只加载它。
     * 一个都不可用时不注入，交给 Wine 侧按自己的目录找 —— 音色库缺失不该让整个容器起不来。
     * </p>
     */
    private void resolveSoundfonts(@NonNull Profile profile) {
        // 默认值就是内置音色库，先确保它解压好了：全新安装后直接启动容器时，
        // 它还没被任何一次「内容管理」页面解压过。
        ContentManager.getInstance().ensureBuiltinSoundfont();

        Path directory = profile.getFilesDir()
                .resolve(Constants.Contents)
                .resolve(Constants.Soundfont)
                .normalize();

        List<String> names = profile.getSettingWrapper().getContainerAudioMIDISoundFonts();
        List<Path> paths = resolveSoundfontPaths(directory, names);

        // 勾的那些一个都不在了（被删掉或改了名）：退回内置音色库。
        // 一个音色库都没有时每个通道都拿不到音色、整个 MIDI 就是静音，
        // 那不是设置页里能看出来的状态。
        if (paths.isEmpty() && !names.contains(Constants.BuiltinSoundfont))
            paths = resolveSoundfontPaths(directory,
                    Collections.singletonList(Constants.BuiltinSoundfont));

        if (paths.isEmpty()) {
            Log.w(TAG, "No usable MIDI SoundFont, Wine will look one up in its own directories"
                    + " (configured: " + String.join(",", names) + ")");
            return;
        }
        profile.setSoundfontPaths(paths);
    }

    /**
     * 把一组文件名解析成确实可用的绝对路径，不可用的逐个跳过。
     *
     * @param directory {@code contents/soundfont} 目录
     * @param names     音色库文件名列表
     * @return 可用的绝对路径，按传入顺序
     */
    @NonNull
    private List<Path> resolveSoundfontPaths(@NonNull Path directory, @NonNull List<String> names) {
        List<Path> paths = new ArrayList<>();
        Path realDirectory;

        try {
            realDirectory = directory.toRealPath();
        } catch (IOException e) {
            Log.w(TAG, "SoundFont directory is not available: " + directory, e);
            return paths;
        }

        for (String name : names) {
            String fileName = LEGACY_BUILTIN.equals(name) ? Constants.BuiltinSoundfont : name;
            Path path = directory.resolve(fileName).normalize();

            if (!path.startsWith(directory) || !Files.isRegularFile(path) ||
                    !Files.isReadable(path) ||
                    !fileName.toLowerCase(Locale.ROOT).endsWith(".sf2")) {
                Log.w(TAG, "MIDI SoundFont is not available, skipping: " + fileName);
                continue;
            }

            try {
                Path realPath = path.toRealPath();
                if (!realPath.startsWith(realDirectory)) {
                    Log.w(TAG, "MIDI SoundFont escapes the soundfont directory, skipping: "
                            + fileName);
                    continue;
                }
                paths.add(realPath);
            } catch (IOException e) {
                Log.w(TAG, "Failed to resolve MIDI SoundFont, skipping: " + fileName, e);
            }
        }
        return paths;
    }

    /** 「自动」与旧版本留下的空串都表示不指定驱动，交给 Wine 自己挑。 */
    private static boolean isMidiAuto(@NonNull String driver) {
        return driver.isEmpty() || MIDI_DRIVER_AUTO.equals(driver);
    }

    /**
     * 按 MIDI 后端补齐它的输出通路。只有 {@code pulseaudio} 这一种需要额外动作：起守护进程。
     * {@code opensles} 走 rootfs 里的 libOpenSLES 代理，{@code auto} 由 Wine 侧按
     * opensles → pulseaudio 的顺序自己挑，两种情况这里都不插手。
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

        Log.i(TAG, "MIDI backend is pulseaudio: PulseAudio started for the synth only, "
                + "wine still renders through " + AAUDIO_DRIVER + ".");
    }

    /**
     * 找 {@code wineaaudio.drv}。rootfs 里 wine 有三种落点，按顺序都试：
     * <ul>
     *     <li>{@code usr/lib/wine} —— 系统级安装；</li>
     *     <li>{@code opt/wine/<版本>/lib/wine} —— 内置 wine 与 wfp 包，即
     *         {@code BuiltinManager#getWineDir()}，本工程实际用的就是这一处；</li>
     *     <li>{@code usr/opt/<前缀>/lib/wine} —— 单包自带前缀的发行版布局。</li>
     * </ul>
     * 只用来打日志，找不到不影响启动。
     */
    private Path findAaudioModule(@NonNull Path rootfsDir) {
        Path driver = findAaudioModuleIn(rootfsDir.resolve("usr/lib/wine"));
        if (driver != null)
            return driver;

        driver = findAaudioModuleUnderVersions(rootfsDir.resolve("opt/wine"));
        if (driver != null)
            return driver;

        return findAaudioModuleUnderVersions(rootfsDir.resolve("usr/opt"));
    }

    /**
     * 在「父目录下每个子目录各是一份 wine 安装」的布局里找驱动，例如
     * {@code opt/wine/wine-10.10_x86_64/lib/wine/<arch>-windows/wineaaudio.drv}。
     */
    private Path findAaudioModuleUnderVersions(@NonNull Path parent) {
        if (!Files.isDirectory(parent))
            return null;
        try (DirectoryStream<Path> versions = Files.newDirectoryStream(parent)) {
            for (Path version : versions) {
                Path driver = findAaudioModuleIn(version.resolve("lib/wine"));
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
     * <p>
     * 两条通路失败的后果不一样，给用户的说法也得不一样：pulse 那条失败等于守护进程没了、
     * 容器里没声音；AAudio 那条根本不需要起任何东西，失败只是"驱动名没写进注册表"，
     * 所以各自带自己的文案。
     * </p>
     *
     * @param warningRes 写失败时给用户看的那句话
     */
    private void applyWineAudioDriver(@NonNull Profile profile, @NonNull Context context,
                                      @NonNull String driver, @StringRes int warningRes) {
        try {
            Path userRegistry = profile.getContainer()
                    .getRegistryPath(WineRegExporter.RegType.User);
            if (Files.isRegularFile(userRegistry))
                WineRegistryConfigurator.applyAudioDriver(userRegistry, driver);
        } catch (Exception e) {
            // 写不进去最多是 wine 挑了另一个音频驱动（或者没声音），不该拦住启动。
            Log.e(TAG, "Failed to configure audio driver " + driver + ".", e);
            warn(context.getString(warningRes));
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

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        return 0;
    }

    /**
     * 音频不是启动前提：守护进程起不来只意味着容器里没有声音，用户进去之后还能改音频设置。
     */
    @Override
    public boolean isStartupCritical() {
        return false;
    }

    @Override
    public int stageResId() {
        return R.string.audio;
    }
}
