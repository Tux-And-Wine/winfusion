package com.winfusion.feature.gst;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code gst-inspect-1.0} 输出解析器。
 * <p>
 * 无参数运行 gst-inspect-1.0 时，每个特性占一行，形如：
 * </p>
 * <pre>
 * vpx:  vp8dec: On2 VP8 Decoder
 * typefindfunctions: audio/x-wav: wav
 * vulkan:  vulkandeviceprovider (GstDeviceProviderFactory)
 * Total count: 159 plugins, 1024 features
 * </pre>
 * <p>
 * 三行的共同点是「插件名: 特性名…」，差别只在分隔符后的内容（描述 / 扩展名 /
 * 括号里的类型名）。所以这里不写死单一正则，而是按第一个冒号切出插件名、
 * 再在剩余部分切出特性名，对三种形态都成立；同时靠「两个名字都必须是
 * 不含空白与括号的单词」这一约束把 {@code Total count: ...}（bionic 下一定是
 * 英文）这类汇总行排除掉。
 * </p>
 * <p>
 * 特性名之后的内容整体留作描述（第二行是扩展名、第三行是括号里的工厂类型），
 * 列表展示与搜索都用得上。想看得更细时对单个特性名再跑一次
 * {@code gst-inspect-1.0 <特性名>}，就能拿到 Factory Details 等完整信息。
 * </p>
 */
public final class GstInspectParser {

    /** gst-inspect 在非 TTY 下默认不着色，但传了 {@code --color} 时会有 ANSI 序列。 */
    private static final Pattern ANSI_PATTERN = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");

    private static final String BLACKLIST_HEADING_PREFIX = "Blacklisted";
    private static final String TOTAL_COUNT_PREFIX = "Total count";

    private GstInspectParser() {
    }

    /**
     * 插件清单：插件名 → 特性列表（保持 gst-inspect 的输出顺序）。
     */
    public record Catalogue(@NonNull Map<String, List<GstFeature>> featuresByPlugin,
                            int pluginCount, int featureCount) {
    }

    /**
     * 解析「列出全部插件」的输出。
     *
     * @param lines 命令输出（stdout/stderr 混排）
     * @return 插件名到特性列表的映射；无法识别的内容直接忽略
     */
    @NonNull
    public static Catalogue parseFeatures(@NonNull List<String> lines) {
        LinkedHashMap<String, List<GstFeature>> features = new LinkedHashMap<>();
        int featureCount = 0;

        for (String raw : lines) {
            String line = stripAnsi(raw);
            if (line.isEmpty() || Character.isWhitespace(line.charAt(0)))
                continue;
            if (line.startsWith(TOTAL_COUNT_PREFIX) || line.startsWith(BLACKLIST_HEADING_PREFIX))
                continue;

            int firstColon = line.indexOf(':');
            if (firstColon <= 0)
                continue;
            String pluginName = line.substring(0, firstColon).trim();
            if (!isBareToken(pluginName))
                continue;

            String rest = line.substring(firstColon + 1).trim();
            if (rest.isEmpty())
                continue;
            GstFeature feature = extractFeature(rest);
            if (feature == null)
                continue;

            features.computeIfAbsent(pluginName, key -> new ArrayList<>()).add(feature);
            featureCount++;
        }

        for (Map.Entry<String, List<GstFeature>> entry : features.entrySet())
            entry.setValue(Collections.unmodifiableList(entry.getValue()));
        return new Catalogue(Collections.unmodifiableMap(features), features.size(), featureCount);
    }

    /**
     * 解析 {@code gst-inspect-1.0 --print-blacklist} 的输出。
     *
     * @param lines 命令输出
     * @return 黑名单条目（无法识别时为空列表，调用方仍可展示原始文本）
     */
    @NonNull
    public static List<String> parseBlacklist(@NonNull List<String> lines) {
        ArrayList<String> names = new ArrayList<>();
        boolean inSection = false;

        for (String raw : lines) {
            String line = stripAnsi(raw).trim();
            if (line.isEmpty()) {
                if (inSection)
                    break;
                continue;
            }
            if (line.startsWith(BLACKLIST_HEADING_PREFIX)) {
                inSection = true;
                continue;
            }
            if (!inSection)
                continue;
            if (line.startsWith(TOTAL_COUNT_PREFIX))
                continue;
            if (!isBareToken(line))
                break;
            names.add(line);
        }
        return names;
    }

    /**
     * 切出特性名与描述：优先按第二个冒号切（{@code checksumsink: Checksum sink}），
     * 没有第二个冒号时按第一个空白切，空白之后的内容同样算描述
     * （对应 {@code alsadeviceprovider (GstDeviceProviderFactory)} 这种形态）。
     *
     * @return 特性；特性名不是「不含空白与括号的单词」时返回 null（说明这行不是特性行）
     */
    @Nullable
    private static GstFeature extractFeature(@NonNull String rest) {
        int secondColon = rest.indexOf(':');
        String name;
        String description;
        if (secondColon > 0) {
            name = rest.substring(0, secondColon).trim();
            description = rest.substring(secondColon + 1).trim();
        } else {
            int whitespace = indexOfWhitespace(rest);
            if (whitespace < 0) {
                name = rest;
                description = "";
            } else {
                name = rest.substring(0, whitespace);
                description = rest.substring(whitespace + 1).trim();
            }
        }
        return isBareToken(name) ? new GstFeature(name, description) : null;
    }

    private static int indexOfWhitespace(@NonNull String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i)))
                return i;
        }
        return -1;
    }

    /**
     * 判断是否为不含空白、括号与逗号的单词，用于剔除汇总行与说明性文本。
     */
    private static boolean isBareToken(@NonNull String text) {
        if (text.isEmpty())
            return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '(' || c == ')' || c == ',')
                return false;
        }
        return true;
    }

    /**
     * 去掉 ANSI 颜色序列（无 ESC 字符时直接原样返回，避免正则开销）。
     */
    @NonNull
    public static String stripAnsi(@NonNull String line) {
        if (line.indexOf('\u001B') < 0)
            return line;
        return ANSI_PATTERN.matcher(line).replaceAll("");
    }
}
