package com.winfusion.feature.manager;

public final class Constants {

    public static final String Container = "container";
    public static final String Profile = "profile.json";
    public static final String Contents = "contents";
    public static final String Soundfont = "soundfont";
    public static final String Cache = "cache";
    public static final String Overlay = "overlay";
    public static final String Wfp = "wfp";
    public static final String WfpProfile = "info.json";
    public static final String BuiltinWfpManifest = "builtin/wfp-manifest.json";
    public static final String BuiltinVersion = ".builtin-version";
    public static final String BuiltinSoundfont = "wt_210k_G.sf2";
    public static final String BuiltinSoundfontAsset = "builtin/" + BuiltinSoundfont;
    public static final String[] BuiltinWfpPackages = {
            // box64
            "builtin/box64/box64-0.3.5.wfp",
            "builtin/box64/box64-0.4.0.wfp",
            "builtin/box64/box64-0.4.2.wfp",
            "builtin/box64/box64-0.4.3.wfp",
            // graphics: dxvk / vkd3d
            "builtin/graphic/dxvk-1.10.3.wfp",
            "builtin/graphic/dxvk-2.3.1.wfp",
            "builtin/graphic/dxvk-2.4.1.wfp",
            "builtin/graphic/vkd3d-2.14.1.wfp",
            "builtin/graphic/vkd3d-3.0.wfp",
            "builtin/graphic/vkd3d-3.0.1.wfp",
            "builtin/graphic/vkd3d-3.1.0.wfp",
            // graphics drivers
            "builtin/drivers/mesa-26.2.0.wfp",
            // wine
            "builtin/wine/wine-10.5_x86_64.wfp",
    };
    public static final String[] contentDirs = {Soundfont, Wfp};
}
