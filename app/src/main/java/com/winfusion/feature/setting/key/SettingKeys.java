package com.winfusion.feature.setting.key;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.env.EnvVarPresets;
import com.winfusion.core.wallpaper.WineThemeManager;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.setting.Key;
import com.winfusion.feature.setting.value.ConfigElement;
import com.winfusion.feature.setting.value.ConfigPrimitive;
import com.winfusion.utils.SystemUtils;

// 内置音色库名在 manager 的 Constants 里，而上面已 import 了 launcher 那个同名类
// （BUILTIN_MESA_VERSION 等在用），类型 import 只能二选一，所以按 ContentManager 的既有写法
// 静态导入这一个字段。
import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;

/**
 * 一些设置项键的枚举，以及键对应的默认值。
 */
public enum SettingKeys implements Key {

    // container root
    Container("Container"),

    // general
    ContainerInfo(Container, "Info"),
    ContainerInfoName(ContainerInfo, "Name"),
    ContainerInfoRegion(ContainerInfo, "Region", v(SystemUtils.getRegion())),
    ContainerInfoCreatedTime(ContainerInfo, "CreatedTime"),
    ContainerInfoWineVersionAtCreation(ContainerInfo, "WineVersionAtCreation"),
    ContainerInfoUUID(ContainerInfo, "UUID"),

    // display
    ContainerDisplay(Container, "Display"),
    ContainerDisplayResolution(ContainerDisplay, "Resolution", v("1280x720")),
    ContainerDisplayRefreshRate(ContainerDisplay, "RefreshRate", v(120)),
    ContainerDisplayOrientation(ContainerDisplay, "Orientation",
            v(SettingOptions.DisplayOrientation.Landscape.option())),
    ContainerDisplayScalingMode(ContainerDisplay, "ScalingMode",
            v(SettingOptions.DisplayScalingMode.Fit.option())),
    ContainerDisplayRendererBackend(ContainerDisplay, "RendererBackend",
            v(SettingOptions.DisplayRendererBackend.OpenGLESRenderer.option())),
    // 运行容器时是否让屏幕常亮（给窗口加 FLAG_KEEP_SCREEN_ON）。
    // 默认打开：容器里大多是在看画面而长时间不触屏，等系统按熄屏超时黑屏很反直觉；
    // 不想要的用户在设置页关掉即可。
    ContainerDisplayKeepScreenOn(ContainerDisplay, "KeepScreenOn", v(true)),

    // open
    ContainerOpen(Container, "Open"), // group
    // 容器里点开的链接（winebrowser -> rootfs 的 usr/bin/open -> 共享内存 -> OpenDriver）
    // 要不要交给安卓浏览器打开。默认打开：容器里本来就没有浏览器，关掉等于把这个功能禁用；
    // 不想要「点个链接就跳出 App」的用户在设置页关掉即可，关掉后只记日志。
    ContainerOpenUseAndroidBrowser(ContainerOpen, "UseAndroidBrowser", v(true)),

    // audio
    ContainerAudio(Container, "Audio"),
    ContainerAudioBackend(ContainerAudio, "Backend",
            v(SettingOptions.AudioBackend.OpenSLES.option())),
    // 音量百分比：0 = 静音，100 = 满。非 MIDI 那个作用于 PulseAudio 的 sink。
    ContainerAudioVolumeGain(ContainerAudio, "VolumeGain", v(100)),
    ContainerAudioBackgroundPlayback(ContainerAudio, "BackgroundPlayback", v(true)),
    // MIDI 音量百分比：0 = 静音，100 = 满（synth.gain = 1.00，与 MIDI 测试页的 100 一致）
    ContainerAudioMIDIVolumeGain(ContainerAudio, "MIDIVolumeGain", v(100)),
    // 默认选中内置音色库（ContentManager 会把它装进 contents/soundfont）。
    // 这里得有默认值：音色库装在 <filesDir>/contents/soundfont，而容器 HOME 是
    // <filesDir>/rootfs/home/tux —— 不在同一棵树里，Wine 侧靠 $HOME 自动查找够不到它。
    // 写的是常量而不是字面量，用户也可以在设置页换成品库里的任何一个。
    // 值可以是逗号分隔的<b>一组</b>文件名：设置页勾中的那几个就是加载的那几个，
    // 只勾一个就是只加载它（Gem/GS 这类变体补充包要一起加载时，两个都勾上）。
    ContainerAudioMIDISoundFont(ContainerAudio, "MIDISoundFont", v(BuiltinSoundfont)),
    // 空 = 不注入 WINE_MIDI_AUDIO_DRIVER，由 Wine 侧按内置候选链自己挑音频驱动
    ContainerAudioMIDIDriver(ContainerAudio, "MIDIDriver", v("")),

