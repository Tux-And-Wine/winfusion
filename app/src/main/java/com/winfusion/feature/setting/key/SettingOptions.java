package com.winfusion.feature.setting.key;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 预设的设置项类，包含一些有预设值的设置项枚举。
 */
public final class SettingOptions {

    private SettingOptions() {

    }

    /**
     * 显示方向设置项枚举。
     */
    public enum DisplayOrientation implements Option<String> {
        Landscape("landscape"),
        Portrait("portrait");

        private final String v;

        DisplayOrientation(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static DisplayOrientation from(@NonNull String v) {
            for (DisplayOrientation o : DisplayOrientation.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of DisplayOrientation: " + v);
        }
    }

    /**
     * 显示缩放模式设置项枚举。
     */
    public enum DisplayScalingMode implements Option<String> {
        Fit("fit"),
        Original("original"),
        Stretch("stretch");

        private final String v;

        DisplayScalingMode(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static DisplayScalingMode from(@NonNull String v) {
            for (DisplayScalingMode o : DisplayScalingMode.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of DisplayScalingMode: " + v);
        }
    }

    /**
     * 显示渲染后端设置项枚举。
     */
    public enum DisplayRendererBackend implements Option<String> {
        PixmanRenderer("pixman"),
        OpenGLESRenderer("gles");

        private final String v;

        DisplayRendererBackend(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static DisplayRendererBackend from(@NonNull String v) {
            for (DisplayRendererBackend o : DisplayRendererBackend.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of DisplayRendererBackend: " + v);
        }
    }

    /**
     * 容器里点开的链接怎么处理。
     * <p>
     * 容器里本来就没有浏览器，所以「不打开」等于把这个功能禁掉；而「每次询问」是唯一一个
     * 不替用户做决定的选项（点一下就跳出 App 挺突然的）。三者都只是「宿主怎么响应」，
     * 与容器本身无关，所以它是总设置而不是容器设置。
     * </p>
     */
    public enum OpenLinkAction implements Option<String> {
        /** 每次询问：弹确认框，用户点了才拉起浏览器。 */
        Ask("ask"),
        /** 直接用安卓浏览器打开。 */
        Browser("browser"),
        /** 不打开，只记日志。 */
        Never("never");

        /** 默认与兜底值（见 GlobalSettingsConfig.getOpenLinkAction 的容错分支）。 */
        public static final OpenLinkAction DEFAULT = Ask;

        private final String v;

        OpenLinkAction(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static OpenLinkAction from(@NonNull String v) {
            for (OpenLinkAction o : OpenLinkAction.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of OpenLinkAction: " + v);
        }
    }

    /**
     * PulseAudio 音频后端设置项枚举。
     */
    public enum AudioBackend implements Option<String> {
        AAudio("aaudio"),
        OpenSLES("opensles");

        private final String v;

        AudioBackend(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static AudioBackend from(@NonNull String v) {
            for (AudioBackend o : AudioBackend.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of AudioBackend: " + v);
        }
    }

    /**
     * 容器音频通路。
     * <p>
     * 与 {@link AudioBackend} 是两件事：{@code AudioBackend} 只在 pulse 这条路上决定守护进程
     * 用哪个 sink 模块（AAudio / OpenSLES）；选了 {@link #AAudio} 之后，wine 的渲染不再经过
     * 守护进程，{@code AudioBackend} 也就不参与。
     * <p>
     * 唯一的例外是 MIDI：合成器（fluidsynth）自己没有 AAudio 后端，所以 MIDI 输出选了
     * {@code pulseaudio} 时仍会为它单独起一个守护进程；wine 自己的渲染照旧走 {@link #AAudio}。
     * </p>
     */
    public enum AudioPath implements Option<String> {
        /** 容器内起 PulseAudio 守护进程，Wine 用 winepulse.drv。 */
        Pulse("pulse"),
        /**
         * 不起守护进程，Wine 用 wineaaudio.drv，由它把渲染缓冲直接喂给 AAudio。
         * <p>
         * 输出设备变化由驱动自己跟：AAudio 在拔耳机、切 A2DP 时报
         * {@code AAUDIO_ERROR_DISCONNECTED}，驱动从自己的线程把流重开到新的默认设备上，
         * 播放接着走，不需要重启容器。
         * </p>
         */
        AAudio("aaudio");

        private final String v;

        AudioPath(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static AudioPath from(@NonNull String v) {
            // 旧版本把这条通路叫 "alsa"（当时走的是 ALSA 插件），存下来的值要能平滑迁到 AAudio
            if (Objects.equals("alsa", v))
                return AAudio;
            for (AudioPath o : AudioPath.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of AudioPath: " + v);
        }
    }

    /**
     * 手柄输入走哪条 Windows API 通道。
     * <p>
     * 由 wine 侧 {@code wf_gamepad_api_enabled()} 决定：{@code xinput} 只经 XInput 暴露、
     * {@code dinput} 只经 DirectInput 暴露、{@code both} 两条都暴露、{@code none} 把
     * winfusion 手柄整体关掉（游戏连"有手柄"都看不到，失控时用它）。
     * </p>
     * <p>
     * 默认 {@code both} 与 wine 侧「变量缺失或不认识」时的行为一致，所以没配过这一项的
     * 容器表现不变。值最终以环境变量 {@code WINFUSION_GAMEPAD_API} 传给 wine。
     * </p>
     */
    public enum GamepadApi implements Option<String> {
        /** 两条通道都开（默认）。 */
        Both("both"),
        /** 只经 XInput 暴露。 */
        Xinput("xinput"),
        /** 只经 DirectInput 暴露。 */
        Dinput("dinput"),
        /** 一条都不开。 */
        None("none");

        /** 没配过时的取值，与 wine 侧的兜底一致。 */
        @NonNull
        public static final GamepadApi DEFAULT = Both;

        private final String v;

        GamepadApi(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /**
         * 把配置里的字符串还原成枚举。
         * <p>
         * 非法值（老容器里手工写错过、或者干脆没有这一项）一律退回
         * {@link #DEFAULT}：宁可"两条都开"也不要让容器因为没有手柄选项而起不来。
         * </p>
         */
        @NonNull
        public static GamepadApi from(@NonNull String v) {
            for (GamepadApi o : GamepadApi.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return DEFAULT;
        }
    }

    /**
     * wined3d 命令流多线程（CSMT）。
     * <p>
     * 写的是 {@code HKCU\Software\Wine\Direct3D} 的 {@code csmt}，wine 按位解释：
     * {@code 0x1} 开启多线程命令流、{@code 0x2} 强制串行化。默认值就是 {@code 1}（开启）。
     * </p>
     */
    public enum Wined3dCsmt implements Option<String> {
        /** 关：命令流单线程，出问题时的第一档回退。 */
        Off("0"),
        /** 开：wine 的默认值。 */
        On("1"),
        /** 开 + 强制串行化：最保守的一档，慢但排错容易。 */
        OnSerialize("3");

        private final String v;

        Wined3dCsmt(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static Wined3dCsmt from(@NonNull String v) {
            for (Wined3dCsmt o : Wined3dCsmt.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return On;
        }
    }

    /**
     * wined3d 渲染器（{@code renderer}）。
     * <p>
     * 只在用 Wine 自带的 wined3d 时有意义（{@code DirectX} 包装器选了 {@code builtin}）；
     * DXVK / VKD3D 是原生 DLL，不读这一项。
     * </p>
     */
    public enum Wined3dRenderer implements Option<String> {
        /** 不写注册表，由 wined3d 自己挑（默认先试 Vulkan，退回 OpenGL）。 */
        Auto("auto"),
        OpenGL("gl"),
        Vulkan("vulkan"),
        /** 关掉 3D：{@code gdi} 与 {@code no3d} 同义。 */
        No3D("gdi");

        private final String v;

        Wined3dRenderer(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static Wined3dRenderer from(@NonNull String v) {
            for (Wined3dRenderer o : Wined3dRenderer.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return Auto;
        }
    }

    /**
     * wined3d 的 GLSL 着色器后端（{@code shader_backend}）。
     * <p>
     * wine 10 里只剩两个合法值：{@code glsl}（wine 自己把 DXBC 编成 GLSL）与
     * {@code glsl-vkd3d}（交给 vkd3d-shader 编）。以前的 {@code UseGLSL} 选项已被它取代。
     * </p>
     */
    public enum Wined3dShaderBackend implements Option<String> {
        /** 不写注册表，由 wined3d 自己挑。 */
        Auto("auto"),
        Glsl("glsl"),
        GlslVkd3d("glsl-vkd3d");

        private final String v;

        Wined3dShaderBackend(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static Wined3dShaderBackend from(@NonNull String v) {
            for (Wined3dShaderBackend o : Wined3dShaderBackend.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return Auto;
        }
    }

    /**
     * 严格着色器数学（{@code strict_shader_math}，DWORD）。
     * <p>
     * 打开后按 IEEE 规则算 shader 里的浮点（不做快速近似），少数依赖精确结果的老程序
     * 才不会算歪；关掉则快一些。
     * </p>
     */
    public enum Wined3dStrictShaderMath implements Option<String> {
        /** 不写注册表，wine 默认关闭。 */
        Auto("auto"),
        On("1"),
        Off("0");

        private final String v;

        Wined3dStrictShaderMath(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static Wined3dStrictShaderMath from(@NonNull String v) {
            for (Wined3dStrictShaderMath o : Wined3dStrictShaderMath.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return Auto;
        }
    }

    /**
     * 容器报告给程序的 Windows 版本（{@code HKCU\Software\Wine\Version}）。
     * <p>
     * 取值必须是 wine {@code ntdll/version.c} 的 {@code version_names} 表里原样存在的名字，
     * 写错一个字母 wine 会直接忽略并退回默认的 win10。
     * </p>
     * <p>
     * 那张表有 27 条，其中 7 条是别名（{@code win2k} / {@code nt2k} / {@code nt2000} 都等于
     * NT2K，{@code winvista}、{@code win2k8}、{@code win2k8r2}、{@code win2k3} 同理）。
     * 这里按版本去重，每个版本只留一个规范名，顺序沿用 wine 表里的先后。
     * </p>
     */
    public enum WindowsVersion implements Option<String> {
        /** 不写注册表，wine 默认 win10。 */
        Auto("auto"),
        Win20("win20"),
        Win30("win30"),
        Win31("win31"),
        Win95("win95"),
        Win98("win98"),
        WinMe("winme"),
        Nt351("nt351"),
        Nt40("nt40"),
        /** 别名 {@code win2000} / {@code win2k} / {@code nt2000} 等价。 */
        Win2000("win2000"),
        WinXp("winxp"),
        WinXp64("winxp64"),
        /** 别名 {@code win2k3} 等价。 */
        Win2003("win2003"),
        /** 别名 {@code winvista} 等价。 */
        Vista("vista"),
        /** 别名 {@code win2k8} 等价。 */
        Win2008("win2008"),
        /** 别名 {@code win2k8r2} 等价。 */
        Win2008R2("win2008r2"),
        Win7("win7"),
        Win8("win8"),
        Win81("win81"),
        Win10("win10"),
        Win11("win11");

        private final String v;

        WindowsVersion(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static WindowsVersion from(@NonNull String v) {
            for (WindowsVersion o : WindowsVersion.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return Auto;
        }
    }

    /**
     * DirectInput 的鼠标锁定行为（{@code HKCU\Software\Wine\DirectInput\MouseWarpOverride}）。
     * <p>
     * wine 只认 {@code disable} 与 {@code force} 两个值，其余一律按「启用」处理
     * （见 {@code dlls/dinput/mouse.c}），所以这里只有这三档加一个「不写」。
     * </p>
     */
    public enum MouseWarp implements Option<String> {
        /** 不写注册表，wine 默认启用鼠标锁定。 */
        Auto("auto"),
        /** 启用：独占时把光标锁在窗口内。 */
        Enable("enable"),
        /** 禁用：全屏游戏里光标跑出窗口时用。 */
        Disable("disable"),
        /** 强制：即使程序没要求独占也锁住光标。 */
        Force("force");

        private final String v;

        MouseWarp(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static MouseWarp from(@NonNull String v) {
            for (MouseWarp o : MouseWarp.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return Auto;
        }
    }

    /**
     * DXVK 的日志等级，直接对应 {@code DXVK_LOG_LEVEL} 的取值。
     * <p>
     * 值就是 DXVK 认的那几个词，界面上也原样显示：这一项的意义是"注进去的那个字符串"，
     * 翻译成中文反而对不上 dxvk.conf 与官方文档。默认 {@link #None} ——
     * DXVK 自己默认是 info，会往游戏目录里写 dxvk.log，没人会去看那份文件。
     * </p>
     */
    public enum DxvkLogLevel implements Option<String> {
        /** 不输出任何 DXVK 日志。 */
        None("none"),
        /** 只输出错误。 */
        Error("error"),
        /** 错误与警告。 */
        Warn("warn"),
        /** DXVK 的默认等级。 */
        Info("info"),
        /** 最详细，出问题时才开。 */
        Debug("debug");

        private final String v;

        DxvkLogLevel(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /**
         * 解析取值。认不出来的值一律回落到 {@link #None}：环境变量最终交给 DXVK，
         * 写错一个字母它就会用默认的 info，与其让它悄悄写日志，不如按"关"处理。
         */
        @NonNull
        public static DxvkLogLevel from(@NonNull String v) {
            for (DxvkLogLevel o : DxvkLogLevel.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return None;
        }
    }

    /**
     * winfusion WSI 的日志等级，直接对应 {@code WF_WSI_LOG_LEVEL} 的取值。
     * <p>
     * 读它的是 rootfs 里 {@code libvulkan_wrapper.so} 的 winfusion wayland 后端
     * （bionic-rootfs 的 projects/bionic-vulkan-wrapper，补丁 0018）。这一项是
     * Vulkan Wrapper 专属：选了 mesa 驱动包，启动时干脆不注入这个变量（见 LaunchPlan
     * 第 7 节）。取值原样显示，同 DXVK 那一项的理由：这一项的意义是"注进去的那个字符串"。
     * </p>
     */
    public enum WsiLogLevel implements Option<String> {
        /** 不输出。默认。 */
        None("none"),
        /** 只有失败路径：缓冲导入失败、swapchain 建不出来、格式不支持。 */
        Error("error"),
        /** 再加一次性事件：wsi 初始化、surface 与 swapchain 的建立和销毁汇总。 */
        Info("info"),
        /** 再加逐帧轨迹：acquire / present 每帧一行，只在现场追帧率时用。 */
        Trace("trace");

        private final String v;

        WsiLogLevel(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /**
         * 解析取值。认不出来的按 {@link #None} 处理，与 DXVK 那一项同理：这些行走的是
         * wine 的 stderr，落到 /sdcard 上的 FUSE 文件，宁可少写也不要按最啰嗦的档刷盘。
         */
        @NonNull
        public static WsiLogLevel from(@NonNull String v) {
            for (WsiLogLevel o : WsiLogLevel.values())
                if (Objects.equals(o.v, v.trim()))
                    return o;
            return None;
        }
    }

    /**
     * 容器列表的展示方式。
     * <p>
     * 两种都留着：图标视图一屏放得多，列表视图每行能多带一行详情（Wine 版本、创建时间），
     * 容器数量多了以后按名字找反而更快。这是纯界面偏好，存在全局设置里，对所有容器生效。
     * </p>
     */
    public enum ContainerLayout implements Option<String> {
        /** 图标视图：网格排布。 */
        Grid("grid"),
        /** 列表视图：每行一个容器。 */
        List("list");

        private final String v;

        ContainerLayout(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        @NonNull
        public static ContainerLayout from(@NonNull String v) {
            for (ContainerLayout o : ContainerLayout.values())
                if (Objects.equals(o.v, v))
                    return o;
            throw new IllegalArgumentException("Not enum of ContainerLayout: " + v);
        }
    }

    /**
     * 容器里的服务档位。
     *
     * <p>取值与 {@code system.reg} 里 {@code Services\<名字>\Start} 的对应关系见
     * {@link com.winfusion.core.registry.WineRegistryConfigurator#applyServiceStartTypes}：
     * 正常照原样（3 手动 / 2 自动），基本与激进把那一批服务写成 4（禁用），
     * 激进连 nsiproxy / MSIServer / FontCache 一起关，并在启动时把 services.exe 收掉。</p>
     */
    public enum ServicesLevel implements Option<String> {
        /** 正常：把清单里那些服务写回 wine 建前缀时的默认值（3 / 2）。 */
        Normal("normal"),
        /** 基本：关掉与游戏无关的那批常驻服务，保留驱动与 MSI 相关。 */
        Essential("essential"),
        /** 激进：全部关掉，并把已经起来的 services.exe 杀掉。 */
        Aggressive("aggressive");

        private final String v;

        ServicesLevel(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /**
         * 取值转枚举。空串、老配置里没有这个键时都落到 {@link #Normal}。
         */
        @NonNull
        public static ServicesLevel from(@Nullable String v) {
            if (v != null)
                for (ServicesLevel o : ServicesLevel.values())
                    if (Objects.equals(o.v, v.trim()))
                        return o;
            return Normal;
        }
    }

    /**
     * Wine 的同步方式。
     *
     * <p>决定启动时注入哪条环境变量：esync 写 {@code WINEESYNC=1}，ntsync 写
     * {@code WINENTSYNC=1}，wineserver 两个都不写。两条同步变量互斥，不能同时出现。</p>
     */
    public enum WineSync implements Option<String> {
        /** 使用 esync。 */
        Esync("esync"),
        /** 使用 ntsync。 */
        Ntsync("ntsync"),
        /** 不写同步变量，由 wineserver 自己处理。 */
        Wineserver("wineserver");

        /** 没配过时的取值：保持旧默认（WINEESYNC=1）。 */
        @NonNull
        public static final WineSync DEFAULT = Esync;

        private final String v;

        WineSync(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /** 取值转枚举。空串、手改坏了的字符串都退回 {@link #DEFAULT}。 */
        @NonNull
        public static WineSync from(@Nullable String v) {
            if (v != null)
                for (WineSync o : WineSync.values())
                    if (Objects.equals(o.v, v.trim()))
                        return o;
            return DEFAULT;
        }
    }

    /**
     * 应用界面的深浅色模式。
     *
     * <p>三档：跟随系统 / 固定浅色 / 固定深色。不提供「省电时自动」与「按日出日落自动」——
     * 那两档会让界面在用户没动的时刻自己变色，出了问题也说不清是哪一环。</p>
     */
    public enum DarkMode implements Option<String> {
        /** 跟随系统设置。 */
        FollowSystem("follow_system"),
        /** 固定浅色。 */
        Light("light"),
        /** 固定深色。 */
        Dark("dark");

        private final String v;

        DarkMode(@NonNull String v) {
            this.v = v;
        }

        @NonNull
        @Override
        public String option() {
            return v;
        }

        /**
         * 取值转枚举。空串、老配置里没有这个键时都落到 {@link #FollowSystem}。
         */
        @NonNull
        public static DarkMode from(@Nullable String v) {
            if (v != null)
                for (DarkMode o : DarkMode.values())
                    if (Objects.equals(o.v, v.trim()))
                        return o;
            return FollowSystem;
        }
    }
}
