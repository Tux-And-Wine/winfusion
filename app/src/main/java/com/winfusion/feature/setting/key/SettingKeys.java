package com.winfusion.feature.setting.key;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.env.EnvVarPresets;
import com.winfusion.core.gpu.WfGpuPreset;
import com.winfusion.core.net.WfNicPreset;
import com.winfusion.core.wallpaper.WineThemeManager;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.setting.GlobalSettingsConfig;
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
    // 0 表示「自动」：启动时按这块屏在当前分辨率下的最高刷新率解析，见
    // UiUtils.resolveRefreshRate()。新容器默认自动，存量容器存着具体数值的照旧。
    ContainerDisplayRefreshRate(ContainerDisplay, "RefreshRate", v(0)),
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
    /**
     * 安卓侧 HUD：在容器画面上方叠加显示帧率与图形 API。
     * <p>
     * 默认关。打开后启动这个容器时会额外下发 {@code WINFUSION_HUD} 与
     * {@code WINFUSION_HUD_SHM}，容器里的 MangoHud 节点据此把数据写进共享映射；
     * 关掉时那两个环境变量都不下发，节点连文件都不会打开，不会白跑。
     * </p>
     * <p>
     * 与 MangoHud 自己的 HUD（{@code MANGOHUD}）是两件事：那个画在游戏窗口里，
     * 这个画在安卓这一层，两者可以各自开关、互不影响。
     * </p>
     * <p>
     * 放在容器设置而不是全局设置：它是「这个容器运行时怎么显示」，跟分辨率、屏幕常亮
     * 是同一层语义；不同容器用途不同（一个跑游戏要看帧率，一个跑办公软件不想被打扰）。
     * </p>
     */
    ContainerDisplayAndroidHud(ContainerDisplay, "AndroidHud", v(false)),
    /**
     * 安卓侧 HUD 显示哪些项。逗号分隔的一组名字，与
     * {@link com.winfusion.feature.hud.AndroidHudView} 支持的行一一对应：
     * {@code cpu} / {@code gpu} / {@code ram} / {@code fps} / {@code api}。
     * <p>
     * 默认全显示（全部五行）。用户可以在二级菜单里自由勾选；空串或不含任何合法
     * 项时按「全显示」处理 —— 免得配置损坏后 HUD 变成一片空白。
     * </p>
     * <p>
     * 显示顺序固定为 cpu → gpu → ram → fps → api（与 HUD 视图里从上到下的布局一致），
     * 勾选只决定「显不显示」，不决定先后。
     * </p>
     */
    ContainerDisplayAndroidHudItems(ContainerDisplay, "AndroidHudItems",
            v("cpu,gpu,ram,fps,api")),
    /**
     * 安卓 HUD 二级设置页的页面键（不是数据项）：显示组里的「安卓 HUD」条目点击后
     * 进入这个页面，页内放总开关、显示项多选与预览。
     */
    ContainerDisplayAndroidHudPage(ContainerDisplay, "AndroidHudPage"),
    /**
     * 安卓 HUD 的布局样式：{@code vertical}（左上角卡片，从上到下逐行）或
     * {@code horizontal}（顶部横条，从左到右一排）。默认竖式。
     */
    ContainerDisplayAndroidHudStyle(ContainerDisplay, "AndroidHudStyle", v("vertical")),
    /**
     * 安卓 HUD 背景不透明度（0~100，百分比）。默认 50（与当前硬编码 0x80 一致）。
     */
    ContainerDisplayAndroidHudBgAlpha(ContainerDisplay, "AndroidHudBgAlpha", v(50)),
    /** 标签文字颜色（#RRGGBB 字符串）。 */
    ContainerDisplayAndroidHudLabelCpuColor(ContainerDisplay, "AndroidHudLabelCpuColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelGpuColor(ContainerDisplay, "AndroidHudLabelGpuColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelRamColor(ContainerDisplay, "AndroidHudLabelRamColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelFpsColor(ContainerDisplay, "AndroidHudLabelFpsColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelApiColor(ContainerDisplay, "AndroidHudLabelApiColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelBatteryColor(ContainerDisplay, "AndroidHudLabelBatteryColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelTempColor(ContainerDisplay, "AndroidHudLabelTempColor", v("#B0B0B0")),
    ContainerDisplayAndroidHudLabelTimeColor(ContainerDisplay, "AndroidHudLabelTimeColor", v("#B0B0B0")),
    /** 内容文字颜色（#RRGGBB 字符串）。 */
    ContainerDisplayAndroidHudValueCpuColor(ContainerDisplay, "AndroidHudValueCpuColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueGpuColor(ContainerDisplay, "AndroidHudValueGpuColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueRamColor(ContainerDisplay, "AndroidHudValueRamColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueFpsColor(ContainerDisplay, "AndroidHudValueFpsColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueApiColor(ContainerDisplay, "AndroidHudValueApiColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueBatteryColor(ContainerDisplay, "AndroidHudValueBatteryColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueTempColor(ContainerDisplay, "AndroidHudValueTempColor", v("#FFFFFF")),
    ContainerDisplayAndroidHudValueTimeColor(ContainerDisplay, "AndroidHudValueTimeColor", v("#FFFFFF")),
    /** 二级设置页底部的预览块（非数据项）。 */
    ContainerDisplayAndroidHudPreview(ContainerDisplay, "AndroidHudPreview"),
    /** 标签颜色三级页入口（页面键，非数据项）。 */
    ContainerDisplayAndroidHudLabelColors(ContainerDisplay, "AndroidHudLabelColors"),
    /** 内容颜色三级页入口（页面键，非数据项）。 */
    ContainerDisplayAndroidHudValueColors(ContainerDisplay, "AndroidHudValueColors"),
    /**
     * 通过 mangohud 包装器启动 wine。
     * <p>
     * 打开后命令行变成 {@code mangohud [box64] wine ...}。包装器会设置
     * {@code MANGOHUD=1} 并预加载 {@code libMangoHud_shim.so}，由 shim 接管
     * EGL 的 swap。纯 OpenGL 驱动（不经 zink 转译 Vulkan）只有走这条路径
     * MangoHud 才拿得到帧；只靠 Vulkan 层时生效的永远是 zink 生成的那个
     * Vulkan 实例。
     * </p>
     * <p>
     * 放在性能监控页里。它只负责启动方式和 EGL 注入；MangoHud 自己的 HUD
     * 由 {@link #ContainerDisplayMangohudHud} 单独控制：那个开关关着时
     * LaunchPlan 下发 {@code no_display=1}，包装器只采集不绘制；打开后才用
     * {@link #ContainerDisplayMangohudConfig} 里的项目去画。
     * </p>
     */
    ContainerDisplayMangohudWrapper(ContainerDisplay, "MangohudWrapper", v(false)),
    /**
     * 是否在游戏窗口里显示 MangoHud 自己的 HUD。
     * <p>
     * 与安卓侧 HUD 互不冲突，可以同时开。Vulkan/zink 只要 {@code MANGOHUD=1}
     * 就能加载层；纯 OpenGL 驱动还需要同时打开 {@link #ContainerDisplayMangohudWrapper}，
     * 否则 shim 不会预加载，GL 的 swap 没人接管。
     * </p>
     */
    ContainerDisplayMangohudHud(ContainerDisplay, "MangohudHud", v(false)),
    /**
     * MangoHud 自己的 HUD 显示哪些项目。
     * <p>
     * 直接存 {@code MANGOHUD_CONFIG} 的逗号分隔配置串，交给 MangoHud 自己解析。
     * 用配置串而不是固定多选，是因为 MangoHud 的条目和修饰项（position、font_size、
     * background_alpha 等）远多于安卓侧 HUD 那几行；用户按 MangoHud 文档填即可。
     * 仅在 {@link #ContainerDisplayMangohudHud} 打开时用于绘制；只采集时
     * LaunchPlan 会下发 {@code no_display=1}。
     * </p>
     */
    ContainerDisplayMangohudConfig(ContainerDisplay, "MangohudConfig",
            v(EnvVarPresets.DEFAULT_MANGOHUD_CONFIG)),

    // network
    /**
     * 网卡伪装总开关。关掉后容器按真实接口名呈现（wlan0 之类），
     * 与之相关的那几项设置也就都不生效。
     */
    ContainerNetwork(Container, "Network"),
    /**
     * 是否把网卡伪装成一块普通的有线网卡。
     *
     * <p>打开时容器里看到的是「以太网」加指定型号的描述、MAC 与 PCI 号；
     * 关掉时如实呈现 unix 接口名 —— 排查网络问题的时候需要这一档。
     */
    ContainerNetworkSpoof(ContainerNetwork, "Spoof", v(true)),
    /**
     * 伪装成哪块网卡。决定 Windows 看到的设备描述、VID/DID、驱动服务名。
     */
    ContainerNetworkPreset(ContainerNetwork, "Preset",
            v(WfNicPreset.IntelI219V.code())),
    /**
     * 伪装用的 MAC。留空或写错时用内置默认值（见 {@code WfNicIdentity}）。
     */
    ContainerNetworkMac(ContainerNetwork, "Mac", v("00:1B:21:3C:4D:5E")),

    // services
    /**
     * 服务档位：{@code normal} / {@code essential} / {@code aggressive}。
     *
     * <p>决定启动前写进前缀 {@code system.reg} 的 {@code Services\<名字>\Start}：
     * 正常写回各服务的默认值、基本只关那批「与游戏无关但会常驻」的服务、激进连 nsiproxy /
     * MSIServer / FontCache 也关掉。激进额外让容器侧 helper 带 {@code /killservices}，
     * 把已经起着的 services.exe 直接收掉。默认正常。</p>
     */
    ContainerServicesLevel(Container, "ServicesLevel", v("normal")),

    // audio
    ContainerAudio(Container, "Audio"),
    // 音频通路：pulse = 容器内起 PulseAudio 守护进程（Wine 用 winepulse.drv）；
    // aaudio = 不起守护进程，Wine 用 wineaaudio.drv，由它把渲染缓冲直接喂给 AAudio。
    // 后端那一项只在 pulse 这条路上起作用。
    // 默认 AAudio 直通：没有中间混音器，延迟和抖动都比走守护进程低。
    ContainerAudioPath(ContainerAudio, "Path",
            v(SettingOptions.AudioPath.AAudio.option())),
    ContainerAudioBackend(ContainerAudio, "Backend",
            v(SettingOptions.AudioBackend.OpenSLES.option())),
    // 音量百分比：0 = 静音，100 = 满。非 MIDI 那个作用于 PulseAudio 的 sink。
    ContainerAudioVolumeGain(ContainerAudio, "VolumeGain", v(100)),
    // PulseAudio 客户端缓冲时长（毫秒），启动时下发为环境变量 PULSE_LATENCY_MSEC，
    // 由容器里的 libpulse 读走，覆盖 winepulse.drv 那次流请求的 tlength。
    // 只影响 pulse 通路（AAudio 直通不经过 libpulse，这一项不参与）。
    // 默认 60ms：pulse 通路比直通多一层混音与跨进程回环，16ms 这类窄缓冲很容易欠载，
    // 表现是一响就断续。嫌延迟高的可以自己往下调，滑块给到 4ms。
    ContainerAudioLatency(ContainerAudio, "Latency", v(60)),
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
    // auto = 不注入 WINE_MIDI_AUDIO_DRIVER，由 Wine 侧按内置候选链自己挑音频驱动。
    // 用 "auto" 而不是空串：空串在设置页的下拉框里显示为空白，看不出选的是哪一项。
    ContainerAudioMIDIDriver(ContainerAudio, "MIDIDriver", v("auto")),

    // graphics
    ContainerGraphics(Container, "Graphics"),
    ContainerGraphicsDriver(ContainerGraphics, "Driver"),
    /**
     * 驱动类型：三选一，决定图形页里出现哪些行。
     * <p>
     * 默认值刻意留空串而不是 {@code "mesa"}：这是后加的字段，老容器的配置里没有它，
     * 写死默认值会把原本用 wrapper / adrenotools 的容器读成 mesa。空串表示「按
     * {@link #ContainerGraphicsDriverVulkan} 的现值推导」，见
     * {@code SettingWrapper#getContainerGraphicsDriverType()}。
     * </p>
     */
    ContainerGraphicsDriverType(ContainerGraphicsDriver, "Type", v("")),
    ContainerGraphicsDriverVulkan(ContainerGraphicsDriver, "Vulkan", v(Constants.BUILTIN_MESA_VERSION)),
    /**
     * wrapper 底下要 hook 的 adrenotools 驱动 id，空表示不 hook。
     * <p>
     * 只在 {@link #ContainerGraphicsDriverVulkan} 取值为
     * {@code Constants.BUILTIN_VULKAN_WRAPPER} 时有意义：wrapper 不配这一项就直接调用
     * 系统的 {@code libvulkan.so}。
     * </p>
     */
    ContainerGraphicsAdrenoToolsDriver(ContainerGraphicsDriver, "AdrenoToolsDriver", v("")),
    ContainerGraphicsDriverOpenGL(ContainerGraphicsDriver, "OpenGL", v(Constants.BUILTIN_MESA_VERSION)),
    /**
     * wrapper 类型下 OpenGL 后端（{@code zink} / {@code kgsl}），落成
     * {@code MESA_LOADER_DRIVER_OVERRIDE} 与 {@code GALLIUM_DRIVER}。
     * <p>
     * 只在驱动类型为 wrapper 时有意义：mesa 包是 turnip + zink 的整体构建，
     * OpenGL 侧固定 zink，不读这一项。与 {@link #ContainerGraphicsDriverOpenGL}
     * 分开存，是为了让那一项继续专指 Mesa 包版本（{@code Launcher#pickMesaVersion}
     * 会拿它去查驱动包）。
     * </p>
     */
    ContainerGraphicsDriverOpenGLBackend(ContainerGraphicsDriver, "OpenGLBackend", v("zink")),
    /**
     * wrapper 类型下启用 rootfs 里的 BCn 解码层（libbcn_layer，leegao/bcn_layer）。
     * <p>
     * 驱动不支持 BC 格式时用计算着色器解码；启用时同时注入 {@code ENABLE_BCN_COMPUTE=1}
     * 与 {@code BCN_COMPUTE_AUTO=1}（驱动自己支持 BC 时让层让路）。会拦截 Vulkan 调用，
     * 不稳定，默认关闭；只在驱动类型为 wrapper 时生效。
     * </p>
     */
    ContainerGraphicsDriverBcnLayer(ContainerGraphicsDriver, "BcnLayer", v(false)),
    /**
     * wrapper 类型下启用 Mali 兼容层（libdxvk_mali_compat_layer，leegao/compat_layer）。
     * <p>
     * 给 vkd3d 补 Mali 驱动缺少的 Vulkan 能力；启用时注入
     * {@code ENABLE_DXVK_MALI_COMPAT_LAYER=1}。会拦截 Vulkan 调用，不稳定，默认关闭；
     * 只在驱动类型为 wrapper 时生效。
     * </p>
     */
    ContainerGraphicsDriverMaliCompatLayer(ContainerGraphicsDriver, "MaliCompatLayer", v(false)),
    /**
     * wrapper 类型下启用 descriptor buffer 层（libdescriptor_buffer_layer，
     * leegao/descriptor_buffer_layer）。
     * <p>
     * 驱动没有 {@code VK_EXT_descriptor_buffer} 时模拟出来；启用时注入
     * {@code ENABLE_COMPAT_DESCRIPTOR_BUFFER_LAYER=1}。会拦截 Vulkan 调用，不稳定，
     * 默认关闭；只在驱动类型为 wrapper 时生效。
     * </p>
     */
    ContainerGraphicsDriverDescriptorBufferLayer(ContainerGraphicsDriver,
            "DescriptorBufferLayer", v(false)),
    ContainerGraphicsDirectXWrapper(ContainerGraphics, "DirectXWrapper"),
    ContainerGraphicsDirectXWrapper8_11(ContainerGraphicsDirectXWrapper, "8_11", v(Constants.BUILTIN_DXVK_VERSION)),
    ContainerGraphicsDirectXWrapper12(ContainerGraphicsDirectXWrapper, "12", v(Constants.BUILTIN_VKD3D_VERSION)),
    /**
     * DirectDraw 封装。与 {@link #ContainerGraphicsDirectXType} 相互独立：那个决定
     * D3D8-11 走谁，这一项决定 DirectDraw 与 D3D7 及更早版本走谁。
     * <p>
     * 取值 {@code wined3d}（用 Wine 自带的 ddraw）、{@code cnc-ddraw}、{@code d7vk}。
     * 后两者的 dll 覆盖在 {@code drive_c/windows} 里，实现见 {@code DdrawWrapperInstaller}。
     * </p>
     */
    ContainerGraphicsDdrawWrapper(ContainerGraphics, "DdrawWrapper", v("wined3d")),
    /**
     * VKD3D 的特性等级（{@code VKD3D_FEATURE_LEVEL} 环境变量），取值 11.0 / 11.1 / 12.0 /
     * 12.1 / 12.2。默认 12.1。12.2 在部分驱动上会缺少必要的 Vulkan 特性。
     */
    ContainerGraphicsVkd3dFeatureLevel(ContainerGraphics, "Vkd3dFeatureLevel", v("12.1")),
    /**
     * VKD3D 的帧率上限（{@code VKD3D_FRAME_RATE}），单位 fps。
     * <p>
     * 0 表示不限制、不写这个环境变量。与 DXVK 的 {@code DXVK_FRAME_RATE} 同名同义。
     * </p>
     */
    ContainerGraphicsVkd3dFrameRate(ContainerGraphics, "Vkd3dFrameRate", v(0)),
    /**
     * VKD3D 的交换链呈现模式（{@code VKD3D_SWAPCHAIN_PRESENT_MODE}）。
     * <p>
     * 取值是 Vulkan 呈现模式的枚举名；{@code default} 表示不指定，由 vkd3d-proton 按
     * D3D12 的 {@code Present} 参数自己决定，此时不写环境变量。
     * </p>
     */
    ContainerGraphicsVkd3dPresentMode(ContainerGraphics, "Vkd3dPresentMode", v("default")),

    /**
     * DXVK 的帧率上限（{@code dxgi.maxFrameRate} 与 {@code d3d9.maxFrameRate}），单位 fps。
     * <p>0 表示不限制。与 VKD3D 的同名项对应，但写入位置不同：DXVK 认 {@code dxvk.conf}。</p>
     */
    ContainerGraphicsDxvkFrameRate(ContainerGraphics, "DxvkFrameRate", v(0)),
    /**
     * 对程序报告的显存上限（{@code dxgi.maxDeviceMemory}），单位 MiB。
     * <p>0 表示不限制、不写这一项。显存小的设备上压低它，能让程序更保守地分配贴图。</p>
     */
    ContainerGraphicsDxvkMaxDeviceMemory(ContainerGraphics, "DxvkMaxDeviceMemory", v(0)),
    /**
     * 允许排队的最大帧数（{@code dxgi.maxFrameLatency}）。
     * <p>0 表示不限制。调小能降低输入延迟，1 表示不排队。</p>
     */
    ContainerGraphicsDxvkMaxFrameLatency(ContainerGraphics, "DxvkMaxFrameLatency", v(0)),
    /**
     * 对程序隐藏哪家厂商的 GPU（{@code dxgi.hide*Gpu}）。
     * <p>取值 {@code none} / {@code nvidia} / {@code amd} / {@code intel}。有些游戏按厂商走
     * 不同的渲染路径，隐藏掉不想要的那条比伪装型号更省事。</p>
     */
    ContainerGraphicsDxvkHideGpu(ContainerGraphics, "DxvkHideGpu", v("none")),

    /**
     * wined3d 允许的最高着色器模型（{@code MaxShaderModelVS/HS/DS/GS/PS/CS}）。
     * <p>0 表示不限制。老游戏在高版本着色器模型下画错的常见解法是把它压到 2 或 3。</p>
     */
    ContainerGraphicsWined3dMaxShaderModel(ContainerGraphics, "Wined3dMaxShaderModel", v("0")),
    /**
     * wined3d 强制使用的多重采样数量（{@code SampleCount}）。
     * <p>0 表示不写、由程序自己决定；非 0 时同时打开 {@code MultisampleTextures}。
     * 强制采样数与程序申请的不一致时可能出问题，默认不动。</p>
     */
    ContainerGraphicsWined3dSampleCount(ContainerGraphics, "Wined3dSampleCount", v("0")),
    /** 固定管线着色器改用 HLSL 实现（{@code ffp_hlsl}）。个别老游戏走固定管线时有差异。 */
    ContainerGraphicsWined3dFfpHlsl(ContainerGraphics, "Wined3dFfpHlsl", v(false)),

    /**
     * DirectX 封装类型：决定图形页出现哪些 DirectX 行。
     *
     * <p>{@code dxvk}：用 DXVK（DX 8-11）+ VKD3D（DX 12），两项各有一个版本选择入口；
     * {@code wined3d}：用 Wine 内置的 WineD3D，不需要任何封装版本。</p>
     *
     * <p>与 {@link #ContainerGraphicsDriverType} 平行：那个决定 Vulkan / OpenGL 侧出现什么，
     * 这个决定 DirectX 侧出现什么。两者互不影响。</p>
     */
    ContainerGraphicsDirectXType(ContainerGraphics, "DirectXType", v("dxvk")),

    /**
     * 显卡伪装总开关，决定要不要伪装，以及要不要给 wined3d 写注册表。
     *
     * <p>打开时把 {@link #ContainerGraphicsGpuPreset} 选中的型号写进前缀的 {@code user.reg}
     * （{@code HKCU\Software\Wine\Direct3D} 的 {@code VideoPciVendorID} / {@code VideoPciDeviceID}）。
     * 选「Wine 自带实现」时 wined3d 拿这对号去自己的显卡表里换掉真实设备。</p>
     *
     * <p>两处一起写，与当前选的是 DXVK 还是 wined3d 无关：用户选的是「伪装成哪块卡」，
     * 切 DirectX 实现时不该要求他再动一次开关。DXVK 是原生 DLL，不看 wined3d 的注册表项，
     * 只认 {@code dxvk.conf} 里的 {@code dxgi.custom*} / {@code d3d9.custom*}，所以必须
     * 另写一份；多写的那份在没有对应实现时不会被读。</p>
     *
     * <p>关掉就是「如实报告真实显卡」：注册表两个值与 {@code dxvk.conf} 一并清掉。</p>
     *
     * <p>默认关闭：伪装本身是一种干预，不该默认替用户改掉程序看到的真实设备。</p>
     */
    ContainerGraphicsGpuSpoof(ContainerGraphics, "GpuSpoof", v(false)),

    /**
     * 伪装成哪块显卡，存的是 {@code WfGpuPreset.code()}，形如 {@code 10de:06c0}。
     * 可选型号见 {@code assets/builtin/gpu_presets.json}，默认 NVIDIA GeForce GTX 480。
     */
    ContainerGraphicsGpuPreset(ContainerGraphics, "GpuPreset", v(WfGpuPreset.DEFAULT_CODE)),

    // registry
    /**
     * 注册表设置：凡是直接写进容器前缀注册表的开关都收在这一组。
     *
     * <p>以前这些项散在「图形」「Wine」「输入」三处，看着像是分别改图形栈、Wine 本体和输入栈，
     * 实际改的全是 {@code user.reg} 里的几行。集中到一处之后，组内每一项的描述都会写明
     * 它落在哪个键、哪个值、什么类型、可选值是什么。</p>
     *
     * <p>同步统一由 {@code WineRegistryConfigurator} 在启动时完成（见
     * {@code WineConfigure#applyRuntimeSettings}）。</p>
     */
    ContainerRegistry(Container, "Registry"),
    /**
     * 命令流多线程（{@code HKCU\Software\Wine\Direct3D} 的 {@code csmt}，DWORD 位标志）。
     *
     * <p>0 = 关、1 = 开（wine 默认）、3 = 开 + 强制串行化。默认取 1（开启），
     * 3 只保留作排错档；强制串行化会拖慢 wined3d 的 CPU/GPU 流水。</p>
     */
    ContainerRegistryCsmt(ContainerRegistry, "Csmt",
            v(SettingOptions.Wined3dCsmt.On.option())),
    /**
     * 渲染器（{@code renderer}）。{@code auto} = 不写注册表，由 wined3d 自己挑。
     */
    ContainerRegistryRenderer(ContainerRegistry, "Renderer",
            v(SettingOptions.Wined3dRenderer.OpenGL.option())),
    /**
     * GLSL 着色器后端（{@code shader_backend}）。{@code auto} = 不写注册表。
     */
    ContainerRegistryShaderBackend(ContainerRegistry, "ShaderBackend",
            v(SettingOptions.Wined3dShaderBackend.Glsl.option())),
    /**
     * 显存大小（{@code VideoMemorySize}），单位 MiB，写的是字符串 —— wined3d 用
     * {@code atoi} 读它，写成 DWORD 反而读不到。0 表示不写，按显卡表里那条记录走。
     */
    ContainerRegistryVideoMemory(ContainerRegistry, "VideoMemory", v(2048)),
    /**
     * 严格着色器数学（{@code strict_shader_math}，DWORD）。{@code auto} = 不写注册表。
     */
    ContainerRegistryStrictShaderMath(ContainerRegistry, "StrictShaderMath",
            v(SettingOptions.Wined3dStrictShaderMath.Auto.option())),
    /**
     * 容器报告给程序的 Windows 版本（{@code HKCU\Software\Wine} 的 {@code Version}）。
     *
     * <p>不是 Wine 本身的版本，而是 {@code GetVersionEx} 之类看到的「这是 Windows 几」。
     * 某些老程序在 Win10 下会拒绝运行或走兼容路径，改这一项比装 winetricks 的
     * {@code win7} 干净得多。</p>
     *
     * <p>默认 win10 与「不写这个值」时 wine 的行为一致，写出来只是让人一眼看到当前值。</p>
     */
    ContainerRegistryWindowsVersion(ContainerRegistry, "WindowsVersion",
            v(SettingOptions.WindowsVersion.Win10.option())),
    /**
     * DirectInput 的鼠标锁定行为
     * （{@code HKCU\Software\Wine\DirectInput} 的 {@code MouseWarpOverride}）。
     *
     * <p>全屏游戏里光标能跑出窗口、或者反过来点不到窗口外的东西时调这里。
     * {@code auto} = 不写注册表，wine 默认启用锁定。</p>
     */
    ContainerRegistryMouseWarp(ContainerRegistry, "MouseWarp",
            v(SettingOptions.MouseWarp.Auto.option())),

    // wine
    ContainerWine(Container, "Wine"), // group
    ContainerWineVersion(ContainerWine, "Version", v(Constants.BUILTIN_WINE_VERSION)),
    /**
     * Wine 的同步方式：esync / ntsync / wineserver。
     * <p>
     * 启动时据此注入 {@code WINEESYNC=1}、{@code WINENTSYNC=1} 或两者都不注入。
     * 老容器没有这个键时由 {@code SettingWrapper} 按环境变量里残留的行推断，
     * 保持升级前后的行为一致。
     * </p>
     */
    ContainerWineSync(ContainerWine, "Sync", v(SettingOptions.WineSync.DEFAULT.option())),
    /**
     * 伪造容器看到的墙钟：存用户选定的**目标时刻**（设备时区的 ISO 本地日期时间），
     * 空串表示不伪造。偏移不存死值，每次启动现算（见
     * {@link com.winfusion.core.time.VirtualClock#offsetSeconds}），所以容器每次起来
     * 都是从那一天开始走。落盘到前缀的 {@code HKLM\Software\Wine\Clock}。
     */
    ContainerTimeOffset(ContainerWine, "TimeOffset", v("")),

    // box64
    ContainerBox64(Container, "Box64"), // group
    ContainerBox64Version(ContainerBox64, "Version", v(Constants.BUILTIN_BOX64_VERSION)),
    ContainerBox64Preset(ContainerBox64, "Preset", v("compatibility")),
    ContainerBox64RunControlFile(ContainerBox64, "RunControlFile", v("builtin")),

    // 模拟设置 (arm64ec)
    //
    // 界面上分两组：「64 位模拟器」与「32 位模拟器」，各自只有自己的开关和
    // 被选中后端的行。64 位在 FEX 的 libarm64ecfex.dll 与 box64 的 box64ec.dll
    // 之间选（默认 box64ec）；32 位在 FEX 的 libwow64fex.dll 与 box64 的
    // wowbox64.dll 之间选。键路径仍挂在 ContainerFEX 下面，不做配置迁移。
    ContainerFEX(Container, "FEX"), // group
    ContainerFEXVersion(ContainerFEX, "Version", v(Constants.BUILTIN_FEX_VERSION)),
    ContainerFEXPreset(ContainerFEX, "Preset", v("compatibility")),
    /**
     * 64 位（x86-64）后端：0 = FEX 的 {@code libarm64ecfex.dll}，1 = box64 的
     * {@code box64ec.dll}。默认走 box64ec。
     */
    ContainerFEXHodll64(ContainerFEX, "Hodll64", v("1")),
    ContainerFEXHodll(ContainerFEX, "Hodll", v("0")),
    /**
     * box64ec 包版本（仅 64 位后端选 box64ec 时生效）。
     */
    ContainerBox64EcVersion(ContainerFEX, "Box64EcVersion",
            v(Constants.BUILTIN_BOX64EC_VERSION)),
    /** wowbox64 包版本（仅 HODLL = wowbox64 时生效）。 */
    ContainerWowBox64Version(ContainerFEX, "WowBox64Version",
            v(Constants.BUILTIN_WOWBOX64_VERSION)),

    // input
    ContainerInput(Container, "Input"), // group
    /**
     * 手柄震动总开关。虚拟手柄（容器里的 slot 0）与物理手柄共用这一条。
     * 关掉后宿主不再向容器回放的震动派发 vibrator，容器里 {@code XInputSetState} 仍返回成功
     * （对游戏而言震动是"可选能力"，不回震动不会有副作用）。
     */
    ContainerInputRumble(ContainerInput, "Rumble", v(true)),
    /**
     * 手柄走哪条 Windows API 通道（xinput / dinput / both / none）。
     *
     * <p>以前只能靠环境变量 {@code WINFUSION_GAMEPAD_API} 改，现在收进设置页的「输入」组。
     * 启动时由 {@code Launcher.startShell()} 把这个值注回同名环境变量 —— wine 侧只认那个
     * 变量名，容器里的进程也只从那一条路拿到它。</p>
     *
     * <p>默认 {@code both} 与 wine 侧「变量缺失」时的行为一致；老容器里如果手工存过那一行
     * 环境变量，读的时候会先把它当作这次的取值（{@code SettingWrapper} 里做兜底），
     * 所以升级后行为不变，改一次设置项就以设置项为准。</p>
     */
    ContainerInputGamepadApi(ContainerInput, "GamepadApi",
            v(SettingOptions.GamepadApi.DEFAULT.option())),
    /**
     * 摇杆满量程校准。默认关闭：关闭时如实转发手柄自己报的数值，手柄推到底值到多少就是多少
     * （官方 Xbox 手柄出厂只到满量程的九成左右，joy.cpl 里看着"挨不到边"是正常的）。
     *
     * <p>打开后按观测到的最大模长把摇杆值拉伸到满量程，最多放大
     * {@code 1/0.85} 左右（见 {@code AndroidGameControllerRouter} 里的上限）。很多手柄的
     * 机械限位或固件本来就不给满值，不拉伸的话整个摇杆都在用 90% 的量程跑，细腻度白掉一截。
     * 学到的量程写进 {@link #ContainerInputStickRange}，下次进入容器直接沿用。
     * </p>
     */
    ContainerInputStickCalibration(ContainerInput, "StickCalibration", v(false)),
    /**
     * 满量程校准学到的最大量程，单位是百分比（100 = 满量程、无需拉伸）。
     *
     * <p>由 {@code AndroidGameControllerRouter} 在观测到更大的值时写回，所以它记录的是
     * "这只手柄推到底能到多少"。用户换手柄或校准学歪了，用设置页的
     * "重置摇杆校准"清回 100。
     * </p>
     *
     * <p>用整数百分比而不是 0~1 的小数：{@code JsonConfig} 从文件读回来时不区分数字类型，
     * 一律当作 Integer（见其中的 {@code buildConfigPrimitive}），存小数会在下次启动时
     * 读成 int，再调 {@code getAsFloat()} 直接抛异常。
     * </p>
     */
    ContainerInputStickRange(ContainerInput, "StickRange", v(100)),
    /**
     * 纯动作项：把上面的校准结果清回"无需拉伸"。
     *
     * <p>换手柄、或者上次校准时摇杆没推满而学了个偏小的值时用。没有值、不落配置，
     * 点击即执行（见 {@code ExecuteAction}）。
     * </p>
     */
    ActionResetStickCalibration(ContainerInput, "ResetStickCalibration"),

    // global（总设置：与容器无关、对所有容器生效，入口在设置页的「通用设置」）
    Global("Global"),
    // 容器里点开的链接（winebrowser -> rootfs 的 usr/bin/open -> 共享内存 -> OpenDriver）
    // 怎么处理：每次询问 / 直接用浏览器打开 / 不打开（见 SettingOptions.OpenLinkAction）。
    // 默认「每次询问」：既不该替用户决定要不要跳出 App，也不该默认把功能关掉。
    GlobalOpenLink(Global, "OpenLink", v(SettingOptions.OpenLinkAction.DEFAULT.option())),
    /**
     * 容器里的程序把光标落进输入框时，自动弹出手机输入法。
     *
     * <p>判据是合成器上报的 zwp_text_input_v3 状态：enable 且客户端发来**非零光标矩形**。
     * 只看 enable 是不够的——wine 是「窗口拿到键盘焦点就 enable」，那样等于一进容器
     * 就弹键盘，而且用户把键盘收掉之后再点输入框也不会再弹（状态一直是 enable）。
     * 非零矩形才是「光标真的在输入框里」：控件拿到光标时 wine 会 ShowCaret /
     * ImmSetCompositionWindow，把子窗口升到 GA_ROOT 发过来。</p>
     *
     * <p>默认关：开着的代价是容器里点任何有输入框的窗口都会弹键盘盖住画面。
     * 关掉不影响手动输入，侧栏与悬浮球上的键盘按钮照旧。</p>
     */
    GlobalAutoIme(Global, "AutoIme", v(false)),
    /**
     * 容器与安卓之间共享纯文本剪贴板。
     *
     * <p>开着时合成器发布 zwlr_data_control_manager_v1，wine 会整体改走这条协议：
     * 容器里 Ctrl+C 之后文本进系统剪贴板，安卓侧复制的东西在容器里 Ctrl+V 也能粘出来。
     * 关掉就不发布那个全局接口，wine 回到自己的 wl_data_device 老路，行为与没有这个
     * 功能时完全一致。只搬文本，图片与富文本没做。</p>
     *
     * <p>默认关闭：它会换掉容器与安卓之间整条剪贴板通道，属于改变环境的行为，
     * 按 AGENTS.md §7.3 的规矩由用户显式打开。</p>
     */
    GlobalClipboardShare(Global, "ClipboardShare", v(false)),
    /**
     * 上一次启动过的容器 UUID（空串 = 还没启动过任何容器）。
     * <p>
     * 容器页据此给那一张卡片打「上次使用」标记：页面上十来个容器长得一模一样，光靠名字与
     * 创建时间看不出「上次用的是哪个」。只存 UUID、不存时间 —— 记时间就要多处理时区与排序，
     * 而这里只需要知道是哪一个。
     * </p>
     */
    GlobalLastContainerUUID(Global, "LastContainerUUID", v("")),
    /**
     * 容器列表的展示方式，见 {@link SettingOptions.ContainerLayout}。
     * 属于界面偏好，所以放全局设置，对所有容器生效。
     */
    GlobalContainerLayout(Global, "ContainerLayout",
            v(SettingOptions.ContainerLayout.Grid.option())),
    /**
     * 标准光标用的 Xcursor 主题名，就是 rootfs 里 {@code /usr/share/icons} 下的一级目录名。
     * <p>
     * 空串表示「没在 app 里选过」，启动时沿用容器环境变量 {@code XCURSOR_THEME}；
     * 导入一套主题之后这里会写上新名字，从此 app 设置优先。
     * </p>
     */
    GlobalCursorTheme(Global, "CursorTheme", v("")),
    /**
     * 光标基准尺寸（像素）。合成器再按输出缩放放大，所以高 DPI 屏上看到的是这个值的整数倍。
     * <p>
     * 等于 {@link #DEFAULT_CURSOR_SIZE} 时沿用容器环境变量 {@code XCURSOR_SIZE}，
     * 拖过滑块就由这里说了算。
     * </p>
     */
    GlobalCursorSize(Global, "CursorSize", v(GlobalSettingsConfig.DEFAULT_CURSOR_SIZE)),
    /**
     * 鼠标灵敏度（百分比）。100 = 原样，大于 100 时同样的手指位移走得更远。
     * <p>
     * 只影响安卓这一侧把指针位移送进合成器的那一步（{@code Launcher} 里的指针队列），
     * 容器里的游戏看到的仍是普通的绝对坐标。
     * </p>
     */
    GlobalPointerSpeed(Global, "PointerSpeed", v(GlobalSettingsConfig.DEFAULT_POINTER_SPEED)),
    /**
     * 触摸屏上的鼠标控件（触摸板等）移动时，是否按屏幕像素换算。
     *
     * <p>关闭时手指位移直接作为容器输出像素的位移（原来的行为）；打开时按画面
     * View 与容器输出的比例换算，手指在屏幕上移动多少像素，指针就在屏幕上移动
     * 多少像素，与物理鼠标一致。只影响安卓侧的屏幕鼠标控件，外接物理鼠标不受影响。</p>
     */
    GlobalPointerScreenPixels(Global, "PointerScreenPixels", v(false)),
    /**
     * 虚拟按键的总透明度（百分比）。全局一份，所有方案共用。
     * <p>
     * 各控件自己的透明度是相对值，最终 alpha = 控件透明度 × 这一项，
     * 见 {@code BaseWidget#getOpacity()}。100% 就是控件自己的原观感。</p>
     */
    GlobalOverlayOpacity(Global, "OverlayOpacity", v(GlobalSettingsConfig.DEFAULT_OVERLAY_OPACITY)),
    /**
     * 应用界面的深浅色模式，见 {@link SettingOptions.DarkMode}。
     * <p>
     * 与容器里那个 Windows 桌面主题（{@link #ContainerWallpaper}）无关：那一项管的是
     * 容器内窗口的配色，这一项是安卓这一侧的界面。
     * </p>
     */
    GlobalDarkMode(Global, "DarkMode", v(SettingOptions.DarkMode.FollowSystem.option())),
    /**
     * 是否跟随系统壁纸取色（Material You 动态取色）。
     * <p>
     * 默认开：Android 12 及以上系统本来就是这个观感，关掉反而要用户自己去发现。
     * 关掉后回落到 {@code Theme.Material3} 的基线色板。
     * </p>
     * <p>
     * 只在 Android 12 及以上有效，更低版本系统没有壁纸取色，这一项置灰。
     * </p>
     */
    GlobalDynamicColor(Global, "DynamicColor", v(true)),
    // 总设置：导入一套 Xcursor 光标主题（纯动作，不落配置）
    ActionImportCursorTheme(Global, "ImportCursorTheme"),
    // debug (global)
    Debug("Debug"),
    /**
     * 日志总开关。
     * <p>
     * 关掉时：本页日志分组的其它项全部置灰不可改，启动时也不注入任何日志变量
     * （WINEDEBUG=-all、BOX64_LOG=0、DXVK_LOG_LEVEL=none），并且不再写日志文件。
     * 默认开——关掉会让"日志里什么都没有"变成预期行为。
     * </p>
     */
    DebugLogEnabled(Debug, "LogEnabled", v(true)),
    DebugWineChannels(Debug, "WineChannels", v("")),
    DebugBox64Log(Debug, "Box64Log", v("0")),
    /**
     * DXVK 日志等级，见 {@link SettingOptions.DxvkLogLevel}。
     * <p>
     * 默认 none：DXVK 自己的默认是 info，会往游戏目录里写一份 dxvk.log，
     * 大多数人既不知道那份文件存在，出问题时也不会想到去看它。
     * </p>
     */
    DebugDxvkLog(Debug, "DxvkLog", v(SettingOptions.DxvkLogLevel.None.option())),
    /**
     * winfusion WSI 的日志等级，见 {@link SettingOptions.WsiLogLevel}。
     * <p>
     * 默认 none：这是 Vulkan Wrapper 专属的变量（rootfs 的 libvulkan_wrapper.so 里那个
     * winfusion wayland 后端），诊断行走 wine 的 stderr，落到 /sdcard 上的日志文件——
     * sdcard 是 FUSE，每行都要跨进程写盘。它的一次性事件里每张 image 一行导入、销毁时
     * 每张三行，拖窗口反复重建 swapchain 能刷到每秒几十行，既压帧率又盖住真正的瓶颈。
     * 要查 wsi 抬到 info，追帧率才用 trace。非 Wrapper 驱动不注入这一项。
     * </p>
     */
    DebugWsiLog(Debug, "WsiLog", v(SettingOptions.WsiLogLevel.None.option())),
    // 默认开启：容器日志写文件本来就是重构前的行为，改成默认关会让"日志里什么都没有"
    // 与"没写文件"两件事叠在一起，用户无从判断。不想要的人在调试设置里关掉即可。
    DebugWriteLogFile(Debug, "WriteLogFile", v(true)),
    DebugWinebootLog(Debug, "WinebootLog", v(false)),
    // 纯动作项，没有值，仅用于标识“重装 Rootfs”这一条设置
    DebugReinstallRootfs(Debug, "ReinstallRootfs"),
    // 纯动作项，没有值，仅用于标识“重装字体与光标主题”这一条设置（只解 rootfs-extra）
    DebugReinstallRootfsExtra(Debug, "ReinstallRootfsExtra"),
    // 纯动作项，没有值，仅用于标识“导入 tar 包”这一条设置
    DebugImportArchive(Debug, "ImportArchive"),
    // 纯动作项，没有值，仅用于标识“重装 wine”这一条设置
    DebugReinstallWine(Debug, "ReinstallWine"),
    // 纯动作项，没有值，仅用于标识“重新解包 Box64”这一条设置
    DebugReinstallBox64(Debug, "ReinstallBox64"),
    // 纯动作项，没有值，仅用于标识“重新解包 Mesa 驱动”这一条设置
    DebugReinstallMesa(Debug, "ReinstallMesa"),
    // 纯动作项，没有值，仅用于标识“重新解包容器组件”这一条设置
    DebugReextractWinComponents(Debug, "ReextractWinComponents"),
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
    /** 容器当前安装的 DirectDraw 封装，取值同 {@link #ContainerGraphicsDdrawWrapper}。 */
    ContainerInstalledDdrawWrapper(ContainerInstalled, "DdrawWrapper"),
    /**
     * 上一次由本应用写进前缀的 wined3d 设置快照，形如 {@code "0|0|0"}。
     * <p>顺序是着色器模型上限、强制采样数、FFP 是否走 HLSL。启动时拿前缀里的实际值
     * 和它比：一致说明没被外部改过，按设置页同步；不一致说明用户导入过 {@code .reg}
     * 或手工改过，反过来把实际值同步进设置页，不覆盖。</p>
     */
    ContainerInstalledWined3dSnapshot(ContainerInstalled, "Wined3dSnapshot", v("")),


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

    /**
     * 性能监控页的分节标题：宿主自己画的那一层。
     * <p>
     * 页面里装的是两套互不相干的叠加层 —— 宿主叠在容器画面上的，和 MangoHud 画在
     * 游戏窗口里的。不分节时三行 MangoHud 卡在「总开关」与「显示项」中间，
     * 读起来像是同一组设置。
     * </p>
     */
    LabelHostHud(Label, "HostHud"),
    /** 性能监控页的分节标题：MangoHud 自己画的那一层（含启动用的包装器）。 */
    LabelMangohudHud(Label, "MangohudHud"),
    /** 总设置「杂项」分组的标题（光标主题 / 光标大小 / 鼠标灵敏度）。 */
    LabelGeneralMisc(Label, "GeneralMisc"),
    LabelGeneralInput(Label, "GeneralInput"),
    LabelMIDI(Label, "MIDI"),
    // 纯动作项：打开「要加载哪些音色库」的多选对话框（本身没有值，
    // 勾选结果写在 ContainerAudioMIDISoundFont 上）。
    // 音色库文件的导入/删除不在这里 —— 那是全局的事，入口在设置主页的「MIDI 音色库管理」。
    LabelMIDISoundfontList(LabelMIDI, "SoundfontList"),
    LabelVulkan(Label, "Vulkan"),
    LabelVulkanChoose(LabelVulkan, "Choose"),
    LabelVulkanAdrenoTools(LabelVulkan, "AdrenoTools"),
    LabelVulkanAdrenoToolsChoose(LabelVulkanAdrenoTools, "Choose"),
    LabelVulkanConfig(LabelVulkan, "Config"),
    LabelOpenGL(Label, "OpenGL"),
    LabelOpenGLChoose(LabelOpenGL, "Choose"),
    LabelOpenGLInfo(LabelOpenGL, "Info"),
    LabelOpenGLConfig(LabelOpenGL, "Config"),
    LabelDirectXWrapper(Label, "DirectXWrapper"),
    LabelDirectXWrapper8_11(LabelDirectXWrapper, "8_11"),
    LabelDirectXWrapper8_11Choose(LabelDirectXWrapper8_11, "Choose"),
    /** DXVK 那一层的「设置」入口，点开是帧率、显存、排队帧数、隐藏 GPU 等次要选项。 */
    LabelDirectXWrapper8_11Settings(LabelDirectXWrapper8_11, "Settings"),
    LabelDirectXWrapper12(LabelDirectXWrapper, "12"),
    LabelDirectXWrapper12Choose(LabelDirectXWrapper12, "Choose"),
    /** VKD3D 那一层的「设置」入口。 */
    LabelDirectXWrapper12Settings(LabelDirectXWrapper12, "Settings"),
    /** WineD3D 主体下的「设置」入口（wined3d 模式不显示版本行，只有这一个）。 */
    LabelWined3dSettings(LabelDirectXWrapper, "Wined3dSettings"),
    LabelWine(Label, "Wine"),
    LabelWineChoose(LabelWine, "Choose"),
    /** 「虚拟时间」那一行的行键（值在 {@link #ContainerTimeOffset}）。 */
    LabelWineTimeChoose(LabelWine, "TimeChoose"),
    LabelBox64(Label, "Box64"),
    LabelBox64Choose(LabelBox64, "Choose"),
    LabelBox64ManagePresets(LabelBox64, "ManagePresets"),
    /** Box64 配置文件（box64rc）管理页入口。 */
    LabelBox64ManageRunControlFiles(LabelBox64, "ManageRunControlFiles"),
    LabelFEX(Label, "FEX"),
    /** 模拟设置页的分节标题：64 位一段、32 位一段，做法同图形页的「图形驱动 / DirectX」。 */
    LabelEmulator64(Label, "Emulator64"),
    LabelEmulator32(Label, "Emulator32"),
    /** 模拟设置页的第三段：两层共用的预设（FEX 一份、Box64 一份）。 */
    LabelEmulatorPresets(Label, "EmulatorPresets"),
    LabelFEXChoose(LabelFEX, "Choose"),
    LabelFEXManagePresets(LabelFEX, "ManagePresets"),
    LabelBox64Ec(LabelFEX, "Box64Ec"),
    LabelBox64EcChoose(LabelBox64Ec, "Choose"),
    LabelWowBox64(LabelFEX, "WowBox64"),
    LabelWowBox64Choose(LabelWowBox64, "Choose"),
    LabelEnvVars(Label, "EnvVars"),
    LabelDrives(Label, "Drives"),
    // 纯动作项：打开「Wine 函数库」页（选择结果写在 ContainerWinComponents 上）
    LabelWinComponents(Label, "WinComponents"),
    LabelWallpaper(Label, "Wallpaper"),
    LabelOverlayProfiles(Label, "OverlayProfiles"),
    LabelRegistryEditor(Label, "RegistryEditor"),

    /** 调试设置页的分组标题（日志 / 工具 / 维护）。纯标题，没有值，也不产生卡片。 */
    LabelDebugLogging(Label, "DebugLogging"),
    LabelDebugTools(Label, "DebugTools"),
    LabelDebugMaintenance(Label, "DebugMaintenance"),

    /** 容器设置 - 音频页的分组标题。 */
    LabelAudioSound(Label, "AudioSound"),

    /** 容器设置 - 图形页的分组标题。 */
    LabelGraphicsDriver(Label, "GraphicsDriver"),
    /** 图形驱动里的 Vulkan 插件分节（不稳定，仅 wrapper 驱动显示）。 */
    LabelGraphicsVulkanPlugins(Label, "GraphicsVulkanPlugins"),
    LabelGraphicsDirectX(Label, "GraphicsDirectX"),
    LabelGraphicsSpoof(Label, "GraphicsSpoof");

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