    // graphics
    ContainerGraphics(Container, "Graphics"),
    ContainerGraphicsDriver(ContainerGraphics, "Driver"),
    ContainerGraphicsDriverVulkan(ContainerGraphicsDriver, "Vulkan", v(Constants.BUILTIN_MESA_VERSION)),
    ContainerGraphicsDriverOpenGL(ContainerGraphicsDriver, "OpenGL", v(Constants.BUILTIN_MESA_VERSION)),
    ContainerGraphicsDirectXWrapper(ContainerGraphics, "DirectXWrapper"),
    ContainerGraphicsDirectXWrapper8_11(ContainerGraphicsDirectXWrapper, "8_11", v(Constants.BUILTIN_DXVK_VERSION)),
    ContainerGraphicsDirectXWrapper12(ContainerGraphicsDirectXWrapper, "12", v(Constants.BUILTIN_VKD3D_VERSION)),

    // wine
    ContainerWine(Container, "Wine"), // group
    ContainerWineVersion(ContainerWine, "Version", v(Constants.BUILTIN_WINE_VERSION)),

    // box64
    ContainerBox64(Container, "Box64"), // group
    ContainerBox64Version(ContainerBox64, "Version", v(Constants.BUILTIN_BOX64_VERSION)),
    ContainerBox64Preset(ContainerBox64, "Preset", v("compatibility")),
    ContainerBox64RunControlFile(ContainerBox64, "RunControlFile", v("builtin")),

    // fex (arm64ec)
    ContainerFEX(Container, "FEX"), // group
    ContainerFEXVersion(ContainerFEX, "Version", v(Constants.BUILTIN_FEX_VERSION)),
    ContainerFEXPreset(ContainerFEX, "Preset", v("compatibility")),
    ContainerFEXHodll(ContainerFEX, "Hodll", v("0")),

    // debug (global)
    Debug("Debug"),
    DebugWineChannels(Debug, "WineChannels", v("")),
    DebugBox64Log(Debug, "Box64Log", v("0")),
    // 默认开启：容器日志写文件本来就是重构前的行为，改成默认关会让"日志里什么都没有"
    // 与"没写文件"两件事叠在一起，用户无从判断。不想要的人在调试设置里关掉即可。
    DebugWriteLogFile(Debug, "WriteLogFile", v(true)),
    DebugWinebootLog(Debug, "WinebootLog", v(false)),
    // 纯动作项，没有值，仅用于标识“重装 Rootfs”这一条设置
    DebugReinstallRootfs(Debug, "ReinstallRootfs"),
    // 纯动作项，没有值，仅用于标识“重装 wine”这一条设置
    DebugReinstallWine(Debug, "ReinstallWine"),
    // 纯动作项，没有值，仅用于标识“GStreamer 工具”这一条设置
    DebugGstTools(Debug, "GstTools"),
    // 纯动作项，没有值，仅用于标识“MIDI 测试”这一条设置
    DebugMidiTest(Debug, "MidiTest"),

    // environment variables
    ContainerEnvVarsList(Container, "EnvVarsList", v(EnvVarPresets.buildDefaultEnvVars())),

    // drives
    ContainerDrives(Container, "Drives", v(Constants.DEFAULT_DRIVES)),

    // wine libraries
    ContainerWinComponents(Container, "WinComponents", v(Constants.DEFAULT_WIN_COMPONENTS)),

    // desktop wallpaper
    ContainerWallpaper(Container, "Wallpaper", v(WineThemeManager.DEFAULT_DESKTOP_THEME)),

