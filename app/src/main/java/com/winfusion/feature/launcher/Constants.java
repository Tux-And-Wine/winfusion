package com.winfusion.feature.launcher;

import android.os.Environment;

public final class Constants {

    private Constants() {

    }

    public static final String CONFIG_NAME = "launcher_state";

    public static final String BUILTIN_ROOTFS_VERSION = "2";
    public static final String BUILTIN_WINE_VERSION = "wine-10.10_arm64ec";
    public static final String BUILTIN_BOX64_VERSION = "box64-0.4.4";
    public static final String BUILTIN_MESA_VERSION = "mesa-26.2.0";
    /**
     * 内置 DXVK 的默认版本。
     * <p>
     * 2.4 起才真正随版本发布 D3D8 前端（{@code d3d8.dll}），2.3.1 及更早的包里没有这个
     * dll，D3D8 游戏只能落到 wined3d。老容器记录着自己已安装的版本，不会被这一项改动带走。
     * </p>
     */
    public static final String BUILTIN_DXVK_VERSION = "dxvk-2.4.1";
    public static final String BUILTIN_VKD3D_VERSION = "vkd3d-3.1.0";
    public static final String BUILTIN_FEX_VERSION = "FEX-2612";

    /**
     * 内置 wowbox64 的版本标识。
     * <p>
     * wowbox64 是 ARM64EC 下可选的 32 位（wow64）模拟后端，取自 box64 的 PE 产物，
     * 版本线与 FEX 无关（{@code wowbox64-0.4.1} 这类）。它只在容器的 HODLL 选择为
     * wowbox64 时才解压，是 fex 包之外的增量包。
     * </p>
     */
    public static final String BUILTIN_WOWBOX64_VERSION = "wowbox64-0.4.5";

    /**
     * 内置 box64ec 的版本标识。
     * <p>
     * box64ec 是 ARM64EC 下可选的 64 位（x86-64）模拟后端，与 FEX 的
     * {@code libarm64ecfex.dll} 二选一。它是 box64 的 PE 产物，版本线独立于 FEX
     * （{@code box64ec-0.4.5} 这类）。在模拟设置中选择 box64ec 时使用；找不到对应包时
     * 启动会直接报错，不会静默回落。
     * </p>
     */
    public static final String BUILTIN_BOX64EC_VERSION = "box64ec-0.4.5";
    // 内置三份 FEX 与三份 wowbox64 同批更新，各自独立编自上游 tag（都带 WinFusion 加载横幅）：
    //   FEX-2610（tag FEX-2610）   ↔ wowbox64-0.4.3（tag v0.4.3-4）
    //   FEX-2611（tag FEX-2611.1） ↔ wowbox64-0.4.4（tag v0.4.4）
    //   FEX-2612（tag FEX-2612.1） ↔ wowbox64-0.4.5（tag v0.4.5-2）

    /**
     * DirectX 包装器选择中代表 Wine 自带实现的标记。
     * 选此项时不解压任何原生 DLL，而是把 Wine 本体的内置 d3d DLL 复制回前缀。
     */
    public static final String BUILTIN_DX_WRAPPER = "builtin";

    /**
     * Vulkan 驱动选择中代表 wrapper 的标记。
     * <p>
     * 选此项不选任何驱动包：{@code libvulkan_wrapper.so} 与它的 ICD json 直接装在
     * rootfs 的 {@code usr/lib} 与 {@code usr/share/vulkan/icd.d}（见 bionic-rootfs 的
     * {@code projects/bionic-vulkan-wrapper}），底层驱动由 wrapper 自己找，
     * 不在 {@code contents/builtin/drivers} 里解压任何东西。
     * </p>
     */
    public static final String BUILTIN_VULKAN_WRAPPER = "vulkan-wrapper";

    /**
     * 导入的 adrenotools 驱动的取值前缀，后面接驱动目录名。
     * <p>
     * 这类驱动不是 WFP 包，也不生成 ICD json：它由 wrapper 内部的 adrenotools 直接
     * dlopen，启动时展开成 {@code ADRENOTOOLS_DRIVER_PATH} /
     * {@code ADRENOTOOLS_DRIVER_NAME} / {@code ADRENOTOOLS_HOOKS_PATH}，所以它和
     * {@link #BUILTIN_VULKAN_WRAPPER} 一样走 wrapper 的加载链路，只是多注入这三项。
     * 前缀让配置里一个字符串就能同时表达「用哪套 VK 链路」和「用哪个驱动」。
     * </p>
     */
    public static final String ADRENOTOOLS_DRIVER_PREFIX = "adrenotools:";

