package com.winfusion.feature.gst;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 一个 GStreamer 插件文件（{@code rootfs/usr/lib/gstreamer-1.0/libgst*.so}）。
 * <p>
 * 不可变对象：每次刷新都重新扫描生成新实例，避免复用旧状态。文件名与插件名的
 * 小写形式在构造时算好，供列表过滤使用（每敲一个字符都要比一遍全部插件）。
 * </p>
 */
public final class GstPluginFile {

    /** 文件规范名（始终以 {@code .so} 结尾，不带 {@code .disabled} 后缀），如 {@code libgstvpx.so}。 */
    private final String fileName;

    /** 插件名（去掉 {@code libgst} 前缀与 {@code .so} 后缀），如 {@code vpx}。 */
    private final String pluginName;

    /** 磁盘上该文件当前是否处于 {@code .so.disabled} 状态。 */
    private final boolean disabledOnDisk;

    /** gst-inspect 列出的特性；未匹配到（或工具不可用）时为空列表。 */
    private final List<GstFeature> features;

    /** 供搜索使用的小写文本（文件名 + 插件名）。 */
    private final String searchText;

    public GstPluginFile(@NonNull String fileName, @NonNull String pluginName,
                         boolean disabledOnDisk, @NonNull List<GstFeature> features) {
        this.fileName = fileName;
        this.pluginName = pluginName;
        this.disabledOnDisk = disabledOnDisk;
        this.features = Collections.unmodifiableList(features);
        this.searchText = (fileName + " " + pluginName).toLowerCase(Locale.ROOT);
    }

    @NonNull
    public String getFileName() {
        return fileName;
    }

    @NonNull
    public String getPluginName() {
        return pluginName;
    }

    public boolean isDisabledOnDisk() {
        return disabledOnDisk;
    }

    @NonNull
    public List<GstFeature> getFeatures() {
        return features;
    }

    public int getFeatureCount() {
        return features.size();
    }

    /**
     * 插件名或文件名是否命中过滤词（大小写不敏感）。
     *
     * @param lowerFilter 已经转成小写并去空白的过滤词；空串表示未过滤
     */
    public boolean matchesName(@NonNull String lowerFilter) {
        return !lowerFilter.isEmpty() && searchText.contains(lowerFilter);
    }

    /**
     * 磁盘上的实际文件名，禁用时带 {@code .disabled} 后缀。
     */
    @NonNull
    public String getDisplayFileName() {
        return disabledOnDisk ? fileName + ".disabled" : fileName;
    }

    /**
     * 附带特性列表后返回新实例（扫描时先建列表、后拿到 gst-inspect 结果）。
     */
    @NonNull
    public GstPluginFile withFeatures(@NonNull List<GstFeature> newFeatures) {
        return new GstPluginFile(fileName, pluginName, disabledOnDisk, newFeatures);
    }
}