    // installed
    ContainerInstalled(Container, "Installed"),
    ContainerInstalledWine(ContainerInstalled, "Wine"),
    ContainerInstalledDirectXWrapper8_11(ContainerInstalled, "DirectXWrapper8_11"),
    ContainerInstalledDirectXWrapper12(ContainerInstalled, "DirectXWrapper12"),

    // shortcut
    Shortcut("Shortcut"),
    ShortcutInfo(Shortcut, "Info"),
    ShortcutInfoName(ShortcutInfo, "Name"),
    ShortcutInfoExecArgs(ShortcutInfo, "ExecArgs"),
    ShortcutInfoCreatedTime(ShortcutInfo, "CreatedTime"),
    ShortcutInfoUUID(ShortcutInfo, "UUID"),
    ShortcutInfoTarget(ShortcutInfo, "Target"),
    ShortcutInfoLnkName(ShortcutInfo, "LnkName"),

    // label
    Label("Label"),
    LabelMIDI(Label, "MIDI"),
    // 纯动作项：打开「要加载哪些音色库」的多选对话框（本身没有值，
    // 勾选结果写在 ContainerAudioMIDISoundFont 上）。
    // 音色库文件的导入/删除不在这里 —— 那是全局的事，入口在设置主页的「MIDI 音色库管理」。
    LabelMIDISoundfontList(LabelMIDI, "SoundfontList"),
    LabelVulkan(Label, "Vulkan"),
    LabelVulkanChoose(LabelVulkan, "Choose"),
    LabelVulkanConfig(LabelVulkan, "Config"),
    LabelOpenGL(Label, "OpenGL"),
    LabelOpenGLChoose(LabelOpenGL, "Choose"),
    LabelOpenGLConfig(LabelOpenGL, "Config"),
    LabelDirectXWrapper(Label, "DirectXWrapper"),
    LabelDirectXWrapper8_11(LabelDirectXWrapper, "8_11"),
    LabelDirectXWrapper8_11Choose(LabelDirectXWrapper8_11, "Choose"),
    LabelDirectXWrapper12(LabelDirectXWrapper, "12"),
    LabelDirectXWrapper12Choose(LabelDirectXWrapper12, "Choose"),
    LabelWine(Label, "Wine"),
    LabelWineChoose(LabelWine, "Choose"),
    LabelBox64(Label, "Box64"),
    LabelBox64Choose(LabelBox64, "Choose"),
    LabelBox64ManagePresets(LabelBox64, "ManagePresets"),
    LabelFEX(Label, "FEX"),
    LabelFEXChoose(LabelFEX, "Choose"),
    LabelFEXManagePresets(LabelFEX, "ManagePresets"),
    LabelEnvVars(Label, "EnvVars"),
    LabelDrives(Label, "Drives"),
    // 纯动作项：打开「Wine 函数库」页（选择结果写在 ContainerWinComponents 上）
    LabelWinComponents(Label, "WinComponents"),
    LabelWallpaper(Label, "Wallpaper");

    private final String key;
    private final ConfigElement defaultValue;

    SettingKeys(@NonNull String key, @Nullable ConfigElement defaultValue) {
        this.key = key;
        this.defaultValue = defaultValue;
    }

    SettingKeys(@NonNull String key) {
        this(key, null);
    }

    SettingKeys(@NonNull Key parent, @NonNull String selfKey) {
        this(parent, selfKey, null);
    }

    SettingKeys(@NonNull Key parent, @NonNull String selfKey, @Nullable ConfigElement defaultValue) {
        this(parent.key() + "/" + selfKey, defaultValue);
    }

    @NonNull
    @Override
    public String key() {
        return key;
    }

    @Nullable
    public ConfigElement getDefaultValue() {
        return defaultValue;
    }

    @NonNull
    private static ConfigElement v(int value) {
        return new ConfigPrimitive(value);
    }

    @NonNull
    private static ConfigElement v(float value) {
        return new ConfigPrimitive(value);
    }

    @NonNull
    private static ConfigElement v(boolean value) {
        return new ConfigPrimitive(value);
    }

    @NonNull
    private static ConfigElement v(String value) {
        return new ConfigPrimitive(value);
    }
}