    /**
     * wrapper 的 adrenotools hook 库在 rootfs 里的目录，对应 ADRENOTOOLS_HOOKS_PATH。
     * <p>
     * 由 bionic-rootfs 的 {@code projects/bionic-vulkan-wrapper} 在打包阶段安装；
     * 目录不存在时不能下发这项环境变量 —— wrapper 只检查 hooks 变量非空与驱动目录存在，
     * 不检查 hook 目录本身，缺了会直接走向加载失败而不再回落 vendor 驱动。
     * </p>
     */
    public static final String ADRENOTOOLS_HOOKS_RELATIVE_PATH = "usr/lib/adrenotools";

    /**
     * wrapper 的 ICD 文件在 rootfs 里的相对路径。
     * <p>
     * 文件名里的架构由 meson 的 {@code host_machine.cpu()} 生成，本应用只出 arm64-v8a，
     * 所以固定为 aarch64。换架构构建时必须同步这里。
     * </p>
     */
    public static final String WRAPPER_ICD_RELATIVE_PATH =
            "usr/share/vulkan/icd.d/wrapper_icd.aarch64.json";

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

    /**
     * rootfs 的补充包：字体与光标主题。与 {@link #ROOTFS_PACKAGE_NAME} 一起安装，
     * 条目多一层 {@code rootfs/}，解压时剥掉并落到 {@code <rootfs>/usr}。
     */
    /** cnc-ddraw 整包（ddraw.dll + ddraw.ini + Shaders），环境配置时解到 rootfs/opt/cnc-ddraw。 */
    public static final String CNC_DDRAW_PACKAGE_NAME = "builtin/graphic/cnc-ddraw-7.1.0.0.tzst";

    public static final String ROOTFS_EXTRA_PACKAGE_NAME = "builtin/rootfs-extra.tzst";
    public static final String WFM_PACKAGE_NAME = "builtin/wineprefix/wfm.exe";
    /**
     * 测试工具：随启动复制进前缀的 {@code windows} 目录，开始菜单「测试工具」里的
     * 条目指向 {@code C:\windows\Tux-Tools.exe}。
     */
    public static final String TUX_TOOLS_PACKAGE_NAME = "builtin/wineprefix/Tux-Tools.exe";
    public static final String WINE_DLL_OVERRIDES_ASSET = "builtin/wineprefix/wine_dll_overrides.json";

    /**
     * 开始菜单的条目描述，按应用语言二选一（中文 / 英文）。
     * <p>
     * 两个文件结构相同、条目一一对应，由
     * {@link com.winfusion.feature.launcher.configure.WineStartMenuInstaller}
     * 铺成前缀里的开始菜单目录与 {@code .lnk}。
     * </p>
     */
    public static final String STARTMENU_ZH_ASSET = "builtin/wineprefix/startmenu_zh.json";
    public static final String STARTMENU_EN_ASSET = "builtin/wineprefix/startmenu_en.json";

    /** Wine 函数库包所在目录，每个组件一个同名的 {@code .tzst}。 */
    public static final String WINCOMPONENTS_ASSET_DIR = "builtin/wineprefix/wincomponents/";
    /** Wine 函数库清单（库名单与内建还原方式）。 */
    public static final String WINCOMPONENTS_CONFIG_ASSET = WINCOMPONENTS_ASSET_DIR + "wincomponents.json";

    /**
     * Wine 函数库默认选择：组件标识与取值以逗号分隔（取值定义见
     * {@link com.winfusion.core.env.WinComponentsSelection.Mode}）。顺序与清单一致
     * （见 {@link #WINCOMPONENTS_CONFIG_ASSET}）。
     */
    public static final String DEFAULT_WIN_COMPONENTS =
            "direct3d=1,directsound=1,directmusic=1,directshow=0,directplay=0," +
                    "xaudio=1,vcrun2005=0,vcrun2010=1,wmdecoder=0";

    public static final String USER_NAME = "tux";

    /**
     * 默认挂载盘：只挂手机的 Download 目录（D:）。
     * <p>
     * 原先还挂了一个 E: 指向手机根目录（{@code Environment.getExternalStorageDirectory()}），
     * 那等于把整个共享存储都暴露给容器，默认配置里不需要这么大的权限面；容器里换文件
     * 走 D: 的 Download 即可。
     * </p>
     */
    @SuppressWarnings("deprecation")
    public static final String DEFAULT_DRIVES = "D:" +
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
}
