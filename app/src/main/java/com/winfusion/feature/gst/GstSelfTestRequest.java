package com.winfusion.feature.gst;

import androidx.annotation.NonNull;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次解码自检的输入参数。
 * <p>
 * 五项都可以由开发者填写，全部留空即「全自动」：
 * </p>
 * <ul>
 *   <li>{@code videoDecoder} / {@code audioDecoder} —— 指定视频、音频解码器，填<b>元素名</b>
 *       （如 {@code avdec_h264}、{@code vp9dec}、{@code avdec_aac}）。playbin 的解码器由
 *       decodebin 自动挑选，没有任何「指定解码器」的属性，官方给的干预入口是
 *       {@code GST_PLUGIN_FEATURE_RANK}：查 libgstreamer 源码，{@code gstpluginfeature.c} 的
 *       {@code _priv_gst_plugin_feature_rank_initialize()}（{@code gst.c} 在
 *       {@code gst_init} 里调用）按 {@code 名字:档位} 逐条设置 rank，
 *       {@code parse_feature_rank()} 接受数字或 {@code NONE/MARGINAL/SECONDARY/PRIMARY/MAX}，
 *       而 decodebin 侧按 {@code gst_plugin_feature_rank_compare_func()} 的 rank 降序取第一个
 *       能处理该流的工厂。所以这里把填写的元素名一律提到 {@code MAX}，让它稳定压过默认候选。
 *       </li>
 *   <li>{@code debug} —— {@code GST_DEBUG} 的原始值，既支持纯级别
 *       （{@code 1}~{@code 7}），也支持按分类过滤（{@code vpx*:6}、
 *       {@code GST_VIDEO_DECODER:5,oggdemux:6}），后者正是「快速定位某个插件」的用法。</li>
 *   <li>{@code featureRank} —— {@code GST_PLUGIN_FEATURE_RANK} 的原文，用于上面两个字段表达不了的
 *       情况（例如 {@code vp9dec:NONE} 把某个解码器踢出候选）。</li>
 * </ul>
 * <p>
 * 视频/音频都接到 fake sink，不启动图形环境；具体用哪个 sink 由
 * {@link GstCommands#defaultSinkSpec(boolean)} 按 rootfs 里有没有 debugutilsbad 决定，
 * 不需要开发者填。
 * </p>
 */
public record GstSelfTestRequest(@NonNull String filePath,
                                 @NonNull String videoDecoder,
                                 @NonNull String audioDecoder,
                                 @NonNull String debug,
                                 @NonNull String featureRank) {

    /** {@code GST_DEBUG} 环境变量名。 */
    static final String ENV_DEBUG = "GST_DEBUG";

    /** {@code GST_PLUGIN_FEATURE_RANK} 环境变量名。 */
    static final String ENV_FEATURE_RANK = "GST_PLUGIN_FEATURE_RANK";

    /**
     * 指定解码器时提交的档位。
     * <p>
     * {@code MAX} 在 gst 里就是 {@code G_MAXINT}，比任何插件自带的档位都高，
     * 足以让 decodebin 优先选中它。
     * </p>
     */
    private static final String DECODER_RANK = "MAX";

    public GstSelfTestRequest {
        filePath = filePath.trim();
        videoDecoder = videoDecoder.trim();
        audioDecoder = audioDecoder.trim();
        debug = debug.trim();
        featureRank = featureRank.trim();
    }

    /**
     * 本次自检需要追加的环境变量（只包含真正有值的项）。
     */
    @NonNull
    public Map<String, String> environment() {
        HashMap<String, String> env = new HashMap<>();
        if (!debug.isEmpty())
            env.put(ENV_DEBUG, debug);
        String rank = buildFeatureRank(videoDecoder, audioDecoder, featureRank);
        if (!rank.isEmpty())
            env.put(ENV_FEATURE_RANK, rank);
        return env;
    }

    /**
     * 合并出 {@code GST_PLUGIN_FEATURE_RANK} 的取值：「解码器:MAX」在前，
     * 开发者手写的原文在后。
     * <p>
     * 顺序有实际意义：gst 按顺序对每条调用 {@code set_rank()}，同名项后写的生效，
     * 所以手写原文优先于两个解码器字段（也便于把自动提升的档位再压回去）。
     * {@link LinkedHashMap} 保证输出顺序稳定，日志头里看到的取值就是进程真正收到的取值。
     * </p>
     */
    @NonNull
    static String buildFeatureRank(@NonNull String videoDecoder,
                                   @NonNull String audioDecoder,
                                   @NonNull String explicit) {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        putDecoder(entries, videoDecoder);
        putDecoder(entries, audioDecoder);
        for (String token : explicit.split(",")) {
            String item = token.trim();
            int colon = item.indexOf(':');
            // 格式已由界面校验；这里只兜底跳过写坏的项，避免拼出 gst 解析不了的值
            if (colon <= 0 || colon == item.length() - 1)
                continue;
            entries.put(item.substring(0, colon).trim(), item.substring(colon + 1).trim());
        }

        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            if (builder.length() > 0)
                builder.append(',');
            builder.append(entry.getKey()).append(':').append(entry.getValue());
        }
        return builder.toString();
    }

    private static void putDecoder(@NonNull Map<String, String> entries, @NonNull String name) {
        if (!name.isEmpty())
            entries.put(name, DECODER_RANK);
    }
}
