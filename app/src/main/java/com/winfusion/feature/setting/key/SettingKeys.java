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

    // audio
    ContainerAudio(Container, "Audio"),
    ContainerAudioBackend(ContainerAudio, "Backend",
            v(SettingOptions.AudioBackend.OpenSLES.option())),
    ContainerAudioVolumeGain(ContainerAudio, "VolumeGain", v(0)),
    ContainerAudioBackgroundPlayback(ContainerAudio, "BackgroundPlayback", v(true)),
    ContainerAudioMIDIVolumeGain(ContainerAudio, "MIDIVolumeGain", v(0)),
    ContainerAudioMIDISoundFont(ContainerAudio, "MIDISoundFont", v("wt_210k_G.sf2")),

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
    // 纯动作项，没有值，仅用于标识“GStreamer 工具”这一条设置
    DebugGstTools(Debug, "GstTools"),
    // 纯动作项，没有值，仅用于标识“MIDI 测试”这一条设置
    DebugMidiTest(Debug, "MidiTest"),

    // environment variables
    ContainerEnvVarsList(Container, "EnvVarsList", v(EnvVarPresets.buildDefaultEnvVars())),

    // drives
    ContainerDrives(Container, "Drives", v(Constants.DEFAULT_DRIVES)),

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
    LabelMIDISoundfont(LabelMIDI, "Soundfont"),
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
