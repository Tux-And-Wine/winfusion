package com.winfusion.feature.gst;

import androidx.annotation.NonNull;

import java.util.Locale;

/**
 * 插件里的一个特性（元素、类型查找器、设备提供者……）。
 * <p>
 * 来源是 {@code gst-inspect-1.0} 无参数运行的清单，形如：
 * </p>
 * <pre>
 * debugutilsbad:  checksumsink: Checksum sink
 * typefindfunctions: audio/x-wav: wav
 * alsa:  alsadeviceprovider (GstDeviceProviderFactory)
 * </pre>
 * <p>
 * 不可变对象。构造时把「名称 + 描述」的小写形式预先算好（{@link #searchText}），
 * 这样每次过滤时只是几次 {@code contains()}，不必反复做大小写转换 ——
 * 内置 rootfs 有 1400 多个特性，逐键搜索必须廉价。
 * </p>
 */
public final class GstFeature {

    /** 特性名，可直接作为 {@code gst-inspect-1.0 <名>} 的参数。 */
    private final String name;

    /** 特性描述（清单里第二个冒号之后的内容）；没有描述时为空串。 */
    private final String description;

    /** 供搜索使用的小写文本（名称 + 描述）。 */
    private final String searchText;

    public GstFeature(@NonNull String name, @NonNull String description) {
        this.name = name;
        this.description = description;
        this.searchText = (name + " " + description).toLowerCase(Locale.ROOT);
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getDescription() {
        return description;
    }

    /**
     * 是否命中过滤词（大小写不敏感）。
     *
     * @param lowerFilter 已经转成小写并去空白的过滤词；空串表示未过滤
     */
    public boolean matches(@NonNull String lowerFilter) {
        return !lowerFilter.isEmpty() && searchText.contains(lowerFilter);
    }
}
