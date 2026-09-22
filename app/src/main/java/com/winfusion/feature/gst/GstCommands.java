package com.winfusion.feature.gst;

import android.net.Uri;

import androidx.annotation.NonNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * GStreamer 工具的命令构造。
 * <p>
 * 全部以 argv 形式给出，不经 shell；gst-launch 的 {@code video-sink=fakesink sync=false}
 * 之所以写成带空格的一个参数，是因为 gst-launch 会把命令行参数按「每个参数一个
 * token」的方式拼成管线描述（{@code gst_parse_launchv()} 会把参数里的空格转义，
 * 因此 {@code sync=false} 不会被当成 playbin 的属性，而是落到 sink 上，
 * 关闭时钟同步后解码不再按实时速度跑）。
 * </p>
 */
public final class GstCommands {

    /** 列出全部插件：首次会重建注册表缓存，给足时间。 */
    public static final long TIMEOUT_LIST_MS = 120_000;

    /** 查询单个插件/元素详情。 */
    public static final long TIMEOUT_INSPECT_MS = 60_000;

    /** 打印插件黑名单。 */
    public static final long TIMEOUT_BLACKLIST_MS = 60_000;

    /**
     * 解码自检的上限。
     * <p>
     * 给得比较宽：{@code GST_DEBUG=5} 以上光是打日志就会让同样的管线慢上若干倍，
     * 而自检随时可以用输出弹窗里的「停止」终止，不必靠超时兜底。
     * </p>
     */
    public static final long TIMEOUT_SELF_TEST_MS = 300_000;

    /** 提供 fakevideosink / fakeaudiosink 的插件文件名。 */
    private static final String DEBUGUTILSBAD_FILE_NAME = "libgstdebugutilsbad.so";

    /** debugutilsbad 提供的假视频 sink。 */
    private static final String DEBUG_VIDEO_SINK = "fakevideosink";

    /** debugutilsbad 提供的假音频 sink。 */
    private static final String DEBUG_AUDIO_SINK = "fakeaudiosink";

    /** 通用 fake sink，由 coreelements 提供。 */
    private static final String FALLBACK_SINK = "fakesink";

    /** 关掉时钟同步：不等时钟意味着解码尽快跑完，而不是按媒体时长慢慢播。 */
    private static final String NO_SYNC = " sync=false";

    private GstCommands() {
    }

    /**
     * 列出全部插件（无参数运行 gst-inspect-1.0）。
     */
    @NonNull
    public static List<String> listPlugins() {
        return List.of(GstEnvironment.getInspectBinary().toString());
    }

    /**
     * 打印插件黑名单。
     */
    @NonNull
    public static List<String> printBlacklist() {
        return List.of(GstEnvironment.getInspectBinary().toString(), "--print-blacklist");
    }

    /**
     * 查询单个插件或元素的详细信息。
     *
     * @param name 插件名（如 {@code vpx}）或元素名（如 {@code vp8dec}）
     */
    @NonNull
    public static List<String> inspect(@NonNull String name) {
        return List.of(GstEnvironment.getInspectBinary().toString(), name);
    }

    /**
     * 解码自检命令：playbin 播放指定文件，视频与音频都接到 fake sink。
     * <p>
     * sink 不开放给开发者填写：自检只关心解码能不能走通，输出有没有落到别处都会引入
     * 额外变量，取值统一由 {@link #defaultSinkSpec(boolean)} 决定。开发者要填的是
     * 解码器（见 {@link GstSelfTestRequest}），它经 {@code GST_PLUGIN_FEATURE_RANK} 生效。
     * {@code video-sink} / {@code audio-sink} 写成「元素 + 属性」的整段形式，
     * playbin 会把它当作一个 bin 描述来构建。
     * </p>
     *
     * @param request 自检参数
     */
    @NonNull
    public static List<String> selfTest(@NonNull GstSelfTestRequest request) {
        return List.of(
                GstEnvironment.getLaunchBinary().toString(),
                "playbin",
                "uri=" + Uri.fromFile(new File(request.filePath())),
                "video-sink=" + defaultSinkSpec(true),
                "audio-sink=" + defaultSinkSpec(false));
    }

    /**
     * 自检固定使用的 sink 取值。
     * <p>
     * {@code fakevideosink} / {@code fakeaudiosink} 属于 gst-plugins-bad 的
     * debugutilsbad 插件；rootfs 里没编这个插件时（实测内置 rootfs 就没有），
     * 回退到 coreelements 的 {@code fakesink}——playbin 会按流的类型把 video-sink /
     * audio-sink 各自接到对应的流上，路由依然正确。
     * </p>
     *
     * @param video true 取视频 sink，false 取音频 sink
     */
    @NonNull
    public static String defaultSinkSpec(boolean video) {
        if (hasDebugTestSinks())
            return (video ? DEBUG_VIDEO_SINK : DEBUG_AUDIO_SINK) + NO_SYNC;
        return FALLBACK_SINK + NO_SYNC;
    }

    /**
     * debugutilsbad 插件是否可用，即 {@code fakevideosink} / {@code fakeaudiosink} 能不能用。
     * <p>
     * 插件文件被重命名为 {@code .disabled} 时同样视为不可用，此时自检默认改用 fakesink。
     * </p>
     */
    public static boolean hasDebugTestSinks() {
        Path pluginDir = GstEnvironment.getPluginDir();
        return Files.isRegularFile(pluginDir.resolve(DEBUGUTILSBAD_FILE_NAME));
    }
}
