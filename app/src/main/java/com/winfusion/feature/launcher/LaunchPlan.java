package com.winfusion.feature.launcher;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.adrenotools.AdrenoToolsDriver;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.env.EnvVarPresets;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.fex.FEXPresetManager;
import com.winfusion.core.fs.CacheDirectory;
import com.winfusion.core.gpu.DxvkConfig;
import com.winfusion.core.net.WfNetDriver;
import com.winfusion.feature.launcher.audio.FluidSynthServer;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.hud.shm.WfHudDriver;
import com.winfusion.utils.LaunchMode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 一次启动的「环境变量 + 命令行」组装点。
 *
 * <p>
 * 之前这两样散在六个地方：根文件系统、XKB、box64、wine、音频各自的 Configure 往里塞环境变量，
 * 命令行则在 Launcher 里拼。问题是<b>同一个键被写好几次</b>，谁最终生效只靠「Configure 数组的
 * 先后顺序」保证 —— {@code XDG_RUNTIME_DIR} 就被写了三遍（根文件系统、起合成器、起 shell），
 * 前两遍的值还完全一样。改一个键要先想清楚它在链上的位置，容易改漏。
 * </p>
 *
 * <p>
 * 现在只剩这一个出口：{@link #env} 按固定分层一次算完，{@link #command} 三条分支互相并列。
 * 各个 Configure 只负责「把文件/目录弄成该有的样子」，不再碰环境变量。
 * </p>
 *
 * <p>
 * 为什么不用别的通道下发设置：wine 侧读不到 Android 的 SharedPreferences，环境变量是唯一
 * 能把设置页的值送进容器的途径（音频与 MIDI 那几项尤其明显）。
 * </p>
 */
public final class LaunchPlan {

    private static final String TAG = "LaunchPlan";

    /** 共享内存通道的 socket 名与序号，宿主的 SHM server 与容器侧要拼出同一个文件名。 */
    public static final String SHM_KEY = "WINFUSION_SHM";
    public static final String SHM_SOCKET_NAME = "shm";
    public static final int SHM_SOCKET_ID = 0;

    /** Wayland 合成器的 socket 名与序号。 */
    public static final String WAYLAND_SOCKET_NAME = "wayland";
    public static final int WAYLAND_SOCKET_ID = 0;

    /**
     * 容器里的默认桌面壳，按名字调用。
     *
     * <p>
     * {@code installWfm} 把 wfm.exe 装进前缀的 {@code drive_c/windows}，那个目录本来就在
     * Windows 的 PATH 里，所以容器里任何程序（包括 {@code winfusionhelper.exe /exec}）
     * 都能只按名字找到它，不需要拼路径。
     * </p>
     */
    public static final String WFM_COMMAND = "wfm.exe";

    /** mangohud 包装器在 rootfs 里的相对路径（Meson 的 bindir）。 */
    public static final String MANGOHUD_WRAPPER_PATH = "usr/bin/mangohud";

    /** 环境变量名：Wine 侧内置合成器加载的音色库（.sf2 文件或存放 .sf2 的目录）。 */
    public static final String ENV_MIDI_SOUNDFONT = "WINE_MIDI_SOUNDFONT";
    /** 环境变量名：Wine 侧内置合成器的音频驱动（空表示不注入，由 Wine 侧自己挑）。 */
    public static final String ENV_MIDI_AUDIO_DRIVER = "WINE_MIDI_AUDIO_DRIVER";
    /** 环境变量名：Wine 侧内置合成器的 {@code synth.gain}。 */
    public static final String ENV_MIDI_GAIN = "WINE_MIDI_GAIN";
    /**
     * 环境变量名：libpulse 客户端流的缓冲时长（毫秒）。
     * <p>
     * 读它的是容器里的 {@code libpulse.so}（"Failed to parse $PULSE_LATENCY_MSEC" 就是它的报错），
     * 不是 PulseAudio 守护进程：{@code winepulse.drv} 在 wine 进程内 dlopen libpulse 建流，
     * libpulse 用这个值覆盖那次流请求的 tlength。所以它只对走 libpulse 的客户端生效 ——
     * pulse 通路的 wine 渲染、以及 MIDI 合成器（同样在 wine 进程里走 libpulse），
     * AAudio 直通不经过它。
     * </p>
     */
    public static final String ENV_PULSE_LATENCY = "PULSE_LATENCY_MSEC";

    /** MIDI 后端选项里代表「自动」的值：不注入 {@code WINE_MIDI_AUDIO_DRIVER}，交给 Wine 自己挑。 */
    private static final String MIDI_DRIVER_AUTO = "auto";
    /** 延迟滑块的下限：再小 libpulse 会抬回守护进程的最小请求量，下发也没用。 */
    private static final int LATENCY_MIN = 4;
    /** 延迟滑块的上限：留够压住挑剔设备的余量，再大就明显对不上口型了。 */
    private static final int LATENCY_MAX = 200;

    /**
     * 一次启动只算一遍环境。
     *
     * <p>
     * 这份表会被反复要：起 shell、起 helper agent、首次建前缀时的 wineboot、以及每一次
     * {@code wineserver -k}（它也要完整环境，见 {@link WineServerUtils#stop}）。每算一遍都要
     * 解析 box64 / FEX 的预设 JSON、读若干次偏好 —— 一次启动下来七八遍，纯属白费。
     * </p>
     * <p>
     * 键是 {@link Profile}，而每次启动都会新建一个（见 {@code Launcher} 的构造函数），所以缓存
     * 自然随一次启动开始与结束，改完设置重新进容器不会拿到上一轮的值。用弱键是为了不让这张表
     * 拖住已经结束的 Profile。
     * </p>
     */
    private static final Map<Profile, Map<String, String>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private LaunchPlan() {
    }

    /**
     * 算出这次启动要交给容器进程的整份环境变量，同一个 {@link Profile} 只算第一次。
     *
     * @param profile 本次启动的配置，同时充当缓存键
     * @param context 用于读取模拟器预设等偏好
     * @return 环境变量表；调用方可以自由读取，但不要修改
     */
    @NonNull
    public static Map<String, String> env(@NonNull Profile profile, @NonNull Context context) {
        return CACHE.computeIfAbsent(profile, key -> buildEnv(key, context));
    }

    /**
     * 真正组装环境的那一步，只由 {@link #env} 调用一次。
     *
     * <p>
     * 分层的先后就是覆盖关系，后面的盖前面的，不要调整：
     * </p>
     * <ol>
     *     <li>身份、搜索路径、XDG、字体、GStreamer、语言、xkb —— 全部由 rootfs 位置推出来；</li>
     *     <li>模拟器：arm64ec 走 FEX，否则走 box64，各自把预设里的键展开；</li>
     *     <li>wine 本体：前缀与网络映射的绝对路径；</li>
     *     <li>音频与 MIDI：PulseAudio 的运行时目录、延迟、合成器三件套；</li>
     *     <li>宿主建的两条通道：SHM socket 与 Wayland display；</li>
     *     <li>设置项与调试开关；</li>
     *     <li>用户在容器设置里自己加的环境变量 —— 同名项覆盖上面所有值，
     *         便于在设备上直接改调试开关（例如换 GL 后端）而不必重新出包；</li>
     *     <li>Wine 同步方式 —— 最后落，按设置项强制写入或移除 WINEESYNC / WINENTSYNC，
     *         这两个变量由设置项独占，用户列表里的同名项不能保留。</li>
     * </ol>
     */
    @NonNull
    private static Map<String, String> buildEnv(@NonNull Profile profile, @NonNull Context context) {
        Map<String, String> env = new HashMap<>();
        Rootfs rootfs = profile.getRootfs();
        Path rootfsDir = rootfs.getRootfsDir();
        Path home = profile.getContainer().getUserHomeDir();
        Path tmpDir = rootfs.getTmpDir();
        String sysLibDir = Build.SUPPORTED_ABIS[0].contains("64") ? "lib64" : "lib";

        // ---- 1. 身份与搜索路径 ----
        env.put("HOME", home.toString());
        env.put("USER", Constants.USER_NAME);
        env.put("LOGNAME", Constants.USER_NAME);
        env.put("USERNAME", Constants.USER_NAME);
        env.put("LD_LIBRARY_PATH", rootfsDir.resolve("usr/lib").toString()
                + ":/system/" + sysLibDir
                + ":/vendor/" + sysLibDir);
        env.put("XDG_RUNTIME_DIR", tmpDir.toString());
        // 临时目录固定到 rootfs 的 usr/tmp（rootfs/tmp 也是指向它的软链）。不写进容器
        // 环境变量列表，与其它启动前注入的路径变量一样，用户环境变量仍可覆盖。
        env.put("TMPDIR", tmpDir.toString());

        // 标准 XDG Base Directory 的路径部分。容器里的资源都在 rootfs 下，而规范给的默认值在
        // Android 上无一可用：XDG_DATA_DIRS / XDG_CONFIG_DIRS 的默认值
        // （/usr/local/share:/usr/share、/etc/xdg）会指到系统自己的根上，而不是 rootfs；
        // 用户级那几个虽然能经 $HOME 推出来，但字体缓存、回收站、xkb 用户配置这些真正读它们的
        // 地方一律要求"显式给出"，且本项目的 rootfs 里 fonts.conf 自己就写着
        // <dir prefix="xdg">fonts</dir> / <cachedir prefix="xdg">fontconfig</cachedir>。
        // 已知读这组变量的：fontconfig（fccfg.c，四个全读）、libxkbcommon（$XDG_CONFIG_HOME/xkb，
        // context.c）、libpulse（$XDG_CONFIG_HOME/pulse/cookie）、wine 的
        // winemenubuilder / shell32（user-dirs.dirs、回收站）/ appwiz.cpl（插件包缓存）——
        // 后三者是从 Unix 环境整份带进 Windows 环境的（ntdll/unix/env.c get_initial_environment），
        // 所以这里写 Unix 绝对路径即可，它们自己会用 \\??\\unix 前缀去访问。
        env.put("XDG_DATA_HOME", home.resolve(".local/share").toString());
        env.put("XDG_CONFIG_HOME", home.resolve(".config").toString());
        env.put("XDG_CACHE_HOME", home.resolve(".cache").toString());
        env.put("XDG_STATE_HOME", home.resolve(".local/state").toString());
        env.put("XDG_DATA_DIRS", rootfsDir.resolve("usr/local/share").toString()
                + ":" + rootfsDir.resolve("usr/share"));
        // 注：rootfs 当前并没有 usr/etc/xdg（没有系统级 xdg 配置），显式指过去只是
        // 为了不留默认的 /etc/xdg——那会落到 Android 自己的 /etc 上。
        env.put("XDG_CONFIG_DIRS", rootfsDir.resolve("usr/etc/xdg").toString());
        // 不写进容器环境变量列表（EnvVarsActivity 只编辑 ContainerEnvVarsList），
        // 供容器内的程序识别自己跑在哪个桌面上；后面的用户列表可以覆盖它。
        env.put("XDG_CURRENT_DESKTOP", "tuxdesktop");

        // VKD3D 的三个开关：它只认环境变量，值里的点要换成下划线（12.1 -> 12_1）。
        // 都是「选了 DXVK & VKD3D」才有意义；帧率 0 与呈现模式 default 表示不限制，
        // 此时不写变量，让 vkd3d-proton 走自己的默认路径。
        if ("dxvk".equals(profile.getSettingWrapper().getContainerGraphicsDirectXType())) {
            SettingWrapper vkd3d = profile.getSettingWrapper();
            env.put("VKD3D_FEATURE_LEVEL",
                    vkd3d.getContainerGraphicsVkd3dFeatureLevel().replace('.', '_'));
            if (vkd3d.getContainerGraphicsVkd3dFrameRate() > 0)
                env.put("VKD3D_FRAME_RATE",
                        String.valueOf(vkd3d.getContainerGraphicsVkd3dFrameRate()));
            String presentMode = vkd3d.getContainerGraphicsVkd3dPresentMode();
            if (!"default".equals(presentMode))
                env.put("VKD3D_SWAPCHAIN_PRESENT_MODE", presentMode);
        }

        // cnc-ddraw 默认在 exe 同目录找 ddraw.ini，游戏不在那个目录下就找不到。
        // 安装时把配置放在 C:ProgramDatacnc-ddraw，这里显式指过去。
        if ("cnc-ddraw".equals(
                profile.getSettingWrapper().getContainerGraphicsDdrawWrapper()))
            env.put("CNC_DDRAW_CONFIG_FILE", "C:\\ProgramData\\cnc-ddraw\\ddraw.ini");

        // 容器 home 下的 .cache：应用下发的几份可重建缓存都落在这里，目录名统一由
        // CacheDirectory 给出——环境变量指到这里，作废判定也按同一份名字找（见该类注释），
        // 两处一旦各写各的，清了 A 缓存却还读着 B 缓存，问题会非常难查。
        Path cacheRoot = profile.getContainer().getCacheDir();

        // DXVK 的 pipeline state cache。它默认落在 exe 所在目录（也就是游戏安装目录），
        // 每个游戏各一份，容器删了这些文件还散在盘上；指到容器的 .cache 下，与 mesa 的
        // shader cache、fontconfig 的缓存放在同一处，清缓存时一起清。
        // 目录由启动期的 configure 阶段建好（见 CacheDirectory#sync）：DXVK 对这条路径只做
        // 单层 mkdir，.cache 本身不存在时它建不出来，缓存会静默不落盘。
        env.put("DXVK_STATE_CACHE_PATH",
                CacheDirectory.dir(cacheRoot, CacheDirectory.DXVK).toString());

        // vkd3d-proton 的 pipeline library 磁盘缓存。不给路径时落点由它自己拼（二进制里同时
        // 有 %LOCALAPPDATA% 风格和 Z: 映射两套写法，实际落哪儿取决于跑在什么环境里），
        // 这里与 DXVK 一样显式指到 .cache 下，位置固定了「清缓存」才清得到。
        env.put("VKD3D_SHADER_CACHE_PATH",
                CacheDirectory.dir(cacheRoot, CacheDirectory.VKD3D).toString());

        // GStreamer：HOME 已在上面给出，插件注册表缓存据此写到 $HOME/.cache/gstreamer-1.0；
        // 插件目录显式指向 rootfs——编译期默认路径也在该处，显式声明以便 prefix 变化后仍可用。
        // Wine（winegstreamer）与手工执行的 gst-inspect/gst-play 共用这套路径。
        env.put("GST_PLUGIN_SYSTEM_PATH_1_0",
                rootfsDir.resolve("usr/lib/gstreamer-1.0").toString());

        // for fontconfig：fontconfig 只认 FONTCONFIG_PATH / FONTCONFIG_FILE（见 rootfs 内
        // usr/lib/libfontconfig.so 的字符串表：FILE/PATH/SYSROOT/USE_MMAP/NO_CHECK_CACHE_VERSION/
        // WARN_INVALID_ATTRS）。缓存位置不在它的变量表里——fonts.conf 用
        // <cachedir prefix="xdg">fontconfig</cachedir> 从 XDG_CACHE_HOME 推，
        // 所以原先那行 FONTCONFIG_CACHE 是个空操作，已去掉。
        env.put("FONTCONFIG_PATH", rootfsDir.resolve("usr/etc/fonts").toString());
        env.put("FONTCONFIG_FILE", rootfsDir.resolve("usr/etc/fonts/fonts.conf").toString());

        // winebrowser 在没有 Windows 浏览器时，要把 http/https/mailto 交给 rootfs 里的
        // usr/bin/open，而 rootfs 并不挂在 /，只能拼绝对路径。给出 rootfs 根目录，
        // 免得把 /data/data/<包名>/files/rootfs 硬编进 wine（包名一变就失配）。
        env.put("WINFUSION_ROOTFS_DIR", rootfsDir.toString());

        String locale = resolveWineLocale(profile.getSettingWrapper().getContainerInfoRegion());
        env.put("LANG", locale);
        env.put("LC_ALL", locale);
        env.put("LANGUAGE", locale);

        // 变量名必须是 XKB_CONFIG_ROOT：libxkbcommon / libxkbregistry 只认这个名字
        // （见 rootfs 内 usr/lib/libxkbcommon.so 的字符串表，没有 XDG_CONFIG_ROOT）。
        // 那两个 .so 的默认根被编成了 /data/data/<包名>/files/rootfs/usr/share/X11/xkb，
        // 换个包名（debug 后缀、改名）就失配，所以在这里显式给出。
        // 指向 xkeyboard-config-2：它同时含 rules/ symbols/ keycodes/ types/ compat/，
        // 正是 libxkbcommon 需要的根（usr/share/X11/xkb 只是指向它的软链接）。
        env.put("XKB_CONFIG_ROOT", rootfs.getXkbDir().toString());

        // ---- 2. 模拟器 ----
        SettingWrapper wrapper = profile.getSettingWrapper();

        // box64 的 DynaCache：翻译好的机器码落盘，下一次启动直接复用。0.4.x 的默认值就是
        // 开启，这里显式写出来，是为了让「开没开」不取决于上游某个版本的默认值 ——
        // 项目的「清缓存」和「按版本作废」（见 Box64Configure）都是按这个目录走的。
        // 目录默认由 $XDG_CACHE_HOME 推出来，虽然当前指向的就是这里，但多一层推导；
        // 写死之后落点和作废判定用的是同一个目录。
        // arm64ec 下这段对 FEX 是空转，选了 wowbox64 时那半边照样读这几个变量；
        // 放在预设之前，box64 预设与用户环境变量里写了同名项仍然覆盖这里。
        env.put("BOX64_DYNACACHE", "1");
        env.put("BOX64_DYNACACHE_FOLDER",
                CacheDirectory.dir(cacheRoot, CacheDirectory.BOX64).toString());

        if (profile.isArm64EC()) {
            // ARM64EC 下 64 位与 32 位各有一个后端，互不影响：
            //   HODLL64：libarm64ecfex.dll（FEX）或 box64ec.dll
            //   HODLL  ：libwow64fex.dll（FEX）或 wowbox64.dll
            boolean box64ec = wrapper.isContainerBox64EcSelected();
            boolean wowBox64 = wrapper.isContainerWowBox64Selected();
            env.put("HODLL64", box64ec ? "box64ec.dll" : "libarm64ecfex.dll");
            env.put("HODLL", wowBox64 ? "wowbox64.dll" : "libwow64fex.dll");

            // FEX 预设只在至少一层用 FEX 时注入：两层都走 box64 时它是无用变量。
            boolean fexUsed = !box64ec || !wowBox64;
            if (fexUsed) {
                EnvVars fexEnv = FEXPresetManager.getEnvVars(context,
                        wrapper.getContainerFexPreset());
                for (String key : fexEnv)
                    env.put(key, fexEnv.get(key));
            }

            // Box64 预设只注入一份。box64ec（64 位）与 wowbox64（32 位）跑在同一个
            // 进程环境里、读的是同一批 BOX64_* 变量，分两套只会后写的盖掉先写的 ——
            // 所以配置里也只有一份（与 x86_64 那边同一个键）。
            //
            // 这里只注入预设，不注入下面 x86_64 分支那两条 BOX64_LD_LIBRARY_PATH /
            // BOX64_PREFER_EMULATED —— 那是给 ELF box64 定位 rootfs 库的路径变量，
            // PE 侧的两个后端都用不上。
            if (box64ec || wowBox64) {
                Box64Preset preset = Box64PresetManager.findPreset(
                        context, wrapper.getContainerBox64Preset());
                if (preset != null) {
                    for (EnvItem item : preset.getEnvItems())
                        env.put(item.getKey(), item.getValue());
                }
            }
        } else {
            // rootfs 里的库全部在 usr/lib：wrapper 库（wayland / xkbcommon / pulse 等）都是给
            // x86-64 程序 dlopen 的原生 aarch64 版本，没有 wrapper 的 x86-64 库也在同一棵树里。
            // 不要改回 usr/lib-x86_64 —— rootfs 里没有这个目录，写过去等于一个空搜索项。
            env.put("BOX64_LD_LIBRARY_PATH", rootfsDir.resolve("usr/lib").toString()
                    + ":/system/" + sysLibDir
                    + ":/vendor/" + sysLibDir);
            env.put("BOX64_PREFER_EMULATED", "1");
            Box64Preset preset = Box64PresetManager.findPreset(
                    context, wrapper.getContainerBox64Preset());
            if (preset != null) {
                for (EnvItem item : preset.getEnvItems())
                    env.put(item.getKey(), item.getValue());
            }
        }

        // ---- 3. 图形驱动 ----
        // 两条互斥的路：
        //   普通驱动包 —— 由 GraphicsDriverConfigure 解压并软链到 rootfs/opt/mesa，这里只按
        //     软链拼路径，切换驱动就是重建那条软链，环境变量一个字都不用改；
        //   Vulkan Wrapper —— so 与 ICD json 都在 rootfs 自身的 usr/lib / usr/share/vulkan/icd.d，
        //     不进 opt/mesa。它的底层驱动由 wrapper 自己决定（配了 ADRENOTOOLS_* 就打开
        //     ADRENOTOOLS_DRIVER_PATH 里的驱动，否则 fallback 到 /system/lib64/libvulkan.so），
        //     这里只负责把 loader 指到 rootfs 里那个 json。
        Path optMesa = rootfsDir.resolve("opt/mesa");

        // 预加载系统的 libbinder_ndk，两种驱动都要，不是 wrapper 专属。
        //
        // rootfs/usr/lib 自带一份 libbinder_ndk.so（29792 字节，NDK 里那份），它不导出
        // AIBinder_associateClass（readelf 实测 0 个，系统 /system/lib64 那份有）。
        // 而 LD_LIBRARY_PATH 把 rootfs 排在最前，系统 android.hardware.graphics.allocator-V1-ndk.so
        // 的 NEEDED 就会命中 rootfs 这份，符号解析失败，连锁导致 libnativewindow / libEGL /
        // libvulkan_wrapper 全都 dlopen 不了。wine 侧的两种表现都来自这一条：
        //   err:vulkan:wine_vkCreateInstance Failed to create instance, res=-9
        //   err:wgl:egl_init Failed to load libEGL.so: cannot locate symbol "AIBinder_associateClass"
        // 先把它加载进全局，后面同名 soname 直接复用已加载的，不再走搜索路径。
        // 根治是在 rootfs 打包时不把 NDK 的这份装进 usr/lib，见 bionic-rootfs。
        env.put("LD_PRELOAD", "/system/lib64/libbinder_ndk.so");

        String vulkanDriver = wrapper.getContainerGraphicsDriverVulkan();
        // 导入的 adrenotools 驱动（模拟器格式 zip）本身不生成 ICD json，它靠 wrapper
        // 内部的 adrenotools 直接 dlopen，所以和 wrapper 走同一条加载链路：驱动 id 存在
        // 独立设置项里，Vulkan 驱动那一项只管「用包装层还是用 mesa 包」。
        //
        // 旧配置把选中的 adrenotools 驱动整个存进了 Vulkan 驱动项（adrenotools:<id>）。
        // 这里就地翻译成新结构，老的容器不用重新选一遍驱动。
        String adrenoToolsDriverId = wrapper.getContainerGraphicsAdrenoToolsDriver();
        if (vulkanDriver.startsWith(Constants.ADRENOTOOLS_DRIVER_PREFIX)) {
            adrenoToolsDriverId = vulkanDriver.substring(
                    Constants.ADRENOTOOLS_DRIVER_PREFIX.length());
            vulkanDriver = Constants.BUILTIN_VULKAN_WRAPPER;
        }
        boolean adrenoTools = !adrenoToolsDriverId.isEmpty();
        boolean vulkanWrapper = Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkanDriver);
        if (vulkanWrapper) {
            // 不把 opt/mesa/lib 放进搜索路径：wrapper 要的是 rootfs 自带的 mesa 环境，
            // 混进驱动包的 libvulkan_freedreno / libgallium 只会让实际加载的东西不可预期。
            Path wrapperIcd = rootfsDir.resolve(Constants.WRAPPER_ICD_RELATIVE_PATH);
            if (!Files.isRegularFile(wrapperIcd)) {
                // 这里不抛异常：包内缺文件是打包问题，但让 wine 照常起来、由 loader 报错，
                // 现场才看得到「ICD 不存在」这条原始信息。
                Log.w(TAG, "Vulkan wrapper ICD is missing: " + wrapperIcd);
            }
            env.put("VK_ICD_FILENAMES", wrapperIcd.toString());
            env.put("LIBGL_DRIVERS_PATH", rootfsDir.resolve("usr/lib").toString());

            if (adrenoTools) {
                // 三项一起下发才生效：wrapper 只检查 hooks 变量非空与驱动目录存在，
                // 不检查 hook 目录本身 —— 缺 hook 库时会加载失败且不再回落 vendor 驱动。
                // 所以 hook 目录必须真的在（rootfs 由 bionic-vulkan-wrapper 打包时安装）。
                AdrenoToolsDriver.Meta meta = AdrenoToolsDriver.readMeta(adrenoToolsDriverId);
                Path hooksDir = rootfsDir.resolve(Constants.ADRENOTOOLS_HOOKS_RELATIVE_PATH);
                if (meta != null && Files.isDirectory(hooksDir)) {
                    // 驱动目录必须以 / 结尾：adrenotools 是直接 stat(dir + name) 拼路径
                    env.put("ADRENOTOOLS_DRIVER_PATH",
                            AdrenoToolsDriver.getDriverDir(adrenoToolsDriverId).toString() + "/");
                    env.put("ADRENOTOOLS_DRIVER_NAME", meta.libraryName);
                    env.put("ADRENOTOOLS_HOOKS_PATH", hooksDir.toString());
                } else {
                    // 驱动目录被删或 rootfs 还没装 hook 库：不注入这三项，wrapper 保持
                    // dlopen vendor 驱动，至少不会把 Vulkan 整个弄挂。
                    Log.w(TAG, "adrenotools driver is unusable, id=" + adrenoToolsDriverId
                            + ", meta=" + (meta != null) + ", hooks=" + Files.isDirectory(hooksDir));
                }
            }

            // leegao 的三个 Vulkan 插件层（rootfs 的 implicit layer）。这些层会拦截
            // Vulkan 调用，不稳定，默认关闭；只在 wrapper 驱动下注入启用变量，
            // 选 mesa 包时这些设置即使存过也不生效。
            if (wrapper.getContainerGraphicsDriverBcnLayer()) {
                env.put("ENABLE_BCN_COMPUTE", "1");
                // 驱动自己支持 BC 时让层自动让路，否则会把硬件能解的格式也拦下来自己解
                env.put("BCN_COMPUTE_AUTO", "1");
            }
            if (wrapper.getContainerGraphicsDriverMaliCompatLayer())
                env.put("ENABLE_DXVK_MALI_COMPAT_LAYER", "1");
            if (wrapper.getContainerGraphicsDriverDescriptorBufferLayer())
                env.put("ENABLE_COMPAT_DESCRIPTOR_BUFFER_LAYER", "1");
        } else {
            // 注意 LD_LIBRARY_PATH 是「mesa 在前、原来的在后」——与原先各 Configure 的拼接顺序一致。
            String mesaLib = optMesa.resolve("lib").toString();
            env.put("LD_LIBRARY_PATH", mesaLib + ":" + env.get("LD_LIBRARY_PATH"));
            env.put("VK_ICD_FILENAMES",
                    optMesa.resolve("share/vulkan/icd.d/freedreno_icd.aarch64.json").toString());
            env.put("LIBGL_DRIVERS_PATH", optMesa.resolve("lib/dri").toString());
        }
        // Vulkan 层的搜索路径与启用列表不在这里下发：rootfs 里的标准 loader 会自己
        // 处理 usr/share/vulkan/implicit_layer.d 下的清单。
        // OpenGL 后端。mesa 包是 turnip + zink 的整体构建，OpenGL 侧只能是 zink；
        // wrapper 类型下改用 rootfs 自带 Mesa 里的驱动，zink（经包装层）与 kgsl
        // （直接驱动 GPU）可选，取值由容器设置决定。
        String openglBackend = vulkanWrapper
                ? wrapper.getContainerGraphicsDriverOpenGLBackend()
                : SettingWrapper.OPENGL_BACKEND_ZINK;
        env.put("MESA_LOADER_DRIVER_OVERRIDE", openglBackend);
        env.put("GALLIUM_DRIVER", openglBackend);

        // ---- 4. wine 本体 ----
        env.put("WINEPREFIX", profile.getContainer().getWinePrefixDir().toString());
        /* DXVK 的显卡伪装项（dxgi.custom* / d3d9.custom*）写在 <前缀>/dxvk.conf，由
         * WineConfigure 每次启动同步。DXVK 只会读 $DXVK_CONFIG_FILE 或进程工作目录下的
         * dxvk.conf，而工作目录不确定（可能是 exe 目录或 C:\），所以这里显式指过去。
         * 这一项始终下发，包括「DXVK 伪装」关掉的时候：那时文件被删，DXVK 的
         * Config::getUserConfig() 里 !stream 就直接返回空配置（不打日志），等于没配置；
         * 但路径始终指着我们管的那份，它就不会退回去读 exe 目录里随游戏发布的 dxvk.conf。 */
        env.put(DxvkConfig.CONFIG_FILE_ENV,
                DxvkConfig.path(profile.getContainer().getWinePrefixDir()).toString());
        /* 容器里的 nsiproxy 用这个绝对 unix 路径打开 net.shm 映射（见 dlls/nsiproxy.sys/wfnet.c）。
         * 这里给宿主路径，不是 C:\winfusion\net.shm —— 消费方是 unixlib，走的是 open()/mmap()，
         * 没有 C: 到挂载点的映射。文件由 Launcher.startNetShmDriver() 在起 wine 之前建好；
         * 容器侧打不开就退回本地采法，所以这里先注入不存在也没问题。 */
        env.put("WINFUSION_NET_SHM", profile.getContainer().getWinePrefixDir()
                .resolve(WfNetDriver.SHM_DIR_IN_PREFIX)
                .resolve(WfNetDriver.SHM_FILE_NAME)
                .toString());

        /* 安卓侧 HUD 的数据出口。
         *
         * 只下发节点自己的开关与映射路径，不碰 Vulkan 层变量：
         *   - VK_LAYER_PATH 会收窄 loader 的层搜索路径，其他 layer 插件被挤掉；
         *   - VK_INSTANCE_LAYERS 把整条实例层链写死成 MangoHud，多个 layer 无法共存。
         * rootfs 里的标准 loader 会读 usr/share/vulkan/implicit_layer.d 下的清单；
         * 需要额外层时由用户在容器环境变量里自己维护。
         *
         * 节点（src/winfusion_hud.c）只认 WINFUSION_HUD；层被加载后 MangoHud 自己
         * 的绘制仍由 overlay_params.cpp 的 no_display 逻辑控制，两个开关互不干扰。 */
        boolean androidHud = wrapper.getContainerDisplayAndroidHud();
        if (androidHud) {
            env.put("WINFUSION_HUD", "1");
            env.put("WINFUSION_HUD_SHM", profile.getRootfs().getTmpDir()
                    .resolve(WfHudDriver.SHM_FILE_NAME)
                    .toString());
        }

        /* MangoHud 的层加载与自己的 HUD。
         *
         * MANGOHUD=1 走层清单的 enable_environment（和包装器同一套），不再由 app
         * 写死 VK_LAYER_PATH / VK_INSTANCE_LAYERS；其他 layer 插件可以共存。
         *
         * MANGOHUD_CONFIG 决定画不画：
         *   - 「MangoHud HUD」打开：用设置里的配置串；
         *   - 只要采集/注入（安卓 HUD 或只有包装器）：no_display=1。
         * 节点不读 MANGOHUD_CONFIG，采集照常。
         *
         * 不能用 MANGOHUD=0 来隐藏 HUD：包装器会把它改回 1，而且 0 会让层清单的
         * enable_environment 不成立，连层都不加载，自然没有 OpenGL 数据。
         * 用户在容器环境变量里写了 MANGOHUD / MANGOHUD_CONFIG 时最后覆盖这两项。 */
        boolean mangohudHud = wrapper.getContainerDisplayMangohudHud();
        boolean mangohudWrapper = wrapper.getContainerDisplayMangohudWrapper();
        if (androidHud || mangohudHud || mangohudWrapper) {
            env.put("MANGOHUD", "1");
            String mangohudConfig;
            if (mangohudHud) {
                mangohudConfig = wrapper.getContainerDisplayMangohudConfig();
                if (mangohudConfig.isBlank())
                    mangohudConfig = EnvVarPresets.DEFAULT_MANGOHUD_CONFIG;
            } else {
                mangohudConfig = "no_display=1";
            }
            env.put("MANGOHUD_CONFIG", mangohudConfig);
        }

        // ---- 5. 音频与 MIDI ----
        // PULSE_RUNTIME_PATH / PULSE_STATE_PATH 恒为 usr/tmp：守护进程的 unix socket 就在那里
        // （usr/tmp/native）。不给的话客户端只凭 XDG_RUNTIME_DIR 会自己算成
        // usr/tmp/pulse/native —— 差一级目录，表现是「守护进程在跑，客户端永远连不上」。
        // AAudio 直通这条路不经过 libpulse，但 MIDI 合成器可能仍走 pulse，所以照给不误。
        env.put("PULSE_RUNTIME_PATH", tmpDir.toString());
        env.put("PULSE_STATE_PATH", tmpDir.toString());

        // 延迟：这是 libpulse 的客户端变量，不是守护进程的配置项，所以同步下发就够了，
        // 不必重启守护进程，也不用改 daemon.conf。0 及以下只可能来自手改过的旧配置，
        // 当成「不干预」，由 libpulse 用自己的默认值。
        int latency = wrapper.getContainerAudioLatency();
        if (latency > 0)
            env.put(ENV_PULSE_LATENCY,
                    String.valueOf(Math.max(LATENCY_MIN, Math.min(LATENCY_MAX, latency))));

        // MIDI 合成器的三件套。链路：游戏 → winmm → 内置 midimap.dll（按名字加载的那一个）
        // → 同进程的 midimap.so → dlopen rootfs 的 libfluidsynth.so。整条链路都在 wine 进程里，
        // winfusion 侧既没有网桥也没有独立的合成器进程；那些参数只能靠环境变量送进去。
        List<Path> soundfonts = profile.getSoundfontPaths();
        if (!soundfonts.isEmpty())
            env.put(ENV_MIDI_SOUNDFONT, joinPaths(soundfonts));
        String midiDriver = wrapper.getContainerAudioMIDIDriver();
        // auto 不能注入：fluidsynth 不认识这个名字，注入后它会对所有后端都建失败
        if (!midiDriver.isEmpty() && !MIDI_DRIVER_AUTO.equals(midiDriver))
            env.put(ENV_MIDI_AUDIO_DRIVER, midiDriver);
        // 与 MIDI 测试页共用同一条换算，否则同一个数值在容器里和调试页里响度不一致
        env.put(ENV_MIDI_GAIN, String.format(Locale.ROOT, "%.3f",
                FluidSynthServer.gainForVolumeGain(wrapper.getContainerAudioMIDIVolumeGain())));

        // ---- 6. 宿主建的两条通道 ----
        env.put(SHM_KEY, tmpDir.resolve(SHM_SOCKET_NAME + "-" + SHM_SOCKET_ID).toString());
        env.put("WAYLAND_DISPLAY", WAYLAND_SOCKET_NAME + "-" + WAYLAND_SOCKET_ID);

        // ---- 7. 设置项与调试开关 ----
        // 手柄走哪条 API 是容器设置里的一项（设置 → 输入），不再是环境变量行。
        // wine 侧只认这个名字，所以在这里注回去。老容器里可能还留着一行同名环境变量，
        // 那一行属于用户列表，会在最后覆盖这里，仍然有效。
        env.put(EnvVarPresets.GAMEPAD_API, wrapper.getContainerInputGamepadApi().option());

        // 未选择任何调试频道时不注入 WINEDEBUG：让 Wine 用它自身的默认值（err / warn / fixme
        // 级别的消息照常输出）。注入 -all 会把包括 err / fixme 在内的输出全部静音，
        // 日志弹窗与日志文件就永远是空的，用户看到的现象正是"日志功能坏了"。
        // 唯一的例外是用户明确关掉了日志总开关 —— 那时 getWineDebugValue() 直接给出 -all，
        // 静音本身就是他要的（见 DebugSettingsConfig.isLogEnabled）。
        DebugSettingsConfig debugConfig = DebugSettingsConfig.getInstance();
        String wineDebug = debugConfig.getWineDebugValue();
        if (wineDebug != null)
            env.put("WINEDEBUG", wineDebug);
        env.put("BOX64_LOG", String.valueOf(debugConfig.getBox64LogLevel()));
        // DXVK 的日志等级。DXVK 认 none/error/warn/info/debug，没设时它自己按 info
        // 往游戏目录写 dxvk.log；这里始终明确给出一个值，默认 none。
        env.put("DXVK_LOG_LEVEL", debugConfig.getDxvkLogLevel());
        // winfusion WSI 的日志等级。读它的是 rootfs 里 libvulkan_wrapper.so 的那个
        // winfusion wayland 后端（bionic-rootfs 的 projects/bionic-vulkan-wrapper，补丁
        // 0018），诊断行走 wine 的 stderr，最后落进 wine_logs.txt。
        //
        // 只有 Wrapper 驱动这条路上有人读，所以只在 vulkanWrapper 时注入：选了 mesa
        // 驱动包就干脆没这一项，日志里也不会冒出一个没人读的变量。默认 none（见
        // SettingKeys.DebugWsiLog），逐帧与逐张的行要显式抬到 info / trace 才有。
        // 用户在容器环境变量里写了同名项会盖住这里（见下面第 8 节）。
        if (vulkanWrapper)
            env.put("WF_WSI_LOG_LEVEL", debugConfig.getWsiLogLevel());

        // ---- 8. 用户自己加的环境变量 ----
        // 放在 app 下发之后：容器设置里的同名项覆盖上面 app 下发的所有值（包括 WINEDEBUG、
        // MESA_LOADER_DRIVER_OVERRIDE 这类调试开关），现场改一个变量就能换行为，
        // 不用重新出包。代价是 HOME、WINEPREFIX、WAYLAND_DISPLAY 这些也能被覆盖，
        // 设置的人自己承担。WINEESYNC / WINENTSYNC 是唯一例外，见第 9 节。
        EnvVars userVars = new EnvVars(wrapper.getContainerEnvVars());
        for (String name : userVars)
            env.put(name, userVars.get(name));

        // ---- 9. Wine 同步方式 ----
        // 由「容器设置 → Wine → 同步方式」独占，放在用户环境变量之后强制清理：
        // WINEESYNC 与 WINENTSYNC 只能存在一个，选 wineserver 时两个都不写。
        // 老容器环境变量里残留的同名行也会在这里被覆盖，避免设置与旧行打架。
        env.remove(EnvVarPresets.WINEESYNC);
        env.remove(EnvVarPresets.WINENTSYNC);
        switch (wrapper.getContainerWineSync()) {
            case Esync -> env.put(EnvVarPresets.WINEESYNC, "1");
            case Ntsync -> env.put(EnvVarPresets.WINENTSYNC, "1");
            case Wineserver -> {
            }
        }

        return env;
    }

    /**
     * 需要时把 mangohud 包装器插到命令行最前面，得到
     * {@code sh <rootfs>/usr/bin/mangohud [box64] wine ...}。
     *
     * <p>
     * 包装器负责 {@code MANGOHUD=1} 与预加载 {@code libMangoHud_shim.so}。只有这条路径
     * 能接管纯 OpenGL 驱动的 EGL swap；只靠 Vulkan 层时，能抓到的是 zink 转译出来的
     * Vulkan，不是真正走 GL 的驱动。
     * </p>
     *
     * <p>
     * 用 {@code /system/bin/sh} 解释而不直接 exec 脚本：bionic rootfs 不是 chroot，
     * 脚本的 {@code #!/bin/sh} 会在 Android 的真根上解析，老系统不一定有 {@code /bin/sh}。
     * </p>
     *
     * @throws IllegalArgumentException 开了开关但 rootfs 里没有包装器
     */
    static void prependMangohudWrapper(@NonNull List<String> command, @NonNull Profile profile) {
        if (!profile.getSettingWrapper().getContainerDisplayMangohudWrapper())
            return;

        Path wrapper = profile.getRootfs().getRootfsDir().resolve(MANGOHUD_WRAPPER_PATH);
        if (!Files.isRegularFile(wrapper))
            throw new IllegalArgumentException(
                    "MangoHud wrapper is missing from rootfs: " + wrapper);

        command.add(0, wrapper.toString());
        command.add(0, "/system/bin/sh");
    }

    /**
     * 算出这次启动要执行的命令行。
     *
     * <p>
     * 三条分支互相并列，差别只在最后跑什么：容器跑桌面壳（或指定程序），快捷方式跑它自己的目标。
     * box64 只在 x86_64 的 wine 上才需要包一层 —— arm64ec 的 wine 是 aarch64 原生二进制。
     * </p>
     */
    @NonNull
    public static String[] command(@NonNull Profile profile) {
        if (profile.getWineBinaryPath() == null ||
                (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
            throw new IllegalArgumentException("Binary path is not set.");

        List<String> command = new ArrayList<>();
        if (!profile.isArm64EC())
            command.add(profile.getBox64BinaryPath().toString());
        command.add(profile.getWineBinaryPath().toString());
        prependMangohudWrapper(command, profile);
        command.add("explorer.exe");
        /* 必须和合成器输出同尺寸（含方向换算），否则 Windows 桌面比画面窄/高，四周露黑边。 */
        command.add("/desktop=shell,"
                + profile.getSettingWrapper().getContainerOutputResolution().toLowerCase());

        if (profile.getMode() == LaunchMode.Shortcut) {
            String target = profile.getSettingWrapper().getShortcutInfoTarget();
            if (target == null || target.isEmpty())
                throw new IllegalArgumentException("Shortcut target is not set.");
            command.add(target);
            String args = profile.getSettingWrapper().getShortcutInfoExecArgs();
            if (args != null && !args.isEmpty())
                command.addAll(Arrays.asList(args.trim().split("\\s+")));
            return command.toArray(new String[0]);
        }

        if (profile.getExecPath() == null) {
            // 容器默认跑桌面壳。wfm.exe 装在 drive_c/windows（Windows 的 PATH 里），由容器侧的
            // winfusionhelper.exe 用 /exec 按名字起（见 Launcher#startHelperAgent）；explorer
            // 只负责建虚拟桌面，命令行上不带任何程序。
            return command.toArray(new String[0]);
        }
        command.add(profile.getExecPath());
        return command.toArray(new String[0]);
    }

    /**
     * 音色库路径拼成 {@code WINE_MIDI_SOUNDFONT} 认的那一串：{@code :} 分隔，顺序即加载顺序。
     * 应用内的路径里不会有 {@code :}，所以不需要转义。
     */
    @NonNull
    private static String joinPaths(@NonNull List<Path> paths) {
        StringBuilder builder = new StringBuilder();
        for (Path path : paths) {
            if (builder.length() > 0)
                builder.append(':');
            builder.append(path);
        }
        return builder.toString();
    }

    @NonNull
    private static String resolveWineLocale(String region) {
        if (region != null && !region.isEmpty() &&
                region.matches("[a-zA-Z]{2,3}_[a-zA-Z]{2}"))
            return region + ".UTF-8";
        return resolveWineLocale();
    }

    @NonNull
    private static String resolveWineLocale() {
        Locale locale = Locale.getDefault();
        String language = locale.getLanguage();
        String country = locale.getCountry();
        String name;
        if ("zh".equals(language) && !"TW".equals(country) && !"HK".equals(country))
            name = "zh_CN";
        else if ("en".equals(language) || language.isEmpty())
            name = "en_US";
        else if (country.isEmpty())
            name = language;
        else
            name = language + "_" + country;
        return name + ".UTF-8";
    }
}
