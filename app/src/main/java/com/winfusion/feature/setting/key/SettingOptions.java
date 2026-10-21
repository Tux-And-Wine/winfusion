package com.winfusion.feature.setting.key;

import androidx.annotation.NonNull;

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
}
