package com.winfusion.feature.launcher;

import android.os.Environment;

public final class Constants {

    private Constants() {

    }

    public static final String CONFIG_NAME = "launcher_state";

    public static final String BUILTIN_ROOTFS_VERSION = "2";
    public static final String BUILTIN_WINE_VERSION = "wine-10.14_arm64ec";
    public static final String BUILTIN_BOX64_VERSION = "box64-0.4.3";
    public static final String BUILTIN_MESA_VERSION = "mesa-26.2.0";
    public static final String BUILTIN_DXVK_VERSION = "dxvk-2.3.1";
    public static final String BUILTIN_VKD3D_VERSION = "vkd3d-3.1.0";
    public static final String BUILTIN_FEX_VERSION = "FEX-2603";

    /**
     * DirectX 包装器选择中代表 Wine 自带实现的标记。
     * 选此项时不解压任何原生 DLL，而是把 Wine 本体的内置 d3d DLL 复制回前缀。
     */
    public static final String BUILTIN_DX_WRAPPER = "builtin";

    public static final String KEY_BUILTIN_ROOTFS_VERSION = "builtin_rootfs_version";

    /**
     * GStreamer 插件禁用集合（每行一个规范文件名，如 {@code libgstvpx.so}）。
     * <p>
     * 插件目录在 rootfs 内，重装会连同重命名一起被换掉，所以选择记在这里，
     * 由启动流程每次做一次幂等同步。
     * </p>
     */
    public static final String KEY_GST_DISABLED_PLUGINS = "gst_disabled_plugins";

    /** 解码自检上次使用的媒体文件路径，仅用于回填输入框。 */
    public static final String KEY_GST_LAST_MEDIA_PATH = "gst_last_media_path";

    /** 解码自检上次填写的视频解码器（元素名），仅用于回填输入框。 */
    public static final String KEY_GST_VIDEO_DECODER = "gst_video_decoder";

    /** 解码自检上次填写的音频解码器（元素名），仅用于回填输入框。 */
    public static final String KEY_GST_AUDIO_DECODER = "gst_audio_decoder";

    /** 解码自检上次使用的 {@code GST_DEBUG} 取值，仅用于回填输入框。 */
    public static final String KEY_GST_DEBUG = "gst_debug";

    /** 解码自检上次使用的 {@code GST_PLUGIN_FEATURE_RANK} 取值，仅用于回填输入框。 */
    public static final String KEY_GST_FEATURE_RANK = "gst_feature_rank";

    public static final String ROOTFS_PACKAGE_NAME = "builtin/rootfs.tzst";
    public static final String WFM_PACKAGE_NAME = "builtin/wineprefix/wfm.exe";
    public static final String WINE_DLL_OVERRIDES_ASSET = "builtin/wineprefix/wine_dll_overrides.json";
    public static final String DIRECT3D_COMPONENT_ASSET = "builtin/wineprefix/wincomponents/direct3d.tzst";
    public static final String FONTS_COMPONENT_ASSET = "builtin/wineprefix/fonts.tzst";

    public static final String USER_NAME = "tux";

    public static final String DEFAULT_DRIVES = "D:" +
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) +
            "E:" + Environment.getExternalStorageDirectory();
}
