package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.R;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.env.Drives;
import com.winfusion.core.gpu.DxvkConfig;
import com.winfusion.core.gpu.WfGpuPreset;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.time.VirtualClock;
import com.winfusion.core.wallpaper.WineThemeManager;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LaunchPlan;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.launcher.WineServerUtils;
import com.winfusion.feature.launcher.log.WineLogFile;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.util.Map;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Objects;

/**
 * wine 这一步：定位二进制、铺 FEX（arm64ec 时）、初始化前缀、挂盘、上壁纸。
 *
 * <p>
 * 顺序是有因果的：FEX 的 DLL 必须在 wineboot 之前进 wine 本体（首次启动前缀还没建，
 * 由 wineboot 从本体复制过去）；挂盘与壁纸必须在前缀建好之后 —— 前者要往
 * {@code dosdevices} 写软链，后者要改 {@code user.reg}；而这两件事之前先要把 wineserver
 * 结束掉，否则它的内存缓存会把直接写进 {@code user.reg} 的改动盖回去。
 * </p>
 *
 * <p>
 * 这里不再写环境变量，那些由 {@link com.winfusion.feature.launcher.LaunchPlan} 一处算。
 * </p>
 */
public class WineConfigure extends Configure {

    private static final String TAG = "WineConfigure";

    /** ARM64EC 的 64 位转译器，fex 包恒定提供。 */
    private static final String FEX_ARM64EC_DLL = "libarm64ecfex.dll";
    /** FEX 自带的 32 位（wow64）后端，HODLL 选 FEX 时生效。 */
    private static final String FEX_WOW64_DLL = "libwow64fex.dll";
    /** box64 的 32 位（wow64）后端，HODLL 选 wowbox64 时来自它自己的增量包。 */
    private static final String WOWBOX64_DLL = "wowbox64.dll";
    /** box64 的 64 位（ARM64EC）后端，与 FEX 的 libarm64ecfex.dll 二选一。 */
    private static final String BOX64EC_DLL = "box64ec.dll";

    /**
     * 要装进容器前缀的 Windows 字体：rootfs-extra 把它们放在
     * {@code rootfs/usr/share/fonts}，这里按名字复制进前缀的
     * {@code drive_c/windows/Fonts}（Windows 的字体目录）。
     */
    private static final String[] WINDOWS_FONT_FILES = {
            "arialbd.ttf", "arial.ttf", "courbd.ttf", "cour.ttf", "georgia.ttf",
            "malgun.ttf", "micross.ttf", "msgothic.ttc", "msyh.ttc", "nirmala.ttf",
            "simsun.ttc", "times.ttf",
    };

