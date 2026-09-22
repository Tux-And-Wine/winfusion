package com.winfusion.feature.gst;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上次解析出来的插件清单缓存（{@code files/gst/catalogue.tsv}）。
 * <p>
 * 跑一次 {@code gst-inspect-1.0} 要先把整个注册表读进来（首次还要拉起
 * {@code gst-plugin-scanner} 扫描全部插件），是这一页最慢的一步。这里把
 * 「插件名 → 特性（含描述）」落盘，打开页面时先用缓存渲染出列表与搜索结果，
 * 真正的命令在后台跑完再覆盖，用户的观感是「秒开」。
 * </p>
 * <p>
 * 缓存只是字典：列表本身仍以现场扫描插件目录的结果为准，因此即使缓存里有
 * 已经删掉的插件、或缺少刚装上的插件，也不会显示出错的内容。
 * 任何读写失败都只记日志，不影响功能。
 * </p>
 */
public final class GstCatalogueCache {

    private static final String TAG = "GstCatalogueCache";

    private static final String FILE_NAME = "catalogue.tsv";

    /** 首行标记：格式一旦变化直接视为无效缓存（而不是解析出乱七八糟的东西）。 */
    private static final String HEADER = "#gst-catalogue-v1";

    private static final String SEPARATOR = "\t";

    private GstCatalogueCache() {
    }

    /**
     * 缓存文件路径（位于工具私有 HOME 目录内）。
     */
    @NonNull
    public static Path getCacheFile(@NonNull Context context) {
        return GstEnvironment.getHomeDir(context).resolve(FILE_NAME);
    }

    /**
     * 写入缓存。行格式：{@code 插件名 \t 特性名 \t 描述}。
     */
    public static void save(@NonNull Context context,
                            @NonNull GstInspectParser.Catalogue catalogue) {
        ArrayList<String> lines = new ArrayList<>();
        lines.add(HEADER);
        for (Map.Entry<String, List<GstFeature>> entry : catalogue.featuresByPlugin().entrySet()) {
            for (GstFeature feature : entry.getValue()) {
                lines.add(entry.getKey() + SEPARATOR + feature.getName() + SEPARATOR
                        + sanitize(feature.getDescription()));
            }
        }

        Path file = getCacheFile(context);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "Failed to write the plugin catalogue cache.", e);
        }
    }

    /**
     * 读取缓存。
     *
     * @return 缓存内容；文件不存在、格式不符或内容为空时返回 null
     */
    @Nullable
    public static GstInspectParser.Catalogue load(@NonNull Context context) {
        Path file = getCacheFile(context);
        List<String> lines;
        try {
            if (!Files.isRegularFile(file))
                return null;
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "Failed to read the plugin catalogue cache.", e);
            return null;
        }
        if (lines.isEmpty() || !HEADER.equals(lines.get(0).trim()))
            return null;

        LinkedHashMap<String, List<GstFeature>> features = new LinkedHashMap<>();
        int featureCount = 0;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty())
                continue;
            // 描述里可能有空格甚至制表符，所以只切前两段
            String[] parts = line.split(SEPARATOR, 3);
            if (parts.length < 2)
                continue;
            String pluginName = parts[0].trim();
            String featureName = parts[1].trim();
            if (pluginName.isEmpty() || featureName.isEmpty())
                continue;
            String description = parts.length > 2 ? parts[2].trim() : "";
            features.computeIfAbsent(pluginName, key -> new ArrayList<>())
                    .add(new GstFeature(featureName, description));
            featureCount++;
        }
        if (features.isEmpty())
            return null;

        for (Map.Entry<String, List<GstFeature>> entry : features.entrySet())
            entry.setValue(Collections.unmodifiableList(entry.getValue()));
        return new GstInspectParser.Catalogue(Collections.unmodifiableMap(features),
                features.size(), featureCount);
    }

    /**
     * 去掉会破坏行格式的字符（缓存是逐行文本，制表符与换行都不能出现）。
     */
    @NonNull
    private static String sanitize(@NonNull String text) {
        return text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
