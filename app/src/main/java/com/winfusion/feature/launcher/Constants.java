package com.winfusion.feature.launcher;

import android.os.Environment;

public final class Constants {

    private Constants() {

    }

    public static final String CONFIG_NAME = "launcher_state";

    public static final String BUILTIN_ROOTFS_VERSION = "1";
    public static final String BUILTIN_WINE_VERSION = "wine-10.5_x86_64";
    public static final String BUILTIN_BOX64_VERSION = "box64-0.3.5";
    public static final String BUILTIN_MESA_VERSION = "mesa-26.2.0";
    public static final String BUILTIN_DXVK_VERSION = "dxvk-2.3.1";
    public static final String BUILTIN_VKD3D_VERSION = "vkd3d-3.1.0";

    /**
     * 随 rootfs 一起安装的默认组件。
     */
    public static final String[] DEFAULT_BUILTIN_PACKAGES = {
            BUILTIN_WINE_VERSION,
            BUILTIN_BOX64_VERSION,
            BUILTIN_MESA_VERSION
    };

    public static final String KEY_BUILTIN_ROOTFS_VERSION = "builtin_rootfs_version";

    public static final String ROOTFS_PACKAGE_NAME = "builtin/rootfs.tzst";
    public static final String XKB_PACKAGE_NAME = "builtin/xkb.tar.xz";
    public static final String WFM_PACKAGE_NAME = "builtin/wfm.exe";
    public static final String WINE_DLL_OVERRIDES_ASSET = "builtin/wineprefix/wine_dll_overrides.json";
    public static final String DIRECT3D_COMPONENT_ASSET = "builtin/wineprefix/wincomponents/direct3d.tzst";
    public static final String FONTS_COMPONENT_ASSET = "builtin/wineprefix/fonts.tzst";

    public static final String DEFAULT_ENV_VARS = "mesa_glthread=true " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512MB " +
            "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact " +
            "TU_OVERRIDE_HEAP_SIZE=4096 TU_DEBUG=sysmem,noconform " +
            "MESA_VK_WSI_PRESENT_MODE=mailbox " +
            "vblank_mode=0 " +
            "MESA_DEBUG=silent " +
            "MESA_NO_ERROR=1 " +
            "WINEESYNC=1 " +
            "MANGOHUD=1 " +
            "MANGOHUD_CONFIG=fps,frame_timing=0,ram,gpu_name,vulkan_driver,cpu_mhz,arch,exec_name,swap,font_size=24,engine_version,position=top-left,background_alpha=0.0,hud_no_margin";

    public static final String USER_NAME = "xuser";

    public static final String DEFAULT_DRIVES = "D:" +
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) +
            "E:" + Environment.getExternalStorageDirectory();
}