    /**
     * wineboot 按当时的字体算出来的桌面度量（行高、字宽、滚动条等）。
     * 删掉它，下一次 wine 启动会按当前的 windows/Fonts 重新生成。
     */
    private static final String WINDOW_METRICS_KEY =
            "HKEY_CURRENT_USER\\Control Panel\\Desktop\\WindowMetrics";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        setupWineBinaryPath(profile);
        setupFexBinary(profile, context);
        boolean prefixCreated = setupWinePrefixIfNeeded(profile, context);
        /* 字体每次都对齐一遍：前缀可能是用旧包建的，或者 rootfs 刚换成带
         * rootfs-extra 的版本。按「缺了才拷、大小变了才拷」判断，正常启动
         * 只有十几次 stat，不会碰那几十 MB 的文件。 */
        try {
            installFonts(profile.getContainer().getWinePrefixDir());
        } catch (IOException e) {
            throw new LauncherException(e);
        }
        /* wineboot 建前缀时是拿当时的字体算的度量，之后把字体补进 windows/Fonts
         * 不会让它重算。删掉这个键，下一次 wine 启动（就是马上要起的容器）会按
         * 新字体重新生成，这是控件文字发糊的根因。只在前缀刚建好时做：已有前缀
         * 的键可能是用户自己调过的，不能每次启动都抹掉。 */
        if (prefixCreated)
            deleteWindowMetrics(profile, context);
        // 结束可能残留的 wineserver（首次启动由 wineboot 拉起，或上次异常退出遗留）。
        // wineserver 会把注册表缓存在内存中，后续直接改写 user.reg 会被它无视甚至回写覆盖，
        // 导致壁纸等配置在首次启动时不生效 —— 所以必须排在下面那些写文件的动作之前。
        WineServerUtils.stop(profile, context);
        linkDrives(profile);
        applyWallpaper(profile, context);
        applyGpuSpoof(profile, context);
        applyRuntimeSettings(profile);
        applyServicesLevel(profile);
        applyClockOffset(profile, context);
        /* 开始菜单每次启动对齐一遍：十几次文件操作，换掉「改描述还得动版本号」那套。
         * 与注册表无关，所以放在 wineserver 已停之后没有额外约束。失败只影响菜单
         * 外观，容器照常启动。 */
        try {
            WineStartMenuInstaller.install(context, profile.getContainer());
        } catch (IOException e) {
            Log.w(TAG, "Failed to generate the start menu.", e);
            warn(context.getString(R.string.launch_warning_startmenu));
        }
    }

    @Override
    public int stageResId() {
        return R.string.wine;
    }

    /**
     * 定位 wine 本体与二进制。
     * <p>
     * 具体逻辑在 {@link WineBinaryUtils#resolve(Profile)}：它按 <b>真实二进制的 ELF 架构</b>
     * 决定走 box64 还是 FEX。本类后续用的 {@link Profile#isArm64EC()} 也以这次探测为准，
     * 但它已不要求「先解析」—— 万一哪个调用点跑在解析之前，{@link Profile#isArm64EC()} 会
     * 自己读一次 ELF 头（见 {@link WineBinaryUtils#ensureArchResolved(Profile)}）。启动链上
     * {@link Box64Configure} 比本类更早，第一次解析实际发生在 {@code Launcher} 中
     * （同一次启动内重复调用是空操作）。
     * </p>
     */
    private void setupWineBinaryPath(@NonNull Profile profile) throws LauncherException {
        WineBinaryUtils.resolve(profile);
    }

    /**
     * 按容器配置重建 {@code dosdevices} 下的盘符软链。
     * <p>
     * 除 z: 外的全部盘软链每次启动都重建，使配置变更立即生效；z: 是 wineboot 的默认指向，不管理。
     * </p>
     */
    private void linkDrives(@NonNull Profile profile) throws LauncherException {
        Path prefixDir = profile.getContainer().getWinePrefixDir();
        Path dosdevices = prefixDir.resolve("dosdevices");
        try {
            Files.createDirectories(dosdevices);
            clearManagedSymlinks(dosdevices);
            linkSystemDrive(dosdevices, prefixDir);
            linkUserDrives(dosdevices, profile);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    /** 删除 dosdevices 下所有 {@code <盘符>:} 软链，保留 z:（wineboot 默认，不管理）。 */
    private void clearManagedSymlinks(@NonNull Path dosdevices) throws IOException {
        if (!Files.isDirectory(dosdevices))
            return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dosdevices)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (name.length() == 2 && name.charAt(1) == ':' &&
                        Character.isLowerCase(name.charAt(0)) && name.charAt(0) != 'z')
                    Files.deleteIfExists(entry);
            }
        }
    }

    /** 创建 drive_c 目录并确保 c: 指向它。 */
    private void linkSystemDrive(@NonNull Path dosdevices, @NonNull Path prefixDir)
            throws IOException {
        Path driveC = prefixDir.resolve("drive_c");
        Files.createDirectories(driveC);
        Files.createSymbolicLink(dosdevices.resolve("c:"), Paths.get("../drive_c"));
    }

    /** 按容器配置创建自定义盘软链。 */
    private void linkUserDrives(@NonNull Path dosdevices, @NonNull Profile profile)
            throws IOException {
        Drives drives = new Drives(profile.getSettingWrapper().getContainerDrives());
        for (String letter : drives) {
            String path = drives.get(letter);
            if (path.isEmpty())
                continue;
            Path target = Paths.get(path);
            Files.createSymbolicLink(
                    dosdevices.resolve(letter.toLowerCase(Locale.ENGLISH) + ":"),
                    target.toAbsolutePath());
        }
    }

    /**
     * 应用容器的桌面壁纸与配色。
     * <p>
     * 读取设置里的壁纸主题字符串，按需把用户图片（或内置默认图）转成 BMP，并写入前缀的
     * {@code user.reg}（{@code Control Panel\Desktop\Wallpaper} 与 {@code Control Panel\Colors}）。
     * </p>
     * <p>
     * 失败只报警告，不抛异常：壁纸是纯观感的东西，图片解不出来、{@code user.reg} 里那两条键
     * 写不进去，都不该成为进不去容器的理由。以前这里抛 {@link LauncherException}，结果是
     * 一个必须确认、点完就退出的对话框——用户连进去改壁纸设置的机会都没有。
     * </p>
     */
    private void applyWallpaper(@NonNull Profile profile, @NonNull Context context) {
        String value = profile.getSettingWrapper().getContainerWallpaper();
        // 壁纸按桌面分辨率出图：Wine 是直接铺满的，给低分辨率的图就等于让它在高分辨率下
        // 硬拉伸（4:3 桌面上还会整体变形）。分辨率改过之后下次启动会重新生成。
        String resolution = profile.getSettingWrapper().getContainerOutputResolution();
        try {
            WineThemeManager.apply(context, profile.getContainer(), value, resolution);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to apply wallpaper.", e);
            warn(context.getString(R.string.launch_warning_wallpaper));
        }
    }

    /**
     * 按设置伪装（或恢复）显卡。
     * <p>
     * 两个消费方各有一档开关，缺一个就有一半场合看不到效果：
     * </p>
     * <ul>
     *     <li><b>wined3d</b>（选「Wine 自带实现」时生效）：由
     *     {@code ContainerGraphicsGpuSpoof} 这个总开关决定，写前缀 {@code user.reg} 里
     *     {@code HKCU\Software\Wine\Direct3D} 的 {@code VideoPciVendorID} / {@code VideoPciDeviceID}，
     *     它拿这对号去自己的显卡表里换掉真实设备（描述、厂商号、设备号、显存都跟着换），
     *     见 {@link WineRegistryConfigurator#applyGpuIdentity}；</li>
     *     <li><b>DXVK</b>（默认的 DirectX 8-11 实现）：它是原生 DLL，压根不看注册表，
     *     只认 {@code dxvk.conf} 里的 {@code dxgi.custom*} / {@code d3d9.custom*}，
     *     所以另有一档 {@code ContainerGraphicsDxvkGpuSpoof}，见 {@link DxvkConfig}。</li>
     * </ul>
     * <p>
     * 总开关关掉时两处都清掉，让程序重新看到 Android GPU 本身；只关 DXVK 那一档时
     * 注册表照写、{@code dxvk.conf} 删掉，用来单独对照两条路的效果。
     * </p>
     * <p>
     * 注册表那段必须在 {@link WineServerUtils#stop} 之后：wineserver 会把内存里的注册表回写磁盘，
     * 早写会被盖掉。
     * </p>
     * <p>
     * 这里失败只记日志、不抛异常：伪装是「让程序把本机 GPU 认成另一块卡」的兼容手段，
     * 写不进去顶多是程序看到真实设备，没必要因此让整个容器起不来。
     * </p>
     */
    private void applyGpuSpoof(@NonNull Profile profile, @NonNull Context context) {
        SettingWrapper wrapper = profile.getSettingWrapper();
        Path prefixDir = profile.getContainer().getWinePrefixDir();
        try {
            Path userRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.User);
            WfGpuPreset gpu = wrapper.getContainerGraphicsGpuSpoof()
                    ? WfGpuPreset.from(context, wrapper.getContainerGraphicsGpuPreset())
                    : null;
            // 两处都写，不看当前选的是 DXVK 还是 wined3d：用户选的是「伪装成哪块卡」，
            // 跟 DirectX 走哪个实现无关，切换实现时不该要求他再动一次开关。
            // 多写的那份在没有对应实现时不会被读，留着也不碍事。
            if (gpu != null)
                WineRegistryConfigurator.applyGpuIdentity(userRegistry, gpu.vid(), gpu.did());
            else
                WineRegistryConfigurator.clearGpuIdentity(userRegistry);

            // 这一份 dxvk.conf 同时承载伪装与「图形 -> DXVK 设置」，由 DxvkConfig 统一生成：
            // 分两处写会互相覆盖。没有伪装也没有需要写的设置项时删掉文件，不留空壳。
            Map<String, String> dxvkOptions = DxvkConfig.fromSettings(wrapper);
            if (gpu == null && dxvkOptions.isEmpty())
                DxvkConfig.delete(prefixDir);
            else
                DxvkConfig.write(prefixDir, gpu, dxvkOptions);
        } catch (IOException | RegistryException e) {
            Log.w(TAG, "Failed to apply GPU identity, the container will report the real GPU.", e);
        }
    }

    /**
     * 把设置页里的 wined3d / Windows 版本 / 鼠标行为同步进前缀的 {@code user.reg}。
     * <p>
     * 三组目标键分别是 {@code HKCU\Software\Wine\Direct3D}、{@code HKCU\Software\Wine}
     * 与 {@code HKCU\Software\Wine\DirectInput}。设置页里标着「自动」的项一律不写 ——
     * 注册表里那条值会被删掉，退回 wine 自己的默认，这样换过一次再改回自动不会留下旧值。
     * </p>
     * <p>
     * 与 {@link #applyGpuSpoof} 一样必须排在 {@link WineServerUtils#stop} 之后
     * （wineserver 会把内存里的注册表回写覆盖磁盘上的改动），失败也只记日志不抛异常：
     * 这几项都是兼容性调优，写不进去顶多是按默认跑，没必要让容器起不来。
     * </p>
     */
    /**
     * 对比前缀里 wined3d 设置的实际值与上次写入的快照。
     *
     * <p>用途是区分「设置页改的」和「外部导入的 {@code .reg}」：两者都落在同一组注册表
     * 值上，只看设置页会把用户导入的配置当成过期状态清掉。</p>
     *
     * <ul>
     *     <li>实际值与设置页一致：没被外部改过，返回 false，调用方照常按设置页写入；</li>
     *     <li>不一致：外部改过，把实际值同步进设置页并返回 true，调用方这次不写这三组，
     *     以免覆盖导入的配置。</li>
     * </ul>
     *
     * <p>快照为空（从未写过）时按「没改过」处理：新容器第一次启动时前缀里本来就没有
     * 这几个键，读出来的默认值与设置页默认一致，不需要特判。</p>
     *
     * @return 是否检测到外部修改
     */
    public static boolean syncWined3dSettingsFromPrefix(@NonNull Container container,
                                                         @NonNull SettingWrapper wrapper,
                                                         @NonNull Path userRegistry)
            throws IOException, RegistryException {
        String snapshot = wrapper.getContainerInstalledWined3dSnapshot();
        if (snapshot.isEmpty())
            return false;

        int[] actual = WineRegistryConfigurator.readWined3dSettings(userRegistry);
        String expected = wrapper.getContainerGraphicsWined3dMaxShaderModel() + "|"
                + wrapper.getContainerGraphicsWined3dSampleCount() + "|"
                + (wrapper.getContainerGraphicsWined3dFfpHlsl() ? 1 : 0);
        String found = actual[0] + "|" + actual[1] + "|" + actual[2];
        if (expected.equals(found))
            return false;

        // 前缀里的值变了：以它为准更新设置项，下次打开设置页就能看到导入后的状态
        Log.i(TAG, "wined3d settings changed outside: " + snapshot + " -> " + found);
        wrapper.setContainerGraphicsWined3dMaxShaderModel(String.valueOf(actual[0]));
        wrapper.setContainerGraphicsWined3dSampleCount(String.valueOf(actual[1]));
        wrapper.setContainerGraphicsWined3dFfpHlsl(actual[2] != 0);
        container.saveConfig();
        return true;
    }

    /** 正数原样返回，0 或负数按「不写」返回 null。 */
    @Nullable
    private static Integer positiveOrNull(int value) {
        return value > 0 ? Integer.valueOf(value) : null;
    }

    private void applyRuntimeSettings(@NonNull Profile profile) {
        SettingWrapper wrapper = profile.getSettingWrapper();
        try {
            Path userRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.User);

            SettingOptions.Wined3dRenderer renderer =
                    SettingOptions.Wined3dRenderer.from(wrapper.getContainerRegistryRenderer());
            SettingOptions.Wined3dShaderBackend shaderBackend =
                    SettingOptions.Wined3dShaderBackend.from(wrapper.getContainerRegistryShaderBackend());
            SettingOptions.Wined3dStrictShaderMath strictShaderMath =
                    SettingOptions.Wined3dStrictShaderMath.from(
                            wrapper.getContainerRegistryStrictShaderMath());
            int videoMemoryMb = wrapper.getContainerRegistryVideoMemory();

            // wined3d 那三组设置可能是用户从游戏那边导入 .reg 写进来的，不一定是设置页写的。
            // 前缀里的实际值和上次写入的快照一致 → 没人动过，按设置页同步；不一致 → 外部
            // 改过，反过来把实际值同步进设置页，避免把用户导入的配置清掉。
            boolean wined3dChangedExternally =
                    syncWined3dSettingsFromPrefix(profile.getContainer(), wrapper, userRegistry);

            WineRegistryConfigurator.applyDirect3DSettings(userRegistry,
                    // csmt 的取值恰好就是注册表里的位标志本身（0 / 1 / 3），直接转数字
                    Integer.valueOf(SettingOptions.Wined3dCsmt
                            .from(wrapper.getContainerRegistryCsmt()).option()),
                    renderer == SettingOptions.Wined3dRenderer.Auto ? null : renderer.option(),
                    shaderBackend == SettingOptions.Wined3dShaderBackend.Auto
                            ? null : shaderBackend.option(),
                    videoMemoryMb > 0 ? videoMemoryMb : null,
                    strictShaderMath == SettingOptions.Wined3dStrictShaderMath.Auto
                            ? null : Integer.valueOf(strictShaderMath.option()),
                    wined3dChangedExternally ? null
                            : positiveOrNull(wrapper.getContainerGraphicsWined3dMaxShaderModel()),
                    wined3dChangedExternally ? null
                            : positiveOrNull(wrapper.getContainerGraphicsWined3dSampleCount()),
                    wined3dChangedExternally ? null
                            : (wrapper.getContainerGraphicsWined3dFfpHlsl()
                                    ? Integer.valueOf(1) : null));

            // 记下本次设置页侧的值，作为下次启动的比对基准
            wrapper.setContainerInstalledWined3dSnapshot(
                    wrapper.getContainerGraphicsWined3dMaxShaderModel() + "|"
                            + wrapper.getContainerGraphicsWined3dSampleCount() + "|"
                            + (wrapper.getContainerGraphicsWined3dFfpHlsl() ? 1 : 0));

            SettingOptions.WindowsVersion version = SettingOptions.WindowsVersion.from(
                    wrapper.getContainerRegistryWindowsVersion());
            WineRegistryConfigurator.applyWindowsVersion(userRegistry,
                    version == SettingOptions.WindowsVersion.Auto ? null : version.option());

            SettingOptions.MouseWarp mouseWarp = SettingOptions.MouseWarp.from(
                    wrapper.getContainerRegistryMouseWarp());
            WineRegistryConfigurator.applyMouseWarp(userRegistry,
                    mouseWarp == SettingOptions.MouseWarp.Auto ? null : mouseWarp.option());
        } catch (IOException | RegistryException e) {
            Log.w(TAG, "Failed to apply Direct3D / Windows version / mouse settings.", e);
        }
    }

    /**
     * 按服务档位改写前缀 {@code system.reg} 里各服务的 {@code Start}。
     *
     * <p>
     * 写的是 {@code HKLM\System\CurrentControlSet\Services\<名字>\Start}：正常写回各自的
     * 默认值、基本关掉那批与游戏无关的常驻服务、激进连 nsiproxy / MSIServer / FontCache
     * 一起关。激进还有一步在容器侧：{@code winfusionhelper.exe /killservices} 把已经跑着的
     * services.exe 收掉，那一步由 {@code Launcher} 传参，不在注册表这一层。
     * </p>
     * <p>
     * 必须排在 {@link WineServerUtils#stop} 之后：wineserver 会把内存里的注册表回写磁盘，
     * 先写会被它盖回去。失败只报警告 —— 服务表没改成不拦容器启动。
     * </p>
     *
     * @param profile 启动配置
     */
    private void applyServicesLevel(@NonNull Profile profile) {
        Path systemRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.System);
        String level = profile.getSettingWrapper().getContainerServicesLevel().option();
        try {
            if (WineRegistryConfigurator.applyServiceStartTypes(systemRegistry, level))
                Log.i(TAG, "Applied service level: " + level);
        } catch (IOException | RegistryException e) {
            Log.w(TAG, "Failed to apply the service level.", e);
        }
    }

    /**
     * 把容器的「虚拟时间」落成前缀 {@code system.reg} 里
     * {@code HKLM\Software\Wine\Clock} 的 {@code RealtimeOffset}（REG_QWORD，秒）。
     * <p>
     * 偏移按目标时刻与当下现算；没设虚拟时间就删掉那个键值，wine 回到真实时间。
     * 读它的是 wine 侧的 {@code patches/time}（ntdll 与 wineserver 各一处），
     * 补丁没打上时这个键没有读者。
     * </p>
     * <p>
     * 与 {@link #applyServicesLevel} 一样必须排在 {@link WineServerUtils#stop} 之后。
     * wine 两侧都只在启动时读一次这个值，所以容器跑着的时候改设置不影响这一轮。
     * </p>
     *
     * @param profile 启动配置
     * @param context 上下文，取提示文案用
     */
    private void applyClockOffset(@NonNull Profile profile, @NonNull Context context) {
        Path systemRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.System);
        SettingWrapper wrapper = profile.getSettingWrapper();
        Long offset = wrapper.getContainerClockOffsetSeconds();
        try {
            if (WineRegistryConfigurator.applyClockOffset(systemRegistry, offset))
                Log.i(TAG, offset == null ? "Cleared the fake clock offset."
                        : "Applied fake clock offset: " + offset + " seconds");
        } catch (IOException | RegistryException e) {
            Log.w(TAG, "Failed to apply the fake clock offset.", e);
            return;
        }

        // 写没写成都要提示一句：上一轮写进去的偏移这轮不会再改注册表，而容器会一直活在
        // 假的日期里。忘了关是最难查的一种现象，所以在启动时就把它摆到用户眼前。
        if (offset != null) {
            LocalDateTime target = VirtualClock.parse(wrapper.getContainerTimeOffset());
            if (target != null)
                warn(context.getString(R.string.virtual_time_launch_notice, VirtualClock.format(target)));
        }
    }

    /**
     * wine 二进制为 aarch64（即 ARM64EC Wine，见 {@link Profile#isArm64EC()}）时，
     * 把选中的 FEX 二进制解压到 wine 本体与 wine 前缀。
     * <p>
     * FEX 包内为 system32 结构，解压后把其 DLL 同时写入：
     * <ul>
     *     <li>wine 本体的 {@code lib/wine/aarch64-windows} 与 {@code lib/wine/i386-windows}（直接覆盖）；</li>
     *     <li>wine 前缀的 {@code system32} 与 {@code syswow64}（前缀存在且这两个目录存在时才写）。</li>
     * </ul>
     * 在 wineboot 之前执行：首次启动前缀尚未初始化时跳过前缀写入，
     * 由 wineboot 从 wine 本体复制；已初始化（切换 FEX 版本）时则覆盖前缀中的旧 DLL。
     * 已解压、版本一致<b>且 wine 本体里的 DLL 还在</b>时跳过（见 {@link #fexDllsInstalled}）。
     * </p>
     */
    private void setupFexBinary(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        // 走 FEX 还是 box64 由 wine 二进制的真实 ELF 架构决定（见 WineBinaryUtils），
        // 不看版本号标签：x86_64 的 wine 交给 box64，塞 FEX dll 进去毫无意义。
        if (!profile.isArm64EC())
            return;
        String fexVersion = profile.getSettingWrapper().getContainerFexVersion();
        Path wineHome = profile.getWineHome();
        if (wineHome == null)
            throw new LauncherException("Wine home is not configured.");

        // 两层的后端各自由一个开关决定：
        //   64 位（x86-64）：HODLL64，FEX 的 libarm64ecfex.dll 或 box64ec.dll
        //   32 位（x86-32）：HODLL，FEX 的 libwow64fex.dll 或 wowbox64.dll
        // 两者独立，组合可以是 FEX+FEX、FEX+wowbox64、box64ec+FEX、box64ec+wowbox64。
        SettingWrapper wrapper = profile.getSettingWrapper();
        boolean box64ec = wrapper.isContainerBox64EcSelected();
        boolean wowBox64 = wrapper.isContainerWowBox64Selected();

        boolean needFexArm64ec = !box64ec;
        boolean needFexWow64 = !wowBox64;
        if ((needFexArm64ec || needFexWow64) && !fexVersion.isEmpty()) {
            installFexPackage(profile, context, fexVersion, wineHome,
                    needFexArm64ec, needFexWow64);
        }

        if (box64ec)
            installBox64EcPackage(profile, context, wineHome);

        if (wowBox64)
            installWowBox64Package(profile, context, wineHome);
    }

    /**
     * 解压 fex 包并写入 wine 本体与前缀。
     * <p>
     * 只复制当前真正需要的 DLL：64 位后端选 FEX 时复制 {@code libarm64ecfex.dll}，
     * 32 位后端选 FEX 时复制 {@code libwow64fex.dll}；两个都没选时本方法不会被调用。
     * 用不上的 DLL 留在本体里，会让产物校验和用户判断都被混淆。
     * </p>
     */
    private void installFexPackage(@NonNull Profile profile, @NonNull Context context,
                                   @NonNull String fexVersion, @NonNull Path wineHome,
                                   boolean needArm64ec, boolean needWow64)
            throws LauncherException {
        // 版本记录不能单独当作「已经装好了」：它是 SharedPreferences 里的全局值，产物却在
        // wine 本体里 —— rootfs 重装、换 wine 包、手动删目录都会把产物带走而记录仍在。
        // 只看版本号会在这里提前返回，让容器永远缺 FEX 而且没有自愈机会（唯一的手动绕过
        // 办法是改一次 FEX 版本号）。故与 ensureBox64 / ensureMesa 一致，一并校验产物本身。
        if (Objects.equals(fexVersion, BuiltinManager.getRecordedFexVersion(context))
                && fexDllsInstalled(wineHome, needArm64ec, needWow64))
            return;

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(profile.getFilesDir(), "fex-extract-");
            extractFexPackage(context, fexVersion, tempDir);
            Path fexSystem32 = tempDir.resolve("system32");
            if (!Files.isDirectory(fexSystem32))
                throw new LauncherException("FEX package has no system32 dir: " + fexVersion);

            // 只复制这一轮真正需要的 DLL。缺哪件都应当直接报错，而不是留一半。
            Path staging = tempDir.resolve("fex-selected");
            Files.createDirectories(staging);
            if (needArm64ec) {
                Files.copy(fexSystem32.resolve(FEX_ARM64EC_DLL), staging.resolve(FEX_ARM64EC_DLL),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            if (needWow64) {
                Files.copy(fexSystem32.resolve(FEX_WOW64_DLL), staging.resolve(FEX_WOW64_DLL),
                        StandardCopyOption.REPLACE_EXISTING);
            }

            // wine 本体：64 位与 32 位目录都放一份，直接覆盖
            copyFiles(staging, wineHome.resolve("lib/wine/aarch64-windows"));
            copyFiles(staging, wineHome.resolve("lib/wine/i386-windows"));

            // wine 前缀：存在且 system32/syswow64 就位才写
            Path prefixDir = profile.getContainer().getWinePrefixDir();
            Path system32 = prefixDir.resolve("drive_c/windows/system32");
            Path syswow64 = prefixDir.resolve("drive_c/windows/syswow64");
            if (Files.isDirectory(system32) && Files.isDirectory(syswow64)) {
                copyFiles(staging, system32);
                copyFiles(staging, syswow64);
            }

            BuiltinManager.recordFexVersion(context, fexVersion);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            throw new LauncherException("Failed to extract FEX: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                try {
                    FileUtils.deleteDirectories(tempDir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * 解压 wowbox64 增量包并把 {@code wowbox64.dll} 写进 wine 本体与前缀。
     * <p>
     * 只在 HODLL 选了 wowbox64 时调用。包不存在时<b>不抛异常</b>，只打日志并让调用方
     * 回落 —— 那时 wine 本体里已经有 {@code libwow64fex.dll} 吗？不一定（HODLL=1 时
     * 上面没复制它）。所以这里失败会显式补一份 FEX 自带的 wow64 后端，保证 32 位能用。
     * </p>
     */
    private void installWowBox64Package(@NonNull Profile profile, @NonNull Context context,
                                        @NonNull Path wineHome) {
        String version = profile.getSettingWrapper().getContainerWowBox64Version();
        if (version.isEmpty())
            version = Constants.BUILTIN_WOWBOX64_VERSION;

        // 与 fex 一样的双重判据：版本记录 + 产物本身都在，才跳过
        Path windowsDir = wineHome.resolve("lib/wine/aarch64-windows");
        boolean installed = Files.isRegularFile(windowsDir.resolve(WOWBOX64_DLL))
                && Files.isRegularFile(wineHome.resolve("lib/wine/i386-windows")
                .resolve(WOWBOX64_DLL));
        if (installed && Objects.equals(version, BuiltinManager.getRecordedWowBox64Version(context)))
            return;

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(profile.getFilesDir(), "wowbox64-extract-");
            extractWowBox64Package(context, version, tempDir);
            Path system32 = tempDir.resolve("system32");
            if (!Files.isRegularFile(system32.resolve(WOWBOX64_DLL)))
                throw new LauncherException(
                        "wowbox64 package has no " + WOWBOX64_DLL + ": " + version);

            Path staging = tempDir.resolve("wowbox64-selected");
            Files.createDirectories(staging);
            Files.copy(system32.resolve(WOWBOX64_DLL), staging.resolve(WOWBOX64_DLL),
                    StandardCopyOption.REPLACE_EXISTING);

            copyFiles(staging, wineHome.resolve("lib/wine/aarch64-windows"));
            copyFiles(staging, wineHome.resolve("lib/wine/i386-windows"));

            Path prefixDir = profile.getContainer().getWinePrefixDir();
            Path prefixSystem32 = prefixDir.resolve("drive_c/windows/system32");
            Path prefixSyswow64 = prefixDir.resolve("drive_c/windows/syswow64");
            if (Files.isDirectory(prefixSystem32) && Files.isDirectory(prefixSyswow64)) {
                copyFiles(staging, prefixSystem32);
                copyFiles(staging, prefixSyswow64);
            }

            BuiltinManager.recordWowBox64Version(context, version);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException
                 | LauncherException e) {
            // 装了没法用：降级到 FEX 自带的 32 位后端，容器仍能起 32 位程序
            Log.w(TAG, "Failed to install wowbox64, falling back to libwow64fex.dll: "
                    + e.getMessage());
            fallbackToFexWow64(profile, context, wineHome);
        } finally {
            if (tempDir != null) {
                try {
                    FileUtils.deleteDirectories(tempDir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * wowbox64 不可用时，把 FEX 自带的 {@code libwow64fex.dll} 补回 wine 本体。
     * <p>
     * HODLL=1 时 {@link #installFexPackage} 不复制它，所以这里要单独补一次，
     * 否则 32 位程序会缺 DLL。补不回来（连 fex 包都读不到）时记日志不再抛 ——
     * 64 位程序仍然能跑。
     * </p>
     */
    private void fallbackToFexWow64(@NonNull Profile profile, @NonNull Context context,
                                    @NonNull Path wineHome) {
        String fexVersion = profile.getSettingWrapper().getContainerFexVersion();
        if (fexVersion.isEmpty())
            return;
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(profile.getFilesDir(), "fex-wow64-fallback-");
            extractFexPackage(context, fexVersion, tempDir);
            Path fexSystem32 = tempDir.resolve("system32");
            Path staging = tempDir.resolve("fex-wow64-only");
            Files.createDirectories(staging);
            Files.copy(fexSystem32.resolve(FEX_WOW64_DLL), staging.resolve(FEX_WOW64_DLL),
                    StandardCopyOption.REPLACE_EXISTING);

            copyFiles(staging, wineHome.resolve("lib/wine/aarch64-windows"));
            copyFiles(staging, wineHome.resolve("lib/wine/i386-windows"));

            Path prefixDir = profile.getContainer().getWinePrefixDir();
            Path prefixSystem32 = prefixDir.resolve("drive_c/windows/system32");
            Path prefixSyswow64 = prefixDir.resolve("drive_c/windows/syswow64");
            if (Files.isDirectory(prefixSystem32) && Files.isDirectory(prefixSyswow64)) {
                copyFiles(staging, prefixSystem32);
                copyFiles(staging, prefixSyswow64);
            }
            // 记录成 FEX 的版本，避免下次启动再次尝试 wowbox64 并再次失败
            BuiltinManager.recordWowBox64Version(context, fexVersion);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            Log.w(TAG, "Fallback to libwow64fex.dll failed: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                try {
                    FileUtils.deleteDirectories(tempDir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * 把 wowbox64 包解压到临时目录。wfp 包走 {@code extractWfpTo}，内置包走内置 asset。
     */
    private void extractWowBox64Package(@NonNull Context context, @NonNull String version,
                                        @NonNull Path targetDir)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        Wfp wfp = ContentManager.getInstance().loadWfp(version, WfpType.WowBox64);
        if (wfp != null)
            ContentManager.getInstance().extractWfpTo(version, WfpType.WowBox64, targetDir);
        else
            BuiltinManager.extractWowBox64To(context, version, targetDir);
    }

    /**
     * FEX 的 DLL 是否已就位在 wine 本体里。
     * <p>
     * 按本轮真正需要的两份分别校验：{@code needArm64ec} 查 {@code libarm64ecfex.dll}，
     * {@code needWow64} 查 {@code libwow64fex.dll}。box64ec / wowbox64 那两层的产物
     * 由各自的安装方法自己判，这里不管。
     * </p>
     * <p>
     * 只查 64 位模块目录：它和 32 位目录由同一批复制写入，不一致只可能来自人为破坏，
     * 那种情况前面按版本号 + 产物已经能自愈。
     * </p>
     */
    private boolean fexDllsInstalled(@NonNull Path wineHome, boolean needArm64ec,
                                     boolean needWow64) {
        Path windowsDir = wineHome.resolve("lib/wine/aarch64-windows");
        if (needArm64ec && !Files.isRegularFile(windowsDir.resolve(FEX_ARM64EC_DLL)))
            return false;
        return !needWow64 || Files.isRegularFile(windowsDir.resolve(FEX_WOW64_DLL));
    }

    /**
     * 把 FEX 包解压到临时目录。wfp 包走 {@code extractWfpTo}，内置包走内置 asset。
     */
    private void extractFexPackage(@NonNull Context context, @NonNull String fexVersion,
                                   @NonNull Path targetDir)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        Wfp wfp = ContentManager.getInstance().loadWfp(fexVersion, WfpType.FEX);
        if (wfp != null) {
            ContentManager.getInstance().extractWfpTo(fexVersion, WfpType.FEX, targetDir);
        } else {
            BuiltinManager.extractFexTo(context, fexVersion, targetDir);
        }
    }

    /**
     * 解压 box64ec 增量包并把 {@code box64ec.dll} 写进 wine 本体与前缀。
     * <p>
     * box64ec 是 ARM64EC 的 64 位后端，wine 从 {@code C:\windows\system32\box64ec.dll} 加载它，
     * 所以除了 wine 本体的 {@code lib/wine/aarch64-windows/}，前缀里的
     * {@code drive_c/windows/system32/} 也必须有一份。32 位目录不需要放。
     * </p>
     * <p>
     * 选了 box64ec 时，包缺失或解压失败直接抛错：静默回落会让用户以为在用 box64ec
     * 实际跑的是 FEX，排查成本比一次明确的失败高得多。
     * </p>
     */
    private void installBox64EcPackage(@NonNull Profile profile, @NonNull Context context,
                                       @NonNull Path wineHome) throws LauncherException {
        String version = profile.getSettingWrapper().getContainerBox64EcVersion();
        if (version.isEmpty())
            version = Constants.BUILTIN_BOX64EC_VERSION;

        Path windowsDir = wineHome.resolve("lib/wine/aarch64-windows");
        if (Objects.equals(version, BuiltinManager.getRecordedBox64EcVersion(context))
                && Files.isRegularFile(windowsDir.resolve(BOX64EC_DLL)))
            return;

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(profile.getFilesDir(), "box64ec-extract-");
            extractBox64EcPackage(context, version, tempDir);
            Path system32 = tempDir.resolve("system32");
            if (!Files.isRegularFile(system32.resolve(BOX64EC_DLL)))
                throw new LauncherException(
                        "box64ec package has no " + BOX64EC_DLL + ": " + version);

            Path staging = tempDir.resolve("box64ec-selected");
            Files.createDirectories(staging);
            Files.copy(system32.resolve(BOX64EC_DLL), staging.resolve(BOX64EC_DLL),
                    StandardCopyOption.REPLACE_EXISTING);

            copyFiles(staging, wineHome.resolve("lib/wine/aarch64-windows"));

            Path prefixDir = profile.getContainer().getWinePrefixDir();
            Path prefixSystem32 = prefixDir.resolve("drive_c/windows/system32");
            if (Files.isDirectory(prefixSystem32))
                copyFiles(staging, prefixSystem32);

            BuiltinManager.recordBox64EcVersion(context, version);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            throw new LauncherException("Failed to extract box64ec: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                try {
                    FileUtils.deleteDirectories(tempDir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * 把 box64ec 包解压到临时目录。wfp 包走 {@code extractWfpTo}，内置包走内置 asset。
     */
    private void extractBox64EcPackage(@NonNull Context context, @NonNull String version,
                                       @NonNull Path targetDir)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        Wfp wfp = ContentManager.getInstance().loadWfp(version, WfpType.Box64EC);
        if (wfp != null)
            ContentManager.getInstance().extractWfpTo(version, WfpType.Box64EC, targetDir);
        else
            BuiltinManager.extractBox64EcTo(context, version, targetDir);
    }

    /**
     * 把 srcDir 下的普通文件复制到 dstDir（覆盖同名文件）。
     */
    private void copyFiles(@NonNull Path srcDir, @NonNull Path dstDir) throws IOException {
        Files.createDirectories(dstDir);
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(srcDir)) {
            for (Path src : paths) {
                if (Files.isRegularFile(src))
                    Files.copy(src, dstDir.resolve(src.getFileName().toString()),
                            StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * 前缀没建过就跑一遍 wineboot。
     *
     * @return 本次是否真的跑了 wineboot（true 表示这是一个新前缀）
     */
    private boolean setupWinePrefixIfNeeded(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        Path prefixPath = profile.getContainer().getWinePrefixDir();
        // 判断前缀是否已初始化：checkContainerDirs 会预创建空的 prefix 目录，
        // 所以不能只凭目录存在与否判断，必须以 wineboot 的产物为准。
        if (Files.isRegularFile(prefixPath.resolve("system.reg")))
            return false;

        if (!profile.isArm64EC() && profile.getBox64BinaryPath() == null)
            throw new LauncherException("Box64 must be configured before wine.");

        WinebootLogWriter winebootLog = null;
        try {
            if (DebugSettingsConfig.getInstance().isWriteWinebootLog())
                winebootLog = new WinebootLogWriter(context);

            // wineboot 要的是与容器同一套环境（WINEPREFIX、LD_LIBRARY_PATH、locale 等），
            // 所以走同一个 LaunchPlan 组装；差别只在命令行。
            ShellExecutor executor = new ShellExecutor()
                    .putEnv(LaunchPlan.env(profile, context));
            if (profile.isArm64EC()) {
                executor.setCommand(
                        Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                        "wineboot"
                );
            } else {
                executor.setCommand(
                        profile.getBox64BinaryPath().toString(),
                        Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                        "wineboot"
                );
            }

            if (winebootLog != null) {
                executor.onStdOut(winebootLog::writeLine);
                executor.onStdErr(winebootLog::writeLine);
            } else {
                // 没开日志（总开关关掉，或「Wine 前缀日志」没勾）就没有 consumer 读管道。
                // wineboot 首次配置前缀的输出量足以写满 64KB 管道缓冲，子进程会永久阻塞在
                // write() 上，容器永远出不来。这里直接丢进 /dev/null，读线程都不用派。
                executor.setDiscardOutput(true);
            }

            executor.exec().waitFor();
        } catch (IOException | InterruptedException e) {
            throw new LauncherException(e);
        } finally {
            if (winebootLog != null) {
                try {
                    winebootLog.close();
                } catch (IOException e) {
                    Log.w(TAG, "Failed to close wineboot log.", e);
                }
            }
        }

        SettingWrapper wrapper = profile.getSettingWrapper();
        wrapper.setContainerInfoWineVersionAtCreation(wrapper.getContainerWineVersion());
        profile.saveConfig();
        return true;
    }

    /**
     * 删掉 wineboot 生成的 {@code HKCU\Control Panel\Desktop\WindowMetrics}。
     * <p>
     * 这个键里的行高、字宽、图标间距是 wineboot 在配置前缀时按当时的字体算出来的。
     * 前缀建好之后才把 rootfs 里的字体复制进 {@code windows/Fonts}，wine 不会因此
     * 重算，控件一直按默认字体的度量排版，于是字看着发糊。删掉键，下一次 wine
     * 启动（就是马上要起的容器）会按当前字体重建。
     * </p>
     * <p>
     * 走 {@code wine reg delete} 而不是直接改 {@code user.reg}：wineboot 刚退出的
     * 时候 wineserver 可能还在，直接改文件会被它回写覆盖。这里删完之后再由
     * {@link WineServerUtils#stop} 统一结束 server、让改动落盘。键不存在时 reg 返回
     * 非 0，这是首次配置的正常情况，不当失败；进程起不来也只记一行警告，不拦容器。
     * </p>
     */
    private void deleteWindowMetrics(@NonNull Profile profile, @NonNull Context context) {
        String wineBinary = Objects.requireNonNull(profile.getWineBinaryPath()).toString();
        ShellExecutor executor = new ShellExecutor()
                .putEnv(LaunchPlan.env(profile, context))
                .setDiscardOutput(true);
        if (profile.isArm64EC()) {
            executor.setCommand(wineBinary, "reg", "delete", WINDOW_METRICS_KEY, "/f");
        } else {
            executor.setCommand(profile.getBox64BinaryPath().toString(), wineBinary,
                    "reg", "delete", WINDOW_METRICS_KEY, "/f");
        }
        try {
            executor.exec().waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "Deleting the desktop metrics key was interrupted.", e);
        } catch (IOException e) {
            Log.w(TAG, "Failed to delete the desktop metrics key.", e);
        }
    }

    /**
     * 把 rootfs 里的 Windows 字体复制进容器前缀。
     * <p>
     * 字体不再单独打一个 {@code fonts.tzst}：rootfs-extra 已经把它们放进
     * {@code <rootfs>/usr/share/fonts}，wine 要的是前缀里的
     * {@code drive_c/windows/Fonts}，所以按名单逐个复制。
     * </p>
     * <p>
     * 按「目标缺失、或大小和源不一样」才拷：字体加起来几十 MB，每次启动整份重拷
     * 太浪费；而大小变了通常就是 rootfs 换了包，这时覆盖才是对的。
     * rootfs-extra 没装（老 rootfs）时只记一行警告，不拦容器启动。
     * </p>
     */
    private void installFonts(@NonNull Path prefixPath) throws IOException {
        Path sourceDir = Rootfs.INSTANCE.getRootfsDir().resolve("usr/share/fonts");
        Path targetDir = prefixPath.resolve("drive_c/windows/Fonts");
        Files.createDirectories(targetDir);

        int copied = 0, missing = 0;
        for (String name : WINDOWS_FONT_FILES) {
            Path source = sourceDir.resolve(name);
            if (!Files.isRegularFile(source)) {
                missing++;
                continue;
            }
            Path target = targetDir.resolve(name);
            if (Files.isRegularFile(target) && Files.size(target) == Files.size(source))
                continue;
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            copied++;
        }

        if (copied > 0)
            Log.i(TAG, "Installed " + copied + " Windows fonts from " + sourceDir);
        if (missing > 0)
            Log.w(TAG, missing + " of " + WINDOWS_FONT_FILES.length
                    + " Windows fonts are missing under " + sourceDir
                    + " (rootfs-extra not installed?)");
    }

    private static final class WinebootLogWriter implements AutoCloseable {

        private final BufferedWriter writer;

        WinebootLogWriter(@NonNull Context context) throws IOException {
            writer = new BufferedWriter(new OutputStreamWriter(
                    WineLogFile.openTruncated(context, WineLogFile.WINEBOOT_LOG_FILE_NAME),
                    StandardCharsets.UTF_8));
        }

        synchronized void writeLine(@NonNull String line) {
            try {
                writer.write(line);
                writer.newLine();
                writer.flush();
            } catch (IOException e) {
                Log.w(TAG, "Failed to write wineboot log.", e);
            }
        }

        @Override
        public synchronized void close() throws IOException {
            writer.close();
        }
    }
}
