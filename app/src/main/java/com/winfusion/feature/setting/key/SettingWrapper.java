package com.winfusion.feature.setting.key;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.env.EnvVarPresets;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.env.WinComponentsSelection;
import com.winfusion.core.net.WfNicIdentity;
import com.winfusion.core.net.WfNicPreset;
import com.winfusion.core.time.VirtualClock;
// 驱动类型推导要用到 wrapper / adrenotools 的标记常量
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.Key;
import com.winfusion.feature.setting.value.ConfigElement;
import com.winfusion.feature.setting.value.ConfigPrimitive;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// 内置音色库名在 manager 的 Constants 里；本文件不涉及另一个同名的 Constants，
// 但保持与 SettingKeys 一致的静态导入写法，避免以后加 import 时踩到同名类。
import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;

/**
 * 设置项包装类，用于为设置项提供方便的获取和设定方法并隐藏 {@link Config} 的使用细节。
 * 使用这个类的前提是设置项类型以及值是该类和 {@link SettingKeys} 约定的类型与值。
 */
public class SettingWrapper {

    private final Config config;

    public SettingWrapper(@NonNull Config config) {
        this.config = config;
    }

    /**
     * 获取容器的名称。
     * 关联 {@link SettingKeys#ContainerInfoName}
     *
     * @return 容器的名称
     */
    @NonNull
    public String getContainerInfoName() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInfoName);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器的名称。
     * 关联 {@link SettingKeys#ContainerInfoName}
     *
     * @param name 容器的名称
     */
    public void setContainerInfoName(@NonNull String name) {
        setForGlobalCertain(SettingKeys.ContainerInfoName, new ConfigPrimitive(name));
    }

    /**
     * 获取容器的区域。
     * 关联 {@link SettingKeys#ContainerInfoRegion}
     *
     * @return 容器的区域
     */
    @NonNull
    public String getContainerInfoRegion() {
        return getFromLocalPriority(SettingKeys.ContainerInfoRegion).getAsString();
    }

    /**
     * 设定容器的区域。
     * 关联 {@link SettingKeys#ContainerInfoRegion}
     *
     * @param region 容器的区域
     */
    public void setContainerInfoRegion(@NonNull String region) {
        setForLocalPriority(SettingKeys.ContainerInfoRegion, new ConfigPrimitive(region));
    }

    /**
     * 获取容器的创建时间。
     * 关联 {@link SettingKeys#ContainerInfoCreatedTime}
     *
     * @return 容器的创建时间
     */
    @NonNull
    public String getContainerInfoCreatedTime() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInfoCreatedTime);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器的创建时间。
     * 关联 {@link SettingKeys#ContainerInfoCreatedTime}
     *
     * @param time 容器的创建时间
     */
    public void setContainerInfoCreatedTime(@NonNull String time) {
        setForGlobalCertain(SettingKeys.ContainerInfoCreatedTime, new ConfigPrimitive(time));
    }

    /**
     * 获取容器在首次启动时使用的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerInfoWineVersionAtCreation}
     *
     * @return Wine 版本
     */
    @NonNull
    public String getContainerInfoWineVersionAtCreation() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInfoWineVersionAtCreation);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器首次启动时的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerInfoWineVersionAtCreation}
     *
     * @param version 首次启动时的 Wine 版本
     */
    public void setContainerInfoWineVersionAtCreation(@NonNull String version) {
        setForGlobalCertain(SettingKeys.ContainerInfoWineVersionAtCreation,
                new ConfigPrimitive(version));
    }

    /**
     * 获取容器的唯一标识符。
     * 关联 {@link SettingKeys#ContainerInfoUUID}
     *
     * @return 容器的唯一标识符
     */
    @NonNull
    public String getContainerInfoUUID() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInfoUUID);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器的唯一标识符。
     * 关联 {@link SettingKeys#ContainerInfoUUID}
     *
     * @param uuid 唯一标识符
     */
    public void setContainerInfoUUID(@NonNull String uuid) {
        setForGlobalCertain(SettingKeys.ContainerInfoUUID, new ConfigPrimitive(uuid));
    }

    /**
     * 获取容器的显示分辨率。
     * 关联 {@link SettingKeys#ContainerDisplayResolution}
     *
     * @return 容器的显示分辨率
     */
    @NonNull
    public String getContainerDisplayResolution() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayResolution).getAsString();
    }

    /**
     * 设定容器的显示分辨率。
     * 关联 {@link SettingKeys#ContainerDisplayResolution}
     *
     * @param resolution 容器的显示分辨率
     */
    public void setContainerDisplayResolution(@NonNull String resolution) {
        setForLocalPriority(SettingKeys.ContainerDisplayResolution, new ConfigPrimitive(resolution));
    }

    /**
     * 获取容器的显示刷新率。
     * 关联 {@link SettingKeys#ContainerDisplayRefreshRate}
     *
     * @return 容器的显示刷新率
     */
    public int getContainerDisplayRefreshRate() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayRefreshRate).getAsInt();
    }

    /**
     * 设定容器的显示刷新率。
     * 关联 {@link SettingKeys#ContainerDisplayRefreshRate}
     *
     * @param rate 容器的显示刷新率
     */
    public void setContainerDisplayRefreshRate(int rate) {
        setForLocalPriority(SettingKeys.ContainerDisplayRefreshRate, new ConfigPrimitive(rate));
    }

    /**
     * 获取容器的显示方向。
     * 关联 {@link SettingKeys#ContainerDisplayOrientation}
     *
     * @return 容器的显示方向
     */
    @NonNull
    public SettingOptions.DisplayOrientation getContainerDisplayOrientation() {
        return SettingOptions.DisplayOrientation.from(
                getFromLocalPriority(SettingKeys.ContainerDisplayOrientation).getAsString());
    }

    /**
     * 虚拟显示器实际输出的分辨率（已按屏幕方向交换宽高）。
     *
     * <p>设置里的分辨率是「横屏下的宽高」，竖屏容器要把它转 90 度：输出宽用设置里的高、
     * 输出高用设置里的宽。合成器输出、Wine 的虚拟桌面、壁纸出图三处必须用同一个值，
     * 否则画面比例和 Windows 桌面尺寸对不上。</p>
     *
     * @return 形如 {@code 1280x720} 的分辨率字符串
     */
    @NonNull
    public String getContainerOutputResolution() {
        String configured = getContainerDisplayResolution();
        String[] parts = configured.trim().toLowerCase(Locale.ENGLISH).split("x");
        int width;
        int height;
        try {
            width = Integer.parseInt(parts[0].trim());
            height = Integer.parseInt(parts[1].trim());
        } catch (RuntimeException e) {
            /* 配置写坏时不要把异常抛到启动链上：原样返回，交给调用方按自己的方式兜底。 */
            return configured;
        }
        if (getContainerDisplayOrientation() == SettingOptions.DisplayOrientation.Portrait)
            return height + "x" + width;
        return width + "x" + height;
    }

    /**
     * 设定容器的显示方向。
     * 关联 {@link SettingKeys#ContainerDisplayOrientation}
     *
     * @param orientation 容器的显示方向
     */
    public void setContainerDisplayOrientation(@NonNull SettingOptions.DisplayOrientation orientation) {
        setForLocalPriority(SettingKeys.ContainerDisplayOrientation,
                new ConfigPrimitive(orientation.option()));
    }

    /**
     * 获取容器的显示缩放模式。
     * 关联 {@link SettingKeys#ContainerDisplayScalingMode}
     *
     * @return 容器的显示缩放模式
     */
    @NonNull
    public SettingOptions.DisplayScalingMode getContainerDisplayScalingMode() {
        return SettingOptions.DisplayScalingMode.from(
                getFromLocalPriority(SettingKeys.ContainerDisplayScalingMode).getAsString());
    }

    public void setContainerDisplayScalingMode(@NonNull SettingOptions.DisplayScalingMode mode) {
        setForLocalPriority(SettingKeys.ContainerDisplayScalingMode,
                new ConfigPrimitive(mode.option()));
    }

    /**
     * 获取容器的渲染后端。
     * 关联 {@link SettingKeys#ContainerDisplayRendererBackend}
     *
     * @return 容器的渲染后端
     */
    @NonNull
    public SettingOptions.DisplayRendererBackend getContainerDisplayRendererBackend() {
        return SettingOptions.DisplayRendererBackend.from(
                getFromLocalPriority(SettingKeys.ContainerDisplayRendererBackend).getAsString());
    }

    /**
     * 设定容器的渲染后端。
     * 关联 {@link SettingKeys#ContainerDisplayRendererBackend}
     *
     * @param backend 容器的渲染后端
     */
    public void setContainerDisplayRendererBackend(@NonNull SettingOptions.DisplayRendererBackend backend) {
        setForLocalPriority(SettingKeys.ContainerDisplayRendererBackend,
                new ConfigPrimitive(backend.option()));
    }

    /**
     * 获取容器运行时是否让屏幕常亮。
     * 关联 {@link SettingKeys#ContainerDisplayKeepScreenOn}
     *
     * @return 是否让屏幕常亮
     */
    public boolean getContainerDisplayKeepScreenOn() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayKeepScreenOn).getAsBool();
    }

    /**
     * 设定容器运行时是否让屏幕常亮。
     * 关联 {@link SettingKeys#ContainerDisplayKeepScreenOn}
     *
     * @param keepScreenOn 是否让屏幕常亮
     */
    public void setContainerDisplayKeepScreenOn(boolean keepScreenOn) {
        setForLocalPriority(SettingKeys.ContainerDisplayKeepScreenOn,
                new ConfigPrimitive(keepScreenOn));
    }

    /**
     * 获取容器运行时是否显示安卓侧 HUD（帧率 + 图形 API）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHud}
     *
     * @return 是否显示
     */
    public boolean getContainerDisplayAndroidHud() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayAndroidHud).getAsBool();
    }

    /**
     * 设定容器运行时是否显示安卓侧 HUD。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHud}
     *
     * @param enabled 是否显示
     */
    public void setContainerDisplayAndroidHud(boolean enabled) {
        setForLocalPriority(SettingKeys.ContainerDisplayAndroidHud,
                new ConfigPrimitive(enabled));
    }

    /**
     * 获取容器是否通过 mangohud 包装器启动 wine。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudWrapper}
     *
     * @return 是否使用包装器
     */
    public boolean getContainerDisplayMangohudWrapper() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayMangohudWrapper).getAsBool();
    }

    /**
     * 设定容器是否通过 mangohud 包装器启动 wine。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudWrapper}
     *
     * @param enabled 是否使用包装器
     */
    public void setContainerDisplayMangohudWrapper(boolean enabled) {
        setForLocalPriority(SettingKeys.ContainerDisplayMangohudWrapper,
                new ConfigPrimitive(enabled));
    }

    /**
     * 获取是否显示 MangoHud 自己的 HUD。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudHud}
     *
     * @return 是否显示
     */
    public boolean getContainerDisplayMangohudHud() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayMangohudHud).getAsBool();
    }

    /**
     * 设定是否显示 MangoHud 自己的 HUD。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudHud}
     *
     * @param enabled 是否显示
     */
    public void setContainerDisplayMangohudHud(boolean enabled) {
        setForLocalPriority(SettingKeys.ContainerDisplayMangohudHud,
                new ConfigPrimitive(enabled));
    }

    /**
     * 获取 MangoHud 自己的 HUD 配置串（逗号分隔的 MANGOHUD_CONFIG）。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudConfig}
     *
     * @return 配置串；空串时调用方回退到默认配置
     */
    @NonNull
    public String getContainerDisplayMangohudConfig() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayMangohudConfig).getAsString();
    }

    /**
     * 设定 MangoHud 自己的 HUD 配置串。
     * 关联 {@link SettingKeys#ContainerDisplayMangohudConfig}
     *
     * @param config 逗号分隔的配置串
     */
    public void setContainerDisplayMangohudConfig(@NonNull String config) {
        setForLocalPriority(SettingKeys.ContainerDisplayMangohudConfig,
                new ConfigPrimitive(config));
    }

    /**
     * 获取安卓侧 HUD 要显示哪些项（逗号分隔的名字列表）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudItems}
     *
     * @return 如 {@code "cpu,gpu,ram,fps,api"}；空串或没有合法项时调用方按「全显示」处理
     */
    @NonNull
    public String getContainerDisplayAndroidHudItems() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayAndroidHudItems).getAsString();
    }

    /**
     * 设定安卓侧 HUD 要显示哪些项。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudItems}
     *
     * @param items 逗号分隔的名字列表
     */
    public void setContainerDisplayAndroidHudItems(@NonNull String items) {
        setForLocalPriority(SettingKeys.ContainerDisplayAndroidHudItems,
                new ConfigPrimitive(items));
    }

    /**
     * 获取安卓 HUD 的布局样式（"vertical" / "horizontal"）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudStyle}
     *
     * @return 样式名；未知值一律按竖式处理
     */
    @NonNull
    public String getContainerDisplayAndroidHudStyle() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayAndroidHudStyle).getAsString();
    }

    /**
     * 设定安卓 HUD 的布局样式。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudStyle}
     *
     * @param style "vertical" 或 "horizontal"
     */
    public void setContainerDisplayAndroidHudStyle(@NonNull String style) {
        setForLocalPriority(SettingKeys.ContainerDisplayAndroidHudStyle,
                new ConfigPrimitive(style));
    }

    /**
     * 获取安卓 HUD 背景不透明度（0~100）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudBgAlpha}
     */
    public int getContainerDisplayAndroidHudBgAlpha() {
        return getFromLocalPriority(SettingKeys.ContainerDisplayAndroidHudBgAlpha).getAsInt();
    }

    /**
     * 设定安卓 HUD 背景不透明度（0~100）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudBgAlpha}
     */
    public void setContainerDisplayAndroidHudBgAlpha(int alpha) {
        setForLocalPriority(SettingKeys.ContainerDisplayAndroidHudBgAlpha,
                new ConfigPrimitive(alpha));
    }

    /**
     * 获取安卓 HUD 某项文字的颜色（#RRGGBB）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudLabelCpuColor} 等
     */
    @NonNull
    public String getContainerDisplayAndroidHudColor(@NonNull SettingKeys key) {
        return getFromLocalPriority(key).getAsString();
    }

    /**
     * 设定安卓 HUD 某项文字的颜色（#RRGGBB）。
     * 关联 {@link SettingKeys#ContainerDisplayAndroidHudLabelCpuColor} 等
     */
    public void setContainerDisplayAndroidHudColor(@NonNull SettingKeys key, @NonNull String color) {
        setForLocalPriority(key, new ConfigPrimitive(color));
    }

    /**
     * 获取网卡伪装的总开关。
     * 关联 {@link SettingKeys#ContainerNetworkSpoof}
     *
     * @return 是否伪装
     */
    public boolean getContainerNetworkSpoof() {
        return getFromLocalPriority(SettingKeys.ContainerNetworkSpoof).getAsBool();
    }

    /**
     * 获取伪装成哪块网卡。
     * 关联 {@link SettingKeys#ContainerNetworkPreset}
     *
     * @return 型号；配置里存的值认不出来时退回默认型号
     */
    @NonNull
    public WfNicPreset getContainerNetworkPreset() {
        return WfNicPreset.from(
                getFromLocalPriority(SettingKeys.ContainerNetworkPreset).getAsString());
    }

    /**
     * 获取伪装用的 MAC 文本。
     * 关联 {@link SettingKeys#ContainerNetworkMac}
     *
     * <p>不做校验：空串、少写几位、写错字符都由 {@link WfNicIdentity#of} 兜底成默认值，
     * 免得用户手滑一次就整个网络起不来。</p>
     *
     * @return MAC 文本
     */
    @NonNull
    public String getContainerNetworkMac() {
        return getFromLocalPriority(SettingKeys.ContainerNetworkMac).getAsString();
    }

    /**
     * 获取容器里的服务档位。
     * 关联 {@link SettingKeys#ContainerServicesLevel}
     *
     * <p>认不出来的取值（空串、老配置、手改坏了）都落到 {@link SettingOptions.ServicesLevel#Normal}：
     * 服务表不是能试错的地方，宁可不改也不要按别人的档位把服务关掉。</p>
     *
     * @return 服务档位
     */
    @NonNull
    public SettingOptions.ServicesLevel getContainerServicesLevel() {
        return SettingOptions.ServicesLevel.from(
                getFromLocalPriority(SettingKeys.ContainerServicesLevel).getAsString());
    }

    /**
     * 获取容器的 Wine 同步方式。
     * 关联 {@link SettingKeys#ContainerWineSync}
     *
     * <p>取值优先级：设置项存过的值 → 老容器环境变量里残留的 WINEESYNC / WINENTSYNC →
     * 默认 {@link SettingOptions.WineSync#Esync}。老容器环境变量里写了 0 视为显式关闭，
     * 对应 wineserver；保存设置页时由 {@link #pruneWineSyncEnvVars()} 清掉这两行。</p>
     *
     * @return Wine 同步方式
     */
    @NonNull
    public SettingOptions.WineSync getContainerWineSync() {
        if (hasStored(SettingKeys.ContainerWineSync))
            return SettingOptions.WineSync.from(
                    getFromLocalPriority(SettingKeys.ContainerWineSync).getAsString());
        EnvVars envVars = new EnvVars(
                getFromLocalPriority(SettingKeys.ContainerEnvVarsList).getAsString());
        String ntsync = envVars.get(EnvVarPresets.WINENTSYNC).trim();
        if (!ntsync.isEmpty() && !"0".equals(ntsync))
            return SettingOptions.WineSync.Ntsync;
        String esync = envVars.get(EnvVarPresets.WINEESYNC).trim();
        if (!esync.isEmpty() && !"0".equals(esync))
            return SettingOptions.WineSync.Esync;
        if (envVars.has(EnvVarPresets.WINEESYNC) || envVars.has(EnvVarPresets.WINENTSYNC))
            return SettingOptions.WineSync.Wineserver;
        return SettingOptions.WineSync.DEFAULT;
    }

    /**
     * 获取容器运行时是否允许手柄震动。
     * 关联 {@link SettingKeys#ContainerInputRumble}
     *
     * @return 是否允许震动
     */
    public boolean getContainerInputRumble() {
        return getFromLocalPriority(SettingKeys.ContainerInputRumble).getAsBool();
    }

    /**
     * 设定容器运行时是否允许手柄震动。
     * 关联 {@link SettingKeys#ContainerInputRumble}
     *
     * @param rumble 是否允许震动
     */
    public void setContainerInputRumble(boolean rumble) {
        setForLocalPriority(SettingKeys.ContainerInputRumble, new ConfigPrimitive(rumble));
    }

    /**
     * 获取手柄走哪条 Windows API 通道。
     * 关联 {@link SettingKeys#ContainerInputGamepadApi}
     *
     * <p>取值优先级：设置项存过的值 → 老容器环境变量里的那一行 → 默认 {@code both}。
     * 中间那一档是给升级前只能改环境变量的容器留的兜底：它们的手柄行为不会因为这次改动
     * 而变化。设置项一旦被改过就以设置项为准，那一行会在设置页保存时被删掉
     * （见 {@link #pruneGamepadApiEnvVar()}）。</p>
     *
     * @return 手柄 API 通道
     */
    @NonNull
    public SettingOptions.GamepadApi getContainerInputGamepadApi() {
        // 不能用 getFromLocalPriority：「键有默认值」和「用户存过这个键」在那里分不出来，
        // 而这两种情况要走不同的路（前者要去翻老容器的环境变量行）。
        if (hasStored(SettingKeys.ContainerInputGamepadApi))
            return SettingOptions.GamepadApi.from(
                    getFromLocalPriority(SettingKeys.ContainerInputGamepadApi).getAsString());

        // 老容器：这个变量以前只能写在环境变量行里，值可能不是默认的 both。
        // 这里读的是存下来的原始那一份，不走 getContainerEnvVars() 之外的处理。
        EnvVars envVars = new EnvVars(
                getFromLocalPriority(SettingKeys.ContainerEnvVarsList).getAsString());
        return SettingOptions.GamepadApi.from(envVars.get(EnvVarPresets.GAMEPAD_API));
    }

    /**
     * 把升级前留在环境变量里的 {@code WINFUSION_GAMEPAD_API} 行删掉。
     *
     * <p>删除的前提是<b>设置项已经存过值</b>：没存过时那一行还是唯一的一份值
     * （{@link #getContainerInputGamepadApi()} 会去读它兜底），删掉等于把用户的选择悄悄
     * 改回默认值。所以它挂在设置页保存的时候跑，而不是无脑清理。</p>
     *
     * <p>幂等：列表里没有这一行就什么都不做 —— 也就不重写列表，不会把原来
     * {@code "A=B C=D"} 的写法无谓地转成 JSON。</p>
     */
    public void pruneGamepadApiEnvVar() {
        if (!hasStored(SettingKeys.ContainerInputGamepadApi))
            return;
        String stored = getFromLocalPriority(SettingKeys.ContainerEnvVarsList).getAsString();
        EnvVars envVars = new EnvVars(stored);
        if (!envVars.has(EnvVarPresets.GAMEPAD_API))
            return;
        envVars.remove(EnvVarPresets.GAMEPAD_API);
        setContainerEnvVars(envVars.toString());
    }

    /**
     * 把升级前留在环境变量里的 WINEESYNC / WINENTSYNC 两行删掉。
     *
     * <p>删除的前提是同步方式设置项已经存过值：没存过时那两行还是唯一的一份值
     * （{@link #getContainerWineSync()} 会去读它兜底），删掉会悄悄改掉用户原来的同步方式。
     * 启动时 LaunchPlan 会按设置项覆盖这两个变量，这里只是清理设置页里的残留行。</p>
     */
    public void pruneWineSyncEnvVars() {
        if (!hasStored(SettingKeys.ContainerWineSync))
            return;
        String stored = getFromLocalPriority(SettingKeys.ContainerEnvVarsList).getAsString();
        EnvVars envVars = new EnvVars(stored);
        if (!envVars.has(EnvVarPresets.WINEESYNC)
                && !envVars.has(EnvVarPresets.WINENTSYNC))
            return;
        envVars.remove(EnvVarPresets.WINEESYNC);
        envVars.remove(EnvVarPresets.WINENTSYNC);
        setContainerEnvVars(envVars.toString());
    }

    /**
     * 判断某个键是否真的被存过（本地或全局），而不是只拿到了默认值。
     *
     * @param key 设置项键
     * @return 存过返回 true
     */
    private boolean hasStored(@NonNull SettingKeys key) {
        return config.getLocal().has(key.key()) || config.getGlobal().has(key.key());
    }

    /**
     * 获取是否启用摇杆满量程校准（把推不到底的手柄拉伸到满量程）。
     * 关联 {@link SettingKeys#ContainerInputStickCalibration}
     *
     * @return 是否启用满量程校准
     */
    public boolean getContainerInputStickCalibration() {
        return getFromLocalPriority(SettingKeys.ContainerInputStickCalibration).getAsBool();
    }

    /**
     * 设定是否启用摇杆满量程校准。
     * 关联 {@link SettingKeys#ContainerInputStickCalibration}
     *
     * @param calibration 是否启用
     */
    public void setContainerInputStickCalibration(boolean calibration) {
        setForLocalPriority(SettingKeys.ContainerInputStickCalibration,
                new ConfigPrimitive(calibration));
    }

    /**
     * 获取满量程校准学到的最大量程（1.0 表示无需拉伸）。
     * 关联 {@link SettingKeys#ContainerInputStickRange}
     *
     * @return 观测到的最大量程，恒在 {@code (0, 1]} 内
     */
    public float getContainerInputStickRange() {
        ConfigElement element = getFromLocalPriority(SettingKeys.ContainerInputStickRange);
        /* 存的是整数百分比。旧配置里若留着 0~1 的小数形态（这个键最早确实这么存过），
         * 也按它读，免得一份老 profile 把容器启动卡在类型异常上。 */
        int percent = element instanceof ConfigPrimitive primitive && primitive.isFloat()
                ? Math.round(primitive.getAsFloat())
                : element.getAsInt();
        if (percent <= 0 || percent > 100)
            return 1f;
        return percent / 100f;
    }

    /**
     * 记录满量程校准学到的最大量程。
     * 关联 {@link SettingKeys#ContainerInputStickRange}
     *
     * @param range 观测到的最大量程（1.0 = 满量程），超出 {@code (0, 1]} 的值按 1.0 存
     */
    public void setContainerInputStickRange(float range) {
        if (!(range > 0f) || range > 1f)
            range = 1f;
        setForLocalPriority(SettingKeys.ContainerInputStickRange,
                new ConfigPrimitive(Math.round(range * 100f)));
    }

    /**
     * 把满量程校准清回"无需拉伸"。
     *
     * <p>换手柄、或校准在摇杆没推满的时候学了个偏小的值之后用。注意它只清数值，
     * 不关开关：想把校准彻底停掉，用户自己关上面那个开关。
     * </p>
     */
    public void resetContainerInputStickCalibration() {
        setContainerInputStickRange(1f);
    }

    /**
     * 获取容器的音频后端。
     * 关联 {@link SettingKeys#ContainerAudioBackend}
     *
     * @return 容器的音频后端
     */
    @NonNull
    public SettingOptions.AudioBackend getContainerAudioBackend() {
        return SettingOptions.AudioBackend.from(
                getFromLocalPriority(SettingKeys.ContainerAudioBackend).getAsString());
    }

    /**
     * 设定容器的音频后端。
     * 关联 {@link SettingKeys#ContainerAudioBackend}
     *
     * @param backend 容器的音频后端
     */
    public void setContainerAudioBackend(@NonNull SettingOptions.AudioBackend backend) {
        setForLocalPriority(SettingKeys.ContainerAudioBackend,
                new ConfigPrimitive(backend.option()));
    }

    /**
     * 获取容器的音频通路（pulse 守护进程 / 直连 AAudio）。
     * 关联 {@link SettingKeys#ContainerAudioPath}
     *
     * @return 容器的音频通路
     */
    @NonNull
    public SettingOptions.AudioPath getContainerAudioPath() {
        return SettingOptions.AudioPath.from(
                getFromLocalPriority(SettingKeys.ContainerAudioPath).getAsString());
    }

    /**
     * 设定容器的音频通路。
     * 关联 {@link SettingKeys#ContainerAudioPath}
     *
     * @param path 容器的音频通路
     */
    public void setContainerAudioPath(@NonNull SettingOptions.AudioPath path) {
        setForLocalPriority(SettingKeys.ContainerAudioPath,
                new ConfigPrimitive(path.option()));
    }

    /**
     * 获取容器的音量增益。
     * 关联 {@link SettingKeys#ContainerAudioVolumeGain}
     *
     * @return 容器的音量增益
     */
    public int getContainerAudioVolumeGain() {
        return getFromLocalPriority(SettingKeys.ContainerAudioVolumeGain).getAsInt();
    }

    /**
     * 设定容器的音量增益。
     * 关联 {@link SettingKeys#ContainerAudioVolumeGain}
     *
     * @param gain 容器的音量增益
     */
    public void setContainerAudioVolumeGain(int gain) {
        setForLocalPriority(SettingKeys.ContainerAudioVolumeGain, new ConfigPrimitive(gain));
    }

    /**
     * 获取 PulseAudio 通路的缓冲时长，单位毫秒。
     * 关联 {@link SettingKeys#ContainerAudioLatency}
     * <p>
     * 启动时作为 {@code PULSE_LATENCY_MSEC} 下发：libpulse 会拿它覆盖客户端流的
     * tlength，值越小延迟越低，但太小会开始欠载（表现为断续、爆音）。
     * </p>
     *
     * @return 缓冲时长（毫秒）
     */
    public int getContainerAudioLatency() {
        return getFromLocalPriority(SettingKeys.ContainerAudioLatency).getAsInt();
    }

    /**
     * 设定 PulseAudio 通路的缓冲时长，单位毫秒。
     * 关联 {@link SettingKeys#ContainerAudioLatency}
     *
     * @param latencyMillis 缓冲时长（毫秒）
     */
    public void setContainerAudioLatency(int latencyMillis) {
        setForLocalPriority(SettingKeys.ContainerAudioLatency,
                new ConfigPrimitive(latencyMillis));
    }

    /**
     * 获取容器是否开启音频后台播放。
     * 关联 {@link SettingKeys#ContainerAudioBackgroundPlayback}
     *
     * @return 开启则返回 true，否则返回 false
     */
    public boolean getContainerAudioBackgroundPlayback() {
        return getFromLocalPriority(SettingKeys.ContainerAudioBackgroundPlayback).getAsBool();
    }

    /**
     * 设定容器是否开启音频后台播放。
     * 关联 {@link SettingKeys#ContainerAudioBackgroundPlayback}
     *
     * @param playback 是否开启音频后台播放
     */
    public void setContainerAudioBackgroundPlayback(boolean playback) {
        setForLocalPriority(SettingKeys.ContainerAudioBackgroundPlayback,
                new ConfigPrimitive(playback));
    }

    /**
     * 获取容器的 MIDI 音量增益。
     * 关联 {@link SettingKeys#ContainerAudioMIDIVolumeGain}
     *
     * @return 容器的 MIDI 音量增益
     */
    public int getContainerAudioMIDIVolumeGain() {
        return getFromLocalPriority(SettingKeys.ContainerAudioMIDIVolumeGain).getAsInt();
    }

    /**
     * 设定容器的 MIDI 音量增益。
     * 关联 {@link SettingKeys#ContainerAudioMIDIVolumeGain}
     *
     * @param gain 容器的 MIDI 音量增益
     */
    public void setContainerAudioMIDIVolumeGain(int gain) {
        setForLocalPriority(SettingKeys.ContainerAudioMIDIVolumeGain, new ConfigPrimitive(gain));
    }

    /**
     * 获取容器的 MIDI 音乐字体文件名。
     * 关联 {@link SettingKeys#ContainerAudioMIDISoundFont}
     * <p>
     * 存的是逗号分隔的<b>一组</b>文件名（可以只加载一个，也可以几个一起加载），
     * 要按名字取列表用 {@link #getContainerAudioMIDISoundFonts()}。
     * </p>
     *
     * @return 容器的 MIDI 音乐字体文件名，逗号分隔
     */
    @NonNull
    public String getContainerAudioMIDISoundFont() {
        return getFromLocalPriority(SettingKeys.ContainerAudioMIDISoundFont).getAsString();
    }

    /**
     * 设定容器的 MIDI 音乐字体文件名。
     * 关联 {@link SettingKeys#ContainerAudioMIDISoundFont}
     *
     * @param soundfont 容器的 MIDI 音乐字体文件名，逗号分隔
     */
    public void setContainerAudioMIDISoundFont(@NonNull String soundfont) {
        setForLocalPriority(SettingKeys.ContainerAudioMIDISoundFont, new ConfigPrimitive(soundfont));
    }

    /**
     * 获取 MIDI 合成器要加载的音色库列表。
     * 关联 {@link SettingKeys#ContainerAudioMIDISoundFont}
     * <p>
     * 拆开配置里逗号分隔的文件名，去掉空项与重复项。顺序就是加载顺序：
     * FluidSynth 后加载的库会遮住先加载的同名额。
     * </p>
     *
     * @return 音色库文件名列表，可能为空（配置里什么都没有）
     */
    @NonNull
    public List<String> getContainerAudioMIDISoundFonts() {
        List<String> names = new ArrayList<>();
        for (String item : getContainerAudioMIDISoundFont().split(",")) {
            String name = item.trim();
            if (!name.isEmpty() && !names.contains(name))
                names.add(name);
        }
        return names;
    }

    /**
     * 设定 MIDI 合成器要加载的音色库列表。
     * 关联 {@link SettingKeys#ContainerAudioMIDISoundFont}
     * <p>
     * 至少要留一个：传进来是空列表时写入内置音色库，而不是写空值 ——
     * 一个音色库都没有时每个通道都拿不到音色、整个 MIDI 就是静音，
     * 这个状态在设置页上完全看不出来。
     * </p>
     *
     * @param soundfonts 音色库文件名列表
     */
    public void setContainerAudioMIDISoundFonts(@NonNull List<String> soundfonts) {
        List<String> names = new ArrayList<>();
        for (String soundfont : soundfonts) {
            String name = soundfont.trim();
            if (!name.isEmpty() && !names.contains(name))
                names.add(name);
        }
        if (names.isEmpty())
            names.add(BuiltinSoundfont);
        setContainerAudioMIDISoundFont(String.join(",", names));
    }

    /**
     * 获取容器 MIDI 合成器使用的音频驱动名。
     * 关联 {@link SettingKeys#ContainerAudioMIDIDriver}
     * <p>
     * 取值是 fluidsynth 的驱动名（{@code opensles} / {@code pulseaudio} 等）；
     * {@code auto} 表示不指定，由 Wine 侧按内置候选链自己挑。
     * </p>
     *
     * @return 容器 MIDI 合成器的音频驱动名，自动选择时为 {@code auto}
     */
    @NonNull
    public String getContainerAudioMIDIDriver() {
        String driver = getFromLocalPriority(SettingKeys.ContainerAudioMIDIDriver).getAsString();
        // 旧版本用空串表示「自动」。直接返回空串会让设置页下拉框显示成空白，
        // 所以这里统一成 auto，读取方只需要认这一个值。
        return driver.isEmpty() ? "auto" : driver;
    }

    /**
     * 设定容器 MIDI 合成器使用的音频驱动名。
     * 关联 {@link SettingKeys#ContainerAudioMIDIDriver}
     *
     * @param driver 容器 MIDI 合成器的音频驱动名，空串表示自动选择
     */
    public void setContainerAudioMIDIDriver(@NonNull String driver) {
        setForLocalPriority(SettingKeys.ContainerAudioMIDIDriver, new ConfigPrimitive(driver));
    }

    // ---- 驱动类型（图形页的顶层开关）----

    /**
     * Mesa 上游官方栈：turnip + zink 打成整包，只能整体换版本。
     */
    public static final String DRIVER_TYPE_MESA = "mesa";
    /**
     * Vulkan 包装层：调用系统 Vulkan，zink 由 rootfs 提供，可与 Vulkan 分开设置。
     * <p>
     * Adrenotools 社区驱动不是第三种类型，而是这一类的子选项（见
     * {@link #getContainerGraphicsAdrenoToolsDriver()}）：两者都经包装层加载，
     * 区别只在包装层去 dlopen 系统驱动还是 dlopen 导入的 zip 驱动。
     * </p>
     */
    public static final String DRIVER_TYPE_WRAPPER = "wrapper";

    /**
     * 获取容器的驱动类型。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverType}
     * <p>
     * 该字段是后加的，老容器的配置里没有它（读出空串）。此时按
     * {@link #getContainerGraphicsDriverVulkan()} 的现值推导，保证升级后界面显示的是
     * 用户实际在用的那一套，而不是一律回到 Mesa。
     * </p>
     * <p>
     * 只有两类：{@link #DRIVER_TYPE_MESA} 与 {@link #DRIVER_TYPE_WRAPPER}。
     * adrenotools 一律归到 wrapper —— 它本来就是包装层下面的子选项。配置里若还留着
     * 旧的三类取值 {@code "adrenotools"}，这里同样折回 wrapper，避免单选行匹配不到选项。
     * </p>
     *
     * @return {@link #DRIVER_TYPE_MESA} 或 {@link #DRIVER_TYPE_WRAPPER}
     */
    @NonNull
    public String getContainerGraphicsDriverType() {
        String type = getFromLocalPriority(SettingKeys.ContainerGraphicsDriverType).getAsString();
        // 旧取值 "adrenotools" 不再是一个类型，落到 wrapper 上（它经包装层加载）。
        if (DRIVER_TYPE_WRAPPER.equals(type) || "adrenotools".equals(type))
            return DRIVER_TYPE_WRAPPER;
        if (DRIVER_TYPE_MESA.equals(type))
            return DRIVER_TYPE_MESA;

        String vulkan = getContainerGraphicsDriverVulkan();
        // 包装层与 adrenotools 都是包装层链路（旧配置可能是 adrenotools:<id> 前缀）。
        if (Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkan)
                || vulkan.startsWith(Constants.ADRENOTOOLS_DRIVER_PREFIX))
            return DRIVER_TYPE_WRAPPER;
        return DRIVER_TYPE_MESA;
    }

    /**
     * 设定容器的驱动类型。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverType}
     *
     * @param type 驱动类型
     */
    public void setContainerGraphicsDriverType(@NonNull String type) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDriverType, new ConfigPrimitive(type));
    }

    /**
     * 获取容器的 Vulkan 驱动名。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverVulkan}
     *
     * @return 容器的 Vulkan 驱动名
     */
    @NonNull
    public String getContainerGraphicsDriverVulkan() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsDriverVulkan).getAsString();
    }

    /**
     * 设定容器的 Vulkan 驱动名。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverVulkan}
     *
     * @param driver 容器的 Vulkan 驱动名
     */
    public void setContainerGraphicsDriverVulkan(@NonNull String driver) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDriverVulkan, new ConfigPrimitive(driver));
    }

    /**
     * wrapper 底下要 hook 的 adrenotools 驱动 id，空串表示不 hook（直接调用系统 vulkan）。
     */
    public String getContainerGraphicsAdrenoToolsDriver() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsAdrenoToolsDriver).getAsString();
    }

    public void setContainerGraphicsAdrenoToolsDriver(@NonNull String id) {
        setForLocalPriority(SettingKeys.ContainerGraphicsAdrenoToolsDriver, new ConfigPrimitive(id));
    }

    /**
     * 获取容器的 OpenGL 驱动名。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverOpenGL}
     *
     * @return 容器的 OpenGL 驱动名
     */
    @NonNull
    public String getContainerGraphicsDriverOpenGL() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsDriverOpenGL).getAsString();
    }

    /**
     * 设定容器的 OpenGL 驱动名。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverOpenGL}
     *
     * @param driver 容器的 OpenGL 驱动名
     */
    public void setContainerGraphicsDriverOpenGL(@NonNull String driver) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDriverOpenGL, new ConfigPrimitive(driver));
    }

    /** wrapper 类型下的 OpenGL 后端：经 Vulkan 包装层渲染（rootfs 自带 Mesa 的 zink）。 */
    public static final String OPENGL_BACKEND_ZINK = "zink";

    /** wrapper 类型下的 OpenGL 后端：直接使用 Mesa 的 kgsl Gallium 驱动。 */
    public static final String OPENGL_BACKEND_KGSL = "kgsl";

    /**
     * 获取 wrapper 类型下 OpenGL 使用的后端。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverOpenGLBackend}
     * <p>
     * 只在驱动类型为 {@link #DRIVER_TYPE_WRAPPER} 时有意义，mesa 类型固定 zink。
     * 存量配置里没有这个键，缺省值即 {@link #OPENGL_BACKEND_ZINK}；读到不认识的值
     * （手改配置）也按 zink 处理，避免下发一个 Mesa 不认识的驱动名导致 OpenGL 起不来。
     * </p>
     *
     * @return {@link #OPENGL_BACKEND_ZINK} 或 {@link #OPENGL_BACKEND_KGSL}
     */
    @NonNull
    public String getContainerGraphicsDriverOpenGLBackend() {
        String backend = getFromLocalPriority(
                SettingKeys.ContainerGraphicsDriverOpenGLBackend).getAsString();
        return OPENGL_BACKEND_KGSL.equals(backend) ? OPENGL_BACKEND_KGSL : OPENGL_BACKEND_ZINK;
    }

    /**
     * 设定 wrapper 类型下 OpenGL 使用的后端。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverOpenGLBackend}
     *
     * @param backend {@link #OPENGL_BACKEND_ZINK} 或 {@link #OPENGL_BACKEND_KGSL}
     */
    public void setContainerGraphicsDriverOpenGLBackend(@NonNull String backend) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDriverOpenGLBackend,
                new ConfigPrimitive(backend));
    }

    /**
     * 是否在 wrapper 驱动下启用 BCn 解码层。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverBcnLayer}
     */
    public boolean getContainerGraphicsDriverBcnLayer() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsDriverBcnLayer).getAsBool();
    }

    /**
     * 是否在 wrapper 驱动下启用 Mali 兼容层。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverMaliCompatLayer}
     */
    public boolean getContainerGraphicsDriverMaliCompatLayer() {
        return getFromLocalPriority(
                SettingKeys.ContainerGraphicsDriverMaliCompatLayer).getAsBool();
    }

    /**
     * 是否在 wrapper 驱动下启用 descriptor buffer 层。
     * 关联 {@link SettingKeys#ContainerGraphicsDriverDescriptorBufferLayer}
     */
    public boolean getContainerGraphicsDriverDescriptorBufferLayer() {
        return getFromLocalPriority(
                SettingKeys.ContainerGraphicsDriverDescriptorBufferLayer).getAsBool();
    }

    /** 用 DXVK（DX 8-11）+ VKD3D（DX 12）作为 DirectX 封装。 */
    public static final String DIRECTX_TYPE_DXVK = "dxvk";

    /** 用 Wine 内置的 WineD3D，不需要任何封装版本。 */
    public static final String DIRECTX_TYPE_WINED3D = "wined3d";

    /**
     * 获取容器的 DirectX 封装类型。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXType}
     *
     * <p>老容器里没有这个键，读出来是空串；空串按 {@link #DIRECTX_TYPE_DXVK} 处理 ——
     * 这与历史行为一致：以前没有类型概念，DX 8-11 / DX 12 两行一直在，
     * 也就是一直是 DXVK + VKD3D 这套组合。</p>
     *
     * @return {@link #DIRECTX_TYPE_DXVK} 或 {@link #DIRECTX_TYPE_WINED3D}
     */
    @NonNull
    public String getContainerGraphicsDirectXType() {
        // 这个键在 SettingKeys 里带默认值 "dxvk"，所以 local / global 都没有时
        // 会从 default 源取到值，不会抛 "Failed to get value"。
        // 缺省按 DXVK 处理与历史行为一致：以前没有类型概念，DX 8-11 / DX 12 两行一直在。
        String type = getFromLocalPriority(SettingKeys.ContainerGraphicsDirectXType).getAsString();
        if (DIRECTX_TYPE_WINED3D.equals(type))
            return DIRECTX_TYPE_WINED3D;
        if (DIRECTX_TYPE_DXVK.equals(type))
            return DIRECTX_TYPE_DXVK;

        // 存量兼容：这个键是后加的，老容器读出来是默认值 dxvk，但它们的 DX 8-11 / DX 12
        // 版本字段可能存着 Constants.BUILTIN_DX_WRAPPER（旧版「Wine 自带实现」选项）。
        // 那种情况按 WineD3D 呈现，避免「类型显示 DXVK、版本却写着 Wine 自带实现」的矛盾。
        if (Constants.BUILTIN_DX_WRAPPER.equals(getContainerGraphicsDirectXWrapper8_11())
                || Constants.BUILTIN_DX_WRAPPER.equals(getContainerGraphicsDirectXWrapper12()))
            return DIRECTX_TYPE_WINED3D;

        return DIRECTX_TYPE_DXVK;
    }

    /**
     * 设定容器的 DirectX 封装类型。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXType}
     *
     * @param type DirectX 封装类型
     */
    public void setContainerGraphicsDirectXType(@NonNull String type) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDirectXType, new ConfigPrimitive(type));
    }

    /**
     * 获取容器的 DX8_11 包装器名。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXWrapper8_11}
     *
     * @return 容器的 DX8_11 包装器名
     */
    @NonNull
    public String getContainerGraphicsDirectXWrapper8_11() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsDirectXWrapper8_11).getAsString();
    }

    /**
     * 设定容器的 DX8_11 包装器名。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXWrapper8_11}
     *
     * @param wrapper 容器的 DX8_11 包装器名
     */
    public void setContainerGraphicsDirectXWrapper8_11(@NonNull String wrapper) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDirectXWrapper8_11,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 获取容器的 DX12 包装器名。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXWrapper12}
     *
     * @return 容器的 DX12 包装器名
     */
    @NonNull
    public String getContainerGraphicsDirectXWrapper12() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsDirectXWrapper12).getAsString();
    }

    /**
     * 设定容器的 DX12 包装器名。
     * 关联 {@link SettingKeys#ContainerGraphicsDirectXWrapper12}
     *
     * @param wrapper 容器的 DX12 包装器名
     */
    public void setContainerGraphicsDirectXWrapper12(@NonNull String wrapper) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDirectXWrapper12,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 获取显卡伪装的开关。
     * 关联 {@link SettingKeys#ContainerGraphicsGpuSpoof}
     *
     * @return 是否伪装成指定型号的显卡
     */
    public boolean getContainerGraphicsGpuSpoof() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsGpuSpoof).getAsBool();
    }

    /**
     * 设定显卡伪装的开关。
     * 关联 {@link SettingKeys#ContainerGraphicsGpuSpoof}
     *
     * @param spoof 是否伪装
     */
    public void setContainerGraphicsGpuSpoof(boolean spoof) {
        setForLocalPriority(SettingKeys.ContainerGraphicsGpuSpoof, new ConfigPrimitive(spoof));
    }

    /**
     * 获取 DXVK 的帧率上限。
     * 关联 {@link SettingKeys#ContainerGraphicsDxvkFrameRate}
     *
     * @return 每秒帧数；0 表示不限制
     */
    public int getContainerGraphicsDxvkFrameRate() {
        ConfigElement element = getFromLocalPriority(SettingKeys.ContainerGraphicsDxvkFrameRate);
        return element == null ? 0 : element.getAsInt();
    }

    /**
     * 获取对程序报告的显存上限。
     * 关联 {@link SettingKeys#ContainerGraphicsDxvkMaxDeviceMemory}
     *
     * @return MiB；0 表示不限制
     */
    public int getContainerGraphicsDxvkMaxDeviceMemory() {
        ConfigElement element =
                getFromLocalPriority(SettingKeys.ContainerGraphicsDxvkMaxDeviceMemory);
        return element == null ? 0 : element.getAsInt();
    }

    /**
     * 获取允许排队的最大帧数。
     * 关联 {@link SettingKeys#ContainerGraphicsDxvkMaxFrameLatency}
     *
     * @return 帧数；0 表示不限制
     */
    public int getContainerGraphicsDxvkMaxFrameLatency() {
        ConfigElement element =
                getFromLocalPriority(SettingKeys.ContainerGraphicsDxvkMaxFrameLatency);
        return element == null ? 0 : element.getAsInt();
    }

    /**
     * 获取要隐藏的 GPU 厂商。
     * 关联 {@link SettingKeys#ContainerGraphicsDxvkHideGpu}
     *
     * @return {@code none} / {@code nvidia} / {@code amd} / {@code intel}
     */
    @NonNull
    public String getContainerGraphicsDxvkHideGpu() {
        ConfigElement element = getFromLocalPriority(SettingKeys.ContainerGraphicsDxvkHideGpu);
        return element == null ? "none" : element.getAsString();
    }

    /**
     * 获取上一次写进前缀的 wined3d 设置快照。
     * 关联 {@link SettingKeys#ContainerInstalledWined3dSnapshot}
     *
     * @return 形如 {@code "0|0|0"}；从未写过时为空串
     */
    @NonNull
    public String getContainerInstalledWined3dSnapshot() {
        ConfigElement element =
                getFromGlobalCertain(SettingKeys.ContainerInstalledWined3dSnapshot);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 记录本次写进前缀的 wined3d 设置快照。
     * 关联 {@link SettingKeys#ContainerInstalledWined3dSnapshot}
     *
     * @param snapshot 形如 {@code "0|0|0"}
     */
    public void setContainerInstalledWined3dSnapshot(@NonNull String snapshot) {
        setForGlobalCertain(SettingKeys.ContainerInstalledWined3dSnapshot,
                new ConfigPrimitive(snapshot));
    }

    /**
     * 设定 wined3d 允许的最高着色器模型。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dMaxShaderModel}
     *
     * @param value 0 表示不限制，其余是着色器模型版本号（存字符串）
     */
    public void setContainerGraphicsWined3dMaxShaderModel(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerGraphicsWined3dMaxShaderModel,
                new ConfigPrimitive(value));
    }

    /**
     * 设定 wined3d 强制使用的多重采样数量。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dSampleCount}
     *
     * @param value 0 表示不强制（存字符串）
     */
    public void setContainerGraphicsWined3dSampleCount(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerGraphicsWined3dSampleCount,
                new ConfigPrimitive(value));
    }

    /**
     * 设定固定管线是否走 HLSL 实现。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dFfpHlsl}
     *
     * @param enabled 是否开启
     */
    public void setContainerGraphicsWined3dFfpHlsl(boolean enabled) {
        setForLocalPriority(SettingKeys.ContainerGraphicsWined3dFfpHlsl,
                new ConfigPrimitive(enabled));
    }

    /**
     * 读一个「选项值存字符串、业务上按整数用」的设置项。
     *
     * <p>选项型设置（{@code SingleChoiceModel}）的值必须存字符串——列表渲染时按值去
     * 选项表里查显示名，遇到整数会直接抛 {@code Not a string}。所以这类项存的是
     * {@code "2"} 这种文本，取用时在这里转回数字。</p>
     *
     * @param key 设置键
     * @return 解析出的整数；读不到或不是数字时返回 0
     */
    private int parsePositiveInt(@NonNull SettingKeys key) {
        ConfigElement element = getFromLocalPriority(key);
        if (element == null)
            return 0;
        try {
            return Integer.parseInt(element.getAsString());
        } catch (IllegalStateException | NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 获取 wined3d 允许的最高着色器模型。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dMaxShaderModel}
     *
     * @return 0 表示不限制，其余是着色器模型版本号
     */
    public int getContainerGraphicsWined3dMaxShaderModel() {
        return parsePositiveInt(SettingKeys.ContainerGraphicsWined3dMaxShaderModel);
    }

    /**
     * 获取 wined3d 强制使用的多重采样数量。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dSampleCount}
     *
     * @return 0 表示不强制
     */
    public int getContainerGraphicsWined3dSampleCount() {
        return parsePositiveInt(SettingKeys.ContainerGraphicsWined3dSampleCount);
    }

    /**
     * 是否让固定管线走 HLSL 实现。
     * 关联 {@link SettingKeys#ContainerGraphicsWined3dFfpHlsl}
     *
     * @return 是否开启
     */
    public boolean getContainerGraphicsWined3dFfpHlsl() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsWined3dFfpHlsl).getAsBool();
    }

    /**
     * 获取伪装成哪块显卡。
     * 关联 {@link SettingKeys#ContainerGraphicsGpuPreset}
     *
     * <p>返回的是 {@code WfGpuPreset.code()} 原文（如 {@code 10de:06c0}），不在这里解析成
     * 具体型号：解析要读安装包里的资源、需要 {@code Context}，而设置项的读法一律不带
     * {@code Context}。取值方按 {@code WfGpuPreset.from(context, code)} 自行解析，
     * 配置里存的字符串认不出来时那边会退回默认型号。</p>
     *
     * @return 型号代码
     */
    @NonNull
    public String getContainerGraphicsGpuPreset() {
        return getFromLocalPriority(SettingKeys.ContainerGraphicsGpuPreset).getAsString();
    }

    /**
     * 设定伪装成哪块显卡。
     * 关联 {@link SettingKeys#ContainerGraphicsGpuPreset}
     *
     * @param code 型号代码，见 {@code WfGpuPreset.code()}
     */
    public void setContainerGraphicsGpuPreset(@NonNull String code) {
        setForLocalPriority(SettingKeys.ContainerGraphicsGpuPreset, new ConfigPrimitive(code));
    }

    /**
     * 获取 wined3d 命令流多线程档位。
     * 关联 {@link SettingKeys#ContainerRegistryCsmt}
     *
     * @return {@code "0"} / {@code "1"} / {@code "3"}，见 {@link SettingOptions.Wined3dCsmt}
     */
    @NonNull
    public String getContainerRegistryCsmt() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryCsmt).getAsString();
    }

    /**
     * 设定 wined3d 命令流多线程档位。
     * 关联 {@link SettingKeys#ContainerRegistryCsmt}
     *
     * @param value {@code "0"} / {@code "1"} / {@code "3"}
     */
    public void setContainerRegistryCsmt(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerRegistryCsmt, new ConfigPrimitive(value));
    }

    /**
     * 获取 wined3d 渲染器。
     * 关联 {@link SettingKeys#ContainerRegistryRenderer}
     *
     * @return {@code auto} / {@code gl} / {@code vulkan} / {@code gdi}
     */
    @NonNull
    public String getContainerRegistryRenderer() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryRenderer).getAsString();
    }

    /**
     * 设定 wined3d 渲染器。
     * 关联 {@link SettingKeys#ContainerRegistryRenderer}
     *
     * @param value {@code auto} / {@code gl} / {@code vulkan} / {@code gdi}
     */
    public void setContainerRegistryRenderer(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerRegistryRenderer, new ConfigPrimitive(value));
    }

    /**
     * 获取 GLSL 着色器后端。
     * 关联 {@link SettingKeys#ContainerRegistryShaderBackend}
     *
     * @return {@code auto} / {@code glsl} / {@code glsl-vkd3d}
     */
    @NonNull
    public String getContainerRegistryShaderBackend() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryShaderBackend).getAsString();
    }

    /**
     * 设定 GLSL 着色器后端。
     * 关联 {@link SettingKeys#ContainerRegistryShaderBackend}
     *
     * @param value {@code auto} / {@code glsl} / {@code glsl-vkd3d}
     */
    public void setContainerRegistryShaderBackend(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerRegistryShaderBackend, new ConfigPrimitive(value));
    }

    /**
     * 获取报告给程序的显存大小。
     * 关联 {@link SettingKeys#ContainerRegistryVideoMemory}
     *
     * @return 显存大小（MiB），0 表示不写注册表
     */
    public int getContainerRegistryVideoMemory() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryVideoMemory).getAsInt();
    }

    /**
     * 设定报告给程序的显存大小。
     * 关联 {@link SettingKeys#ContainerRegistryVideoMemory}
     *
     * @param megabytes 显存大小（MiB），0 表示不写注册表
     */
    public void setContainerRegistryVideoMemory(int megabytes) {
        setForLocalPriority(SettingKeys.ContainerRegistryVideoMemory,
                new ConfigPrimitive(megabytes));
    }

    /**
     * 获取严格着色器数学档位。
     * 关联 {@link SettingKeys#ContainerRegistryStrictShaderMath}
     *
     * @return {@code auto} / {@code 1} / {@code 0}
     */
    @NonNull
    public String getContainerRegistryStrictShaderMath() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryStrictShaderMath).getAsString();
    }

    /**
     * 设定严格着色器数学档位。
     * 关联 {@link SettingKeys#ContainerRegistryStrictShaderMath}
     *
     * @param value {@code auto} / {@code 1} / {@code 0}
     */
    public void setContainerRegistryStrictShaderMath(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerRegistryStrictShaderMath,
                new ConfigPrimitive(value));
    }

    /**
     * 获取容器报告给程序的 Windows 版本。
     * 关联 {@link SettingKeys#ContainerRegistryWindowsVersion}
     *
     * @return 如 {@code win10}（默认）；{@code auto} 表示不写注册表
     */
    @NonNull
    public String getContainerRegistryWindowsVersion() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryWindowsVersion).getAsString();
    }

    /**
     * 设定容器报告给程序的 Windows 版本。
     * 关联 {@link SettingKeys#ContainerRegistryWindowsVersion}
     *
     * @param version 必须是 wine 认识的版本名，如 {@code win10}
     */
    public void setContainerRegistryWindowsVersion(@NonNull String version) {
        setForLocalPriority(SettingKeys.ContainerRegistryWindowsVersion, new ConfigPrimitive(version));
    }

    /**
     * 获取 DirectInput 鼠标锁定行为。
     * 关联 {@link SettingKeys#ContainerRegistryMouseWarp}
     *
     * @return {@code auto} / {@code enable} / {@code disable} / {@code force}
     */
    @NonNull
    public String getContainerRegistryMouseWarp() {
        return getFromLocalPriority(SettingKeys.ContainerRegistryMouseWarp).getAsString();
    }

    /**
     * 设定 DirectInput 鼠标锁定行为。
     * 关联 {@link SettingKeys#ContainerRegistryMouseWarp}
     *
     * @param value {@code auto} / {@code enable} / {@code disable} / {@code force}
     */
    public void setContainerRegistryMouseWarp(@NonNull String value) {
        setForLocalPriority(SettingKeys.ContainerRegistryMouseWarp, new ConfigPrimitive(value));
    }

    /**
     * 获取容器的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerWineVersion}
     *
     * @return 容器的 Wine 版本
     */
    @NonNull
    public String getContainerWineVersion() {
        return getFromGlobalPriority(SettingKeys.ContainerWineVersion).getAsString();
    }

    /**
     * 设定容器的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerWineVersion}
     *
     * @param version 容器的 Wine 版本
     */
    public void setContainerWineVersion(@NonNull String version) {
        setForGlobalCertain(SettingKeys.ContainerWineVersion, new ConfigPrimitive(version));
    }

    /**
     * 获取容器伪造的墙钟目标时刻。
     * 关联 {@link SettingKeys#ContainerTimeOffset}
     *
     * @return 设备时区的 ISO 本地日期时间；空串表示不伪造
     */
    @NonNull
    public String getContainerTimeOffset() {
        return getFromLocalPriority(SettingKeys.ContainerTimeOffset).getAsString();
    }

    /**
     * 设定容器伪造的墙钟目标时刻。
     * 关联 {@link SettingKeys#ContainerTimeOffset}
     *
     * @param when 设备时区的 ISO 本地日期时间；空串表示不伪造，wine 用真实时间
     */
    public void setContainerTimeOffset(@NonNull String when) {
        setForLocalPriority(SettingKeys.ContainerTimeOffset, new ConfigPrimitive(when));
    }

    /**
     * 这次启动该写给 wine 的墙钟偏移秒数。
     * 关联 {@link SettingKeys#ContainerTimeOffset}
     * <p>
     * 按「目标时刻 - 现在」现算，所以偏移在进程内是常数 —— 只有恒定偏移才安全，
     * 理由见 {@link VirtualClock#offsetSeconds}。没设过、或存着认不出来的值时返回
     * {@code null}，那是让启动流程把注册表里那个键值删掉，wine 回到真实时间。
     * </p>
     *
     * @return 偏移秒数（可为负）；不伪造时为 null
     */
    @Nullable
    public Long getContainerClockOffsetSeconds() {
        LocalDateTime target = VirtualClock.parse(getContainerTimeOffset());
        return target == null ? null : VirtualClock.offsetSeconds(target, System.currentTimeMillis());
    }

    /**
     * 获取容器的 Box64 版本。
     * 关联 {@link SettingKeys#ContainerBox64Version}
     *
     * @return 容器的 Box64 版本
     */
    @NonNull
    public String getContainerBox64Version() {
        return getFromLocalPriority(SettingKeys.ContainerBox64Version).getAsString();
    }

    /**
     * 设定容器的 Box64 版本。
     * 关联 {@link SettingKeys#ContainerBox64Version}
     *
     * @param version 容器的 Box64 版本
     */
    public void setContainerBox64Version(@NonNull String version) {
        setForLocalPriority(SettingKeys.ContainerBox64Version, new ConfigPrimitive(version));
    }

    /**
     * 获取容器的 Box64 预设。
     * 关联 {@link SettingKeys#ContainerBox64Preset}
     *
     * @return 容器的 Box64 预设
     */
    @NonNull
    public String getContainerBox64Preset() {
        return getFromLocalPriority(SettingKeys.ContainerBox64Preset).getAsString();
    }

    /**
     * 设定容器的 Box64 预设。
     * 关联 {@link SettingKeys#ContainerBox64Preset}
     *
     * @param preset 容器的 Box64 预设
     */
    public void setContainerBox64Preset(@NonNull String preset) {
        setForLocalPriority(SettingKeys.ContainerBox64Preset, new ConfigPrimitive(preset));
    }

    /**
     * 获取容器的 Box64 运行控制文件。
     * 关联 {@link SettingKeys#ContainerBox64RunControlFile}
     *
     * @return 容器的 Box64 运行控制文件
     */
    @NonNull
    public String getContainerBox64RunControlFile() {
        return getFromLocalPriority(SettingKeys.ContainerBox64RunControlFile).getAsString();
    }

    /**
     * 设定容器的 Box64 运行控制文件。
     * 关联 {@link SettingKeys#ContainerBox64RunControlFile}
     *
     * @param rc 容器的 Box64 运行控制文件
     */
    public void setContainerBox64RunControlFile(@NonNull String rc) {
        setForLocalPriority(SettingKeys.ContainerBox64RunControlFile, new ConfigPrimitive(rc));
    }

    /**
     * 获取容器的 FEX 版本。
     * 关联 {@link SettingKeys#ContainerFEXVersion}
     *
     * @return 容器的 FEX 版本标识
     */
    @NonNull
    public String getContainerFexVersion() {
        return getFromLocalPriority(SettingKeys.ContainerFEXVersion).getAsString();
    }

    /**
     * 设定容器的 FEX 版本。
     * 关联 {@link SettingKeys#ContainerFEXVersion}
     *
     * @param version 容器的 FEX 版本标识
     */
    public void setContainerFexVersion(@NonNull String version) {
        setForLocalPriority(SettingKeys.ContainerFEXVersion, new ConfigPrimitive(version));
    }

    /**
     * 获取容器的 FEX 预设。
     * 关联 {@link SettingKeys#ContainerFEXPreset}
     *
     * @return 容器的 FEX 预设标识
     */
    @NonNull
    public String getContainerFexPreset() {
        return getFromLocalPriority(SettingKeys.ContainerFEXPreset).getAsString();
    }

    /**
     * 设定容器的 FEX 预设。
     * 关联 {@link SettingKeys#ContainerFEXPreset}
     *
     * @param preset 容器的 FEX 预设标识
     */
    public void setContainerFexPreset(@NonNull String preset) {
        setForLocalPriority(SettingKeys.ContainerFEXPreset, new ConfigPrimitive(preset));
    }

    /** HODLL64 取值：64 位（x86-64）用 FEX 的 {@code libarm64ecfex.dll}。 */
    public static final int HODLL64_FEX = 0;
    /** HODLL64 取值：64 位（x86-64）用 box64 的 {@code box64ec.dll}。 */
    public static final int HODLL64_BOX64EC = 1;

    /**
     * 获取容器的 64 位后端选择。
     * 关联 {@link SettingKeys#ContainerFEXHodll64}
     *
     * @return 0 = libarm64ecfex.dll，1 = box64ec.dll
     */
    public int getContainerFexHodll64() {
        return Integer.parseInt(getFromLocalPriority(SettingKeys.ContainerFEXHodll64).getAsString());
    }

    /**
     * 设定容器的 64 位后端选择。
     * 关联 {@link SettingKeys#ContainerFEXHodll64}
     *
     * @param hodll64 0 = libarm64ecfex.dll，1 = box64ec.dll
     */
    public void setContainerFexHodll64(int hodll64) {
        setForLocalPriority(SettingKeys.ContainerFEXHodll64,
                new ConfigPrimitive(String.valueOf(hodll64)));
    }

    /**
     * 容器的 64 位模拟器是否选了 box64ec。
     * 关联 {@link SettingKeys#ContainerFEXHodll64}
     *
     * @return HODLL64 = box64ec 时返回 true
     */
    public boolean isContainerBox64EcSelected() {
        return getContainerFexHodll64() == HODLL64_BOX64EC;
    }

    /** HODLL 取值：32 位（wow64）用 FEX 自带的 {@code libwow64fex.dll}。 */
    public static final int HODLL_LIBWOW64FEX = 0;
    /** HODLL 取值：32 位（wow64）用 box64 的 {@code wowbox64.dll}。 */
    public static final int HODLL_WOWBOX64 = 1;

    /**
     * 获取容器的 HODLL 选择。
     * 关联 {@link SettingKeys#ContainerFEXHodll}
     *
     * @return 0 = libwow64fex.dll，1 = wowbox64.dll
     */
    public int getContainerFexHodll() {
        return Integer.parseInt(getFromLocalPriority(SettingKeys.ContainerFEXHodll).getAsString());
    }

    /**
     * 设定容器的 HODLL 选择。
     * 关联 {@link SettingKeys#ContainerFEXHodll}
     *
     * @param hodll 0 = libwow64fex.dll，1 = wowbox64.dll
     */
    public void setContainerFexHodll(int hodll) {
        setForLocalPriority(SettingKeys.ContainerFEXHodll, new ConfigPrimitive(String.valueOf(hodll)));
    }

    /**
     * 容器的 32 位模拟器是否选了 wowbox64。
     * 关联 {@link SettingKeys#ContainerFEXHodll}
     *
     * @return HODLL = wowbox64 时返回 true
     */
    public boolean isContainerWowBox64Selected() {
        return getContainerFexHodll() == HODLL_WOWBOX64;
    }

    /**
     * 获取容器的 wowbox64 版本。
     * 关联 {@link SettingKeys#ContainerWowBox64Version}
     *
     * @return 容器的 wowbox64 版本标识
     */
    @NonNull
    public String getContainerWowBox64Version() {
        return getFromLocalPriority(SettingKeys.ContainerWowBox64Version).getAsString();
    }

    /**
     * 设定容器的 wowbox64 版本。
     * 关联 {@link SettingKeys#ContainerWowBox64Version}
     *
     * @param version 容器的 wowbox64 版本标识
     */
    public void setContainerWowBox64Version(@NonNull String version) {
        setForLocalPriority(SettingKeys.ContainerWowBox64Version, new ConfigPrimitive(version));
    }

    /**
     * 获取容器的 box64ec 版本。
     * 关联 {@link SettingKeys#ContainerBox64EcVersion}
     *
     * @return 容器的 box64ec 版本标识
     */
    @NonNull
    public String getContainerBox64EcVersion() {
        return getFromLocalPriority(SettingKeys.ContainerBox64EcVersion).getAsString();
    }

    /**
     * 设定容器的 box64ec 版本。
     * 关联 {@link SettingKeys#ContainerBox64EcVersion}
     *
     * @param version 容器的 box64ec 版本标识
     */
    public void setContainerBox64EcVersion(@NonNull String version) {
        setForLocalPriority(SettingKeys.ContainerBox64EcVersion, new ConfigPrimitive(version));
    }

    /**
     * 获取容器的环境变量列表。
     * 关联 {@link SettingKeys#ContainerEnvVarsList}
     *
     * <p>这里只返回存下来的那一份，不再替界面补 {@code WINFUSION_GAMEPAD_API}：手柄 API
     * 已经做成设置项（见 {@link #getContainerInputGamepadApi()}），启动时由
     * {@code Launcher.startShell()} 直接注入，不需要在环境变量行里留一份。</p>
     *
     * @return 容器的环境变量列表
     */
    @NonNull
    public String getContainerEnvVars() {
        return getFromLocalPriority(SettingKeys.ContainerEnvVarsList).getAsString();
    }

    /**
     * 设定容器的环境变量列表。
     * 关联 {@link SettingKeys#ContainerEnvVarsList}
     *
     * @param envVars 容器的环境变量列表
     */
    public void setContainerEnvVars(@NonNull String envVars) {
        setForLocalPriority(SettingKeys.ContainerEnvVarsList, new ConfigPrimitive(envVars));
    }

    /**
     * 获取容器的挂载盘列表。
     * 关联 {@link SettingKeys#ContainerDrives}
     *
     * @return 容器的挂载盘列表
     */
    @NonNull
    public String getContainerDrives() {
        return getFromLocalPriority(SettingKeys.ContainerDrives).getAsString();
    }

    /**
     * 设定容器的挂载盘列表。
     * 关联 {@link SettingKeys#ContainerDrives}
     *
     * @param drives 容器的挂载盘列表
     */
    public void setContainerDrives(@NonNull String drives) {
        setForLocalPriority(SettingKeys.ContainerDrives, new ConfigPrimitive(drives));
    }

    /**
     * 获取容器的 Wine 函数库选择。
     * 关联 {@link SettingKeys#ContainerWinComponents}
     * <p>
     * 存的是逗号分隔的「组件标识=取值」串（{@code direct3d=1,directsound=0,...}），
     * 取值见 {@link WinComponentsSelection.Mode}（{@code 0} 内建优先、{@code 1} 原生优先、
     * {@code 2} 仅原生、{@code 3} 仅内建）。
     * 要按组件取值请用 {@link #getContainerWinComponentsSelection()}。
     * </p>
     *
     * @return 容器的 Wine 函数库选择字符串
     */
    @NonNull
    public String getContainerWinComponents() {
        return getFromLocalPriority(SettingKeys.ContainerWinComponents).getAsString();
    }

    /**
     * 设定容器的 Wine 函数库选择。
     * 关联 {@link SettingKeys#ContainerWinComponents}
     *
     * @param winComponents 容器的 Wine 函数库选择字符串
     */
    public void setContainerWinComponents(@NonNull String winComponents) {
        setForLocalPriority(SettingKeys.ContainerWinComponents, new ConfigPrimitive(winComponents));
    }

    /**
     * 获取容器的 Wine 函数库选择集合。
     * 关联 {@link SettingKeys#ContainerWinComponents}
     *
     * @return 解析后的选择集合
     */
    @NonNull
    public WinComponentsSelection getContainerWinComponentsSelection() {
        return new WinComponentsSelection(getContainerWinComponents());
    }

    /**
     * 获取容器的桌面壁纸主题。
     * 关联 {@link SettingKeys#ContainerWallpaper}
     *
     * @return 主题字符串，格式为 {@code THEME,BackgroundType,#RRGGBB,stamp}
     */
    @NonNull
    public String getContainerWallpaper() {
        return getFromLocalPriority(SettingKeys.ContainerWallpaper).getAsString();
    }

    /**
     * 设定容器的桌面壁纸主题。
     * 关联 {@link SettingKeys#ContainerWallpaper}
     *
     * @param wallpaper 主题字符串，格式为 {@code THEME,BackgroundType,#RRGGBB,stamp}
     */
    public void setContainerWallpaper(@NonNull String wallpaper) {
        setForLocalPriority(SettingKeys.ContainerWallpaper, new ConfigPrimitive(wallpaper));
    }

    /**
     * 获取容器当前安装的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerInstalledWine}
     *
     * @return 容器当前安装的 Wine 版本
     */
    @NonNull
    public String getContainerInstalledWine() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInstalledWine);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器当前安装的 Wine 版本。
     * 关联 {@link SettingKeys#ContainerInstalledWine}
     *
     * @param wine 当前安装的 Wine 版本
     */
    public void setContainerInstalledWine(@NonNull String wine) {
        setForGlobalCertain(SettingKeys.ContainerInstalledWine, new ConfigPrimitive(wine));
    }

    /**
     * 获取容器当前安装的 DX8_11 包装器版本。
     * 关联 {@link SettingKeys#ContainerInstalledDirectXWrapper8_11}
     *
     * @return 容器当前安装的 DX8_11 包装器版本
     */
    @NonNull
    public String getContainerInstalledDirectXWrapper8_11() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInstalledDirectXWrapper8_11);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器当前安装的 DX8_11 包装器版本。
     * 关联 {@link SettingKeys#ContainerInstalledDirectXWrapper8_11}
     *
     * @param wrapper 当前安装的 DX8_11 包装器版本
     */
    public void setContainerInstalledDirectXWrapper8_11(@NonNull String wrapper) {
        setForGlobalCertain(SettingKeys.ContainerInstalledDirectXWrapper8_11,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 获取容器当前安装的 DX12 包装器版本。
     * 关联 {@link SettingKeys#ContainerInstalledDirectXWrapper12}
     *
     * @return 容器当前安装的 DX12 包装器版本
     */
    @NonNull
    public String getContainerInstallDirectXWrapper12() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInstalledDirectXWrapper12);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 获取容器的 DirectDraw 封装选择。
     * 关联 {@link SettingKeys#ContainerGraphicsDdrawWrapper}
     *
     * @return {@code wined3d} / {@code cnc-ddraw} / {@code d7vk}；配置里是坏值时按 wined3d 处理
     */
    @NonNull
    public String getContainerGraphicsDdrawWrapper() {
        ConfigElement element = getFromLocalPriority(SettingKeys.ContainerGraphicsDdrawWrapper);
        return element == null ? "wined3d" : element.getAsString();
    }

    /**
     * 获取 VKD3D 的特性等级。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dFeatureLevel}
     *
     * @return 形如 {@code 12.1} 的等级串；配置里是坏值时按 12.1 处理
     */
    @NonNull
    public String getContainerGraphicsVkd3dFeatureLevel() {
        ConfigElement element =
                getFromLocalPriority(SettingKeys.ContainerGraphicsVkd3dFeatureLevel);
        return element == null ? "12.1" : element.getAsString();
    }

    /**
     * 设定 VKD3D 的特性等级。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dFeatureLevel}
     *
     * @param level 形如 {@code 12.1} 的等级串
     */
    public void setContainerGraphicsVkd3dFeatureLevel(@NonNull String level) {
        setForLocalPriority(SettingKeys.ContainerGraphicsVkd3dFeatureLevel,
                new ConfigPrimitive(level));
    }

    /**
     * 获取 VKD3D 的帧率上限。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dFrameRate}
     *
     * @return 每秒帧数；0 表示不限制
     */
    public int getContainerGraphicsVkd3dFrameRate() {
        ConfigElement element =
                getFromLocalPriority(SettingKeys.ContainerGraphicsVkd3dFrameRate);
        return element == null ? 0 : element.getAsInt();
    }

    /**
     * 设定 VKD3D 的帧率上限。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dFrameRate}
     *
     * @param frameRate 每秒帧数；0 表示不限制
     */
    public void setContainerGraphicsVkd3dFrameRate(int frameRate) {
        setForLocalPriority(SettingKeys.ContainerGraphicsVkd3dFrameRate,
                new ConfigPrimitive(Math.max(0, frameRate)));
    }

    /**
     * 获取 VKD3D 的交换链呈现模式。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dPresentMode}
     *
     * @return Vulkan 呈现模式名，或 {@code default}（不指定）
     */
    @NonNull
    public String getContainerGraphicsVkd3dPresentMode() {
        ConfigElement element =
                getFromLocalPriority(SettingKeys.ContainerGraphicsVkd3dPresentMode);
        return element == null ? "default" : element.getAsString();
    }

    /**
     * 设定 VKD3D 的交换链呈现模式。
     * 关联 {@link SettingKeys#ContainerGraphicsVkd3dPresentMode}
     *
     * @param mode Vulkan 呈现模式名，或 {@code default}
     */
    public void setContainerGraphicsVkd3dPresentMode(@NonNull String mode) {
        setForLocalPriority(SettingKeys.ContainerGraphicsVkd3dPresentMode,
                new ConfigPrimitive(mode));
    }

    /**
     * 设定容器的 DirectDraw 封装选择。
     * 关联 {@link SettingKeys#ContainerGraphicsDdrawWrapper}
     *
     * <p>只改内存里的配置，落盘由调用方 {@code Container#saveConfig()} 负责。</p>
     *
     * @param wrapper {@code wined3d} / {@code cnc-ddraw} / {@code d7vk}
     */
    public void setContainerGraphicsDdrawWrapper(@NonNull String wrapper) {
        setForLocalPriority(SettingKeys.ContainerGraphicsDdrawWrapper,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 获取容器当前安装的 DirectDraw 封装。
     * 关联 {@link SettingKeys#ContainerInstalledDdrawWrapper}
     *
     * @return 当前安装的封装标识；从未装过时为空串
     */
    @NonNull
    public String getContainerInstalledDdrawWrapper() {
        ConfigElement element = getFromGlobalCertain(SettingKeys.ContainerInstalledDdrawWrapper);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定容器当前安装的 DirectDraw 封装。
     * 关联 {@link SettingKeys#ContainerInstalledDdrawWrapper}
     *
     * @param wrapper 当前安装的封装标识
     */
    public void setContainerInstalledDdrawWrapper(@NonNull String wrapper) {
        setForGlobalCertain(SettingKeys.ContainerInstalledDdrawWrapper,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 设定容器当前安装的 DX12 包装器版本。
     * 关联 {@link SettingKeys#ContainerInstalledDirectXWrapper12}
     *
     * @param wrapper 当前安装的 DX12 包装器版本
     */
    public void setContainerInstallDirectXWrapper12(@NonNull String wrapper) {
        setForGlobalCertain(SettingKeys.ContainerInstalledDirectXWrapper12,
                new ConfigPrimitive(wrapper));
    }

    /**
     * 获取快照的名称。
     * 关联 {@link SettingKeys#ShortcutInfoName}
     *
     * @return 快照的名称
     */
    @NonNull
    public String getShortcutInfoName() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoName);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的名称。
     * 关联 {@link SettingKeys#ShortcutInfoName}
     *
     * @param name 快照的名称
     */
    public void setShortcutInfoName(@NonNull String name) {
        setForLocalCertain(SettingKeys.ShortcutInfoName, new ConfigPrimitive(name));
    }

    /**
     * 获取快照的执行参数。
     * 关联 {@link SettingKeys#ShortcutInfoExecArgs}
     *
     * @return 快照的执行参数
     */
    @NonNull
    public String getShortcutInfoExecArgs() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoExecArgs);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的执行参数。
     * 关联 {@link SettingKeys#ShortcutInfoExecArgs}
     *
     * @param args 快照的执行参数
     */
    public void setShortcutInfoExecArgs(@NonNull String args) {
        setForLocalCertain(SettingKeys.ShortcutInfoExecArgs, new ConfigPrimitive(args));
    }

    /**
     * 获取快照的创建时间。
     * 关联 {@link SettingKeys#ShortcutInfoCreatedTime}
     *
     * @return 快照的创建时间
     */
    @NonNull
    public String getShortcutInfoCreatedTime() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoCreatedTime);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的创建时间。
     * 关联 {@link SettingKeys#ShortcutInfoCreatedTime}
     *
     * @param time 快照的创建时间
     */
    public void setShortcutInfoCreatedTime(@NonNull String time) {
        setForLocalCertain(SettingKeys.ShortcutInfoCreatedTime, new ConfigPrimitive(time));
    }

    /**
     * 获取快照的唯一标识符。
     * 关联 {@link SettingKeys#ShortcutInfoUUID}
     *
     * @return 快照的唯一标识符
     */
    @NonNull
    public String getShortcutInfoUUID() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoUUID);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的唯一标识符。
     * 关联 {@link SettingKeys#ShortcutInfoUUID}
     *
     * @param uuid 唯一标识符
     */
    public void setShortcutInfoUUID(@NonNull String uuid) {
        setForLocalCertain(SettingKeys.ShortcutInfoUUID, new ConfigPrimitive(uuid));
    }

    /**
     * 获取快照的目标路径。
     * 关联 {@link SettingKeys#ShortcutInfoTarget}
     *
     * @return 快照的目标路径
     */
    @NonNull
    public String getShortcutInfoTarget() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoTarget);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的目标路径。
     * 关联 {@link SettingKeys#ShortcutInfoTarget}
     *
     * @param target 目标路径
     */
    public void setShortcutInfoTarget(@NonNull String target) {
        setForLocalCertain(SettingKeys.ShortcutInfoTarget, new ConfigPrimitive(target));
    }

    /**
     * 获取快照的快捷方式名称。
     * 关联 {@link SettingKeys#ShortcutInfoLnkName}
     *
     * @return 快照的快捷方式名称
     */
    @NonNull
    public String getShortcutInfoLnkName() {
        ConfigElement element = getFromLocalCertain(SettingKeys.ShortcutInfoLnkName);
        return element == null ? "" : element.getAsString();
    }

    /**
     * 设定快照的快捷方式名称。
     * 关联 {@link SettingKeys#ShortcutInfoLnkName}
     *
     * @param lnkName 快捷方式名称
     */
    public void setShortcutInfoLnkName(@NonNull String lnkName) {
        setForLocalCertain(SettingKeys.ShortcutInfoLnkName, new ConfigPrimitive(lnkName));
    }

    /**
     * 从本地配置获取确定存在的值。
     *
     * @param key 键
     * @return 值
     */
    @Nullable
    private ConfigElement getFromLocalCertain(@NonNull Key key) {
        return getCertain(key, Config.SourceType.Local);
    }

    /**
     * 从全局配置获取确定存在的值。
     *
     * @param key 键
     * @return 值
     */
    @Nullable
    private ConfigElement getFromGlobalCertain(@NonNull Key key) {
        return getCertain(key, Config.SourceType.Global);
    }

    /**
     * 从配置获取确定存在的值。
     *
     * @param key        键
     * @param sourceType 来源类型
     * @return 如果存在则返回值，否则返回 null
     */
    @Nullable
    private ConfigElement getCertain(@NonNull Key key, @NonNull Config.SourceType sourceType) {
        String k = key.key();
        Config.Source source = config.get(sourceType);
        if (!source.isLoaded())
            throw new IllegalStateException("Source must be loaded before getting: " + k + " " + sourceType);
        return source.get(k);
    }

    /**
     * 从配置获取动态值。
     * 优先从本地配置获取，如果失败则从全局配置获取，如果仍然失败则从默认配置获取。
     *
     * @param key 键
     * @return 值
     * @throws IllegalStateException 如果配置的三个层级均不存在该键
     */
    @NonNull
    private ConfigElement getFromLocalPriority(@NonNull Key key) {
        ArrayList<Config.Source> sources = new ArrayList<>();
        Config.Source source = config.getLocal();
        if (source.isLoaded())
            sources.add(source);
        source = config.getGlobal();
        if (source.isLoaded())
            sources.add(source);
        source = config.getDefault();
        if (source.isLoaded())
            sources.add(source);
        ConfigElement element = getByPriority(key, sources);
        if (element == null)
            throw new IllegalStateException("Failed to get value from local, global and default: " + key.key());
        return element;
    }

    /**
     * 从配置获取动态值。
     * 优先从全局配置获取，如果失败则从默认配置获取。
     *
     * @param key 键
     * @return 值
     * @throws IllegalStateException 如果配置的两个层级均不存在该键
     */
    @NonNull
    private ConfigElement getFromGlobalPriority(@NonNull Key key) {
        ArrayList<Config.Source> sources = new ArrayList<>();
        Config.Source source = config.getGlobal();
        if (source.isLoaded())
            sources.add(source);
        source = config.getDefault();
        if (source.isLoaded())
            sources.add(source);
        ConfigElement element = getByPriority(key, sources);
        if (element == null)
            throw new IllegalStateException("Failed to get value from global and default: " + key.key());
        return element;
    }

    /**
     * 按顺序尝试从 source 中查找值。
     *
     * @param key     键
     * @param sources 有序的 source 列表
     * @return 如果找到值则则立即返回值对象，否则返回 null
     */
    @Nullable
    private ConfigElement getByPriority(@NonNull Key key, @NonNull List<Config.Source> sources) {
        ConfigElement element;
        String k = key.key();
        for (Config.Source source : sources) {
            element = source.get(k);
            if (element != null)
                return element;
        }
        return null;
    }

    /**
     * 设置本地配置的值。
     *
     * @param key     键
     * @param element 值
     */
    private void setForLocalCertain(@NonNull Key key, @NonNull ConfigElement element) {
        setCertain(key, element, Config.SourceType.Local);
    }

    /**
     * 设置全局配置的值。
     *
     * @param key     键
     * @param element 值
     */
    private void setForGlobalCertain(@NonNull Key key, @NonNull ConfigElement element) {
        setCertain(key, element, Config.SourceType.Global);
    }

    /**
     * 设置值到确定的配置来源类型。
     *
     * @param key        键
     * @param element    值
     * @param sourceType 来源类型
     * @throws IllegalStateException 如果配置未加载。
     */
    private void setCertain(@NonNull Key key, @NonNull ConfigElement element,
                            @NonNull Config.SourceType sourceType) {
        Config.Source source = config.get(sourceType);
        if (!source.isLoaded())
            throw new IllegalStateException("Source must be loaded before setting: " + key + " " + sourceType);
        source.set(key.key(), element);
    }

    /**
     * 设置配置的值。
     * 优先设置本地配置，如果失败则设置全局配置。
     *
     * @param key     键
     * @param element 值
     * @throws IllegalStateException 如果本地配置和全局配置均未加载
     */
    private void setForLocalPriority(@NonNull Key key, @NonNull ConfigElement element) {
        Config.Source local = config.getLocal();
        Config.Source global = config.getGlobal();
        Config.Source source;
        if (local.isLoaded())
            source = local;
        else if (global.isLoaded())
            source = global;
        else
            throw new IllegalStateException("Local or global must be loaded before setting");
        source.set(key.key(), element);
    }
}
