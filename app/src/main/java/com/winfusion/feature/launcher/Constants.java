package com.winfusion.feature.launcher;

public final class Constants {

    private Constants() {

    }

    public static final String CONFIG_NAME = "launcher_state";

    public static final String BUILTIN_ROOTFS_VERSION = "0.0.3";
    public static final String BUILTIN_WINE_VERSION = "wine-10.5_x86_64";
    public static final String BUILTIN_BOX64_VERSION = "box64-0.3.5";

    public static final String KEY_BUILTIN_ROOTFS_VERSION = "builtin_rootfs_version";

    public static final String ROOTFS_PACKAGE_NAME = "builtin/rootfs.tar.xz";
    public static final String XKB_PACKAGE_NAME = "builtin/xkb.tar.xz";
    public static final String WINE_PACKAGE_NAME = "builtin/wine-10.5_x86_64.wfp";
    public static final String BOX64_PACKAGE_NAME = "builtin/box64/box64-0.3.5.wfp";
    public static final String WFM_PACKAGE_NAME = "builtin/wfm.exe";

    public static final String DEFAULT_ENV_VARS = "mesa_glthread=true " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512MB";

    public static final String USER_NAME = "xuser";
}
