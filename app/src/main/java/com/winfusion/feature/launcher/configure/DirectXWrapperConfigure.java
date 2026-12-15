package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.fs.CacheDirectory;
import com.winfusion.core.registry.WineDllOverrides;
import com.winfusion.core.registry.WineDllOverridesParser;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.WinePrefixUtils;
import com.winfusion.feature.launcher.WineServerUtils;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * DirectX 包装器配置。
 * <p>
 * 切换 DirectX 8-11 / DirectX 12 的实现时，直接改写 wine 前缀中对应的 dll 文件：
 * <ul>
 *     <li>选择 dxvk / vkd3d 版本时，把原生 dll 解压覆盖到 {@code system32} 与 {@code syswow64}；</li>
 *     <li>选择 wine 自带实现（wined3d）时，把 wine 本体 {@code lib/wine/<arch>-windows} 中的
 *     内置 d3d 相关 dll 复制回前缀，覆盖此前装入的原生 dll。</li>
 * </ul>
 * {@code Software\Wine\DllOverrides} 中的 direct3d 库固定为 {@code native,builtin}，
 * 由前缀中的物理 dll 决定实际生效的实现，缺少原生 dll 时回退到 wine 内置实现。
 * </p>
 */
public class DirectXWrapperConfigure extends Configure {

    private static final String TAG = "DirectXWrapper";

    private static final String NATIVE = "native,builtin";

    /** DirectDraw 封装取值，与 {@code ddrawWrapperValues} 一一对应。 */
    private static final String DDRAW_WINED3D = "wined3d";
    private static final String DDRAW_CNC = "cnc-ddraw";
    private static final String DDRAW_D7VK = "d7vk";

    /** 内置的 ddraw 封装资产，随 APK 打包在 {@code builtin/graphic} 下。 */
    private static final String ASSET_D7VK = "builtin/graphic/d7vk-2.5.tzst";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        SettingWrapper wrapper = profile.getSettingWrapper();

        // 封装类型优先于版本字段：「DX 封装类型」选 WineD3D 时，无论两个版本字段里存着
        // 什么（可能是之前选 DXVK 时留下的），都必须走 wine 内置实现。
        // 不看这个类型的话，界面上选 WineD3D 只是藏起了两行，实际启动照旧装 DXVK ——
        // 设置界面的选择等于没生效。
        String dx8_11;
        String dx12;
        if (SettingWrapper.DIRECTX_TYPE_WINED3D.equals(wrapper.getContainerGraphicsDirectXType())) {
            dx8_11 = Constants.BUILTIN_DX_WRAPPER;
            dx12 = Constants.BUILTIN_DX_WRAPPER;
        } else {
            dx8_11 = wrapper.getContainerGraphicsDirectXWrapper8_11();
            dx12 = wrapper.getContainerGraphicsDirectXWrapper12();
        }

        WineDllOverrides dllOverrides;
        try {
            dllOverrides = WineDllOverridesParser.parseFromAssets(
                    Constants.WINE_DLL_OVERRIDES_ASSET, context);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }

        Container container = profile.getContainer();
        boolean dxWrapperUpdated = false;
        try {
            if (applyWrapper(context, wrapper, container, profile, dx8_11, WfpType.DXVK,
                    dllOverrides.getDirect3d("dx8_11"))) {
                wrapper.setContainerInstalledDirectXWrapper8_11(dx8_11);
                profile.saveConfig();
                dxWrapperUpdated = true;
            }
            if (applyWrapper(context, wrapper, container, profile, dx12, WfpType.VKD3D,
                    dllOverrides.getDirect3d("dx12"))) {
                wrapper.setContainerInstallDirectXWrapper12(dx12);
                profile.saveConfig();
                dxWrapperUpdated = true;
            }
        } catch (Exception e) {
            throw new LauncherException("Failed to apply dx wrapper: " + e.getMessage());
        }

        try {
            // DXVK 包没有 ddraw.dll，ddraw 由下面这一项单独管理；DX 封装刚解压过时
            // 强制重装一次，避免第三方包装器带着 ddraw.dll 覆盖掉用户选的封装。
            applyDdrawWrapper(context, wrapper, container, profile, dxWrapperUpdated);
        } catch (Exception e) {
            // 与 DX 封装一样不是启动前提：装不上只影响老游戏，容器本身要能进。
            Log.w(TAG, "Failed to apply DirectDraw wrapper.", e);
        }

        syncShaderCaches(profile, wrapper, dx8_11, dx12);

        // wineboot/前面的步骤可能留下 wineserver，先结束它再直接改写 user.reg，
        // 否则会被 wineserver 的内存状态覆盖。
        WineServerUtils.stop(profile, context);
        Path userRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.User);
        if (!Files.isRegularFile(userRegistry))
            return;

        try {
            Map<String, String> overrides = new HashMap<>(dllOverrides.getDefaults());
            for (String lib : dllOverrides.getDirect3d("dx8_11"))
                overrides.put(lib, NATIVE);
            for (String lib : dllOverrides.getDirect3d("dx12"))
                overrides.put(lib, NATIVE);

            WineRegistryConfigurator.applyDllOverrides(userRegistry, overrides);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }

        profile.saveConfig();
    }

    /**
     * 按当前选择同步前缀中的 DirectDraw 封装。
     *
     * <p>与 DirectX 封装相互独立：那个管 D3D8-11 走谁，这一项管 DirectDraw 与 D3D7
     * 及更早版本。三档的实现都在前缀里改物理 dll，{@code Software\Wine\DllOverrides}
     * 里的 override 由 {@link #configure} 统一写成 {@code native,builtin}。</p>
     *
     * <ul>
     *     <li>{@code wined3d}：把 wine 本体的 {@code ddraw.dll} 复制回前缀；</li>
     *     <li>{@code cnc-ddraw}：拷 {@code ddraw.ini} 与插值着色器到
     *     {@code ProgramData/cnc-ddraw}，再解压它自己的 {@code ddraw.dll}；</li>
     *     <li>{@code d7vk}：先把 wine 自带的 {@code ddraw.dll} 改名成 {@code ddraw_.dll}
     *     挪开，再解压 d7vk 的 {@code ddraw.dll}——它只提供 32 位那份，64 位继续用 wine 的。</li>
     * </ul>
     *
     * <p>已装记录按容器保存，与当前选择一致时跳过，避免每次启动重复解压。</p>
     *
     * @param force 为 true 时忽略已装记录强制同步（DX 封装刚被解压覆盖过）
     */
    private void applyDdrawWrapper(@NonNull Context context, @NonNull SettingWrapper wrapper,
                                   @NonNull Container container, @NonNull Profile profile,
                                   boolean force)
            throws IOException, CompressorException, LauncherException {

        String selected = wrapper.getContainerGraphicsDdrawWrapper();
        if (!force && Objects.equals(selected, wrapper.getContainerInstalledDdrawWrapper()))
            return;

        Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
        Path syswow64 = windowsDir.resolve("syswow64");
        if (!Files.isDirectory(syswow64))
            return;

        switch (selected) {
            case DDRAW_CNC -> installCncDdraw(container, windowsDir);
            case DDRAW_D7VK -> installD7vk(context, profile, windowsDir, syswow64);
            default -> WinePrefixUtils.restoreBuiltinDlls(profile, windowsDir,
                    List.of("ddraw"));
        }

        wrapper.setContainerInstalledDdrawWrapper(selected);
        profile.saveConfig();
    }

    /** 解压 cnc-ddraw：配置与着色器进 ProgramData，dll 进 windows。 */
    private static void installCncDdraw(@NonNull Container container, @NonNull Path windowsDir)
            throws IOException, LauncherException {

        // 整包在环境配置阶段已经解到 rootfs/opt/cnc-ddraw，这里只做拷贝：
        // dll 进容器的 windows，配置与着色器进容器的 ProgramData。
        Path sourceDir = Rootfs.INSTANCE.getRootfsDir().resolve("opt/cnc-ddraw");
        Path sourceDll = sourceDir.resolve("ddraw.dll");
        if (!Files.isRegularFile(sourceDll))
            throw new LauncherException("cnc-ddraw is not installed: " + sourceDir);

        Path syswow64 = windowsDir.resolve("syswow64");
        if (!Files.isDirectory(syswow64))
            Files.createDirectories(syswow64);
        Files.copy(sourceDll, syswow64.resolve("ddraw.dll"), StandardCopyOption.REPLACE_EXISTING);

        Path configDir = container.getWinePrefixDir().resolve("drive_c/ProgramData/cnc-ddraw");
        Files.createDirectories(configDir);

        // 配置只在首次安装时复制：用户改过的 ddraw.ini 属于这个容器，不能被覆盖
        Path ini = configDir.resolve("ddraw.ini");
        if (!Files.isRegularFile(ini)) {
            Path sourceIni = sourceDir.resolve("ddraw.ini");
            if (Files.isRegularFile(sourceIni))
                Files.copy(sourceIni, ini, StandardCopyOption.REPLACE_EXISTING);
        }

        // 着色器目录整体替换：旧版本留下的文件名可能在下一版里被删掉
        Path shaders = configDir.resolve("Shaders");
        FileUtils.deletePath(shaders);
        copyDirectory(sourceDir.resolve("Shaders"), shaders);
    }

    /** 递归拷贝目录；源不存在时什么都不做。 */
    private static void copyDirectory(@NonNull Path source, @NonNull Path target)
            throws IOException {
        if (!Files.isDirectory(source))
            return;
        Files.createDirectories(target);
        try (var entries = Files.list(source)) {
            for (Path child : entries.toList()) {
                Path childTarget = target.resolve(child.getFileName().toString());
                if (Files.isDirectory(child))
                    copyDirectory(child, childTarget);
                else
                    Files.copy(child, childTarget, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** 解压 d7vk：先把 wine 自带的 32 位 ddraw 挪成 ddraw_.dll，再覆盖。 */
    private static void installD7vk(@NonNull Context context, @NonNull Profile profile,
                                    @NonNull Path windowsDir, @NonNull Path syswow64)
            throws IOException, CompressorException, LauncherException {

        WinePrefixUtils.restoreBuiltinDlls(profile, windowsDir, List.of("ddraw"));
        Path builtin = syswow64.resolve("ddraw.dll");
        if (Files.isRegularFile(builtin))
            Files.move(builtin, syswow64.resolve("ddraw_.dll"), StandardCopyOption.REPLACE_EXISTING);

        try (InputStream in = context.getAssets().open(ASSET_D7VK)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, in, windowsDir, null);
        }
    }

    /**
     * 按「生成缓存的那几个输入」给 DXVK / vkd3d 的缓存目录打指纹，变了就整体作废。
     *
     * <p>
     * 缓存里是编译产物，只有下面这组输入没变时才可信：
     * </p>
     * <ul>
     *     <li><b>封装版本</b>：换掉 DXVK / vkd3d 的 dll，旧缓存里那些管线状态对新实现未必成立；</li>
     *     <li><b>图形驱动</b>：Mesa 包或 adrenotools 驱动一换，同一份管线在 Vulkan 侧编出来的
     *     东西就不一样了，而缓存文件本身没有任何字段记录这件事；</li>
     *     <li><b>显卡伪装</b>：{@code dxvk.conf} 换成另一张卡，DXVK 会走不同的能力分支。</li>
     * </ul>
     *
     * <p>
     * 任何一个变了都清空重来；都没变时一个字都不动 —— 每次启动都清等于每次都要重新编译管线，
     * 缓存就白做了。指纹只由人明确控制的版本号 / 驱动 id / 伪装档位拼成，不做内容探测。
     * </p>
     */
    private static void syncShaderCaches(@NonNull Profile profile,
                                         @NonNull SettingWrapper wrapper,
                                         @NonNull String dx8_11, @NonNull String dx12) {
        Path cacheRoot = profile.getContainer().getCacheDir();
        String driver = wrapper.getContainerGraphicsDriverVulkan()
                + '|' + wrapper.getContainerGraphicsAdrenoToolsDriver();
        try {
            CacheDirectory.sync(cacheRoot, CacheDirectory.DXVK,
                    dx8_11 + '|' + driver + '|' + dxvkSpoofKey(wrapper));
            CacheDirectory.sync(cacheRoot, CacheDirectory.VKD3D, dx12 + '|' + driver);
        } catch (IOException | RuntimeException e) {
            // 清不掉只是可能多读一次旧缓存，不值得因此拦住启动
            Log.w(TAG, "Failed to sync shader cache.", e);
        }
    }

    /**
     * DXVK 缓存受哪套伪装影响：两档都开时才带具体显卡，否则 {@code dxvk.conf} 已被删掉、
     * DXVK 按真实设备报，那本身就是另一套输入。
     */
    @NonNull
    private static String dxvkSpoofKey(@NonNull SettingWrapper wrapper) {
        if (!wrapper.getContainerGraphicsGpuSpoof())
            return "no-spoof";
        return wrapper.getContainerGraphicsGpuPreset();
    }

    /**
     * 按当前选择同步前缀中的 DirectX dll。
     * <p>
     * 已装记录按容器保存在各自的 profile.json，与当前选择一致时跳过。
     * </p>
     *
     * @param libs 该分组管理的库名列表（不含 {@code .dll} 后缀）
     * @return 是否更新了该容器的已装记录（含选择内置 / prefix 未就绪等情况）
     */
    private boolean applyWrapper(@NonNull Context context, @NonNull SettingWrapper wrapper,
                                 @NonNull Container container, @NonNull Profile profile,
                                 @NonNull String selected, @NonNull WfpType type,
                                 @NonNull List<String> libs)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException,
            LauncherException {
        if (selected.isEmpty())
            return false;

        boolean vkd3d = type == WfpType.VKD3D;
        String installed = vkd3d ? wrapper.getContainerInstallDirectXWrapper12()
                : wrapper.getContainerInstalledDirectXWrapper8_11();

        Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
        if (!Files.isDirectory(windowsDir.resolve("system32"))
                || !Files.isDirectory(windowsDir.resolve("syswow64")))
            return false;

        if (Objects.equals(selected, Constants.BUILTIN_DX_WRAPPER)) {
            // 选择 wine 自带实现：把内置 d3d 相关 dll 从 wine 本体复制回前缀。
            // 每次都执行，既不依赖已装记录（此前可能被非 builtin 路径改写），
            // 也能自愈被原生 dll 覆盖过的目录。仅在记录变化时回写。
            WinePrefixUtils.restoreBuiltinDlls(profile, windowsDir, libs);
            return !Objects.equals(installed, selected);
        }

        if (Objects.equals(installed, selected))
            return false;

        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(selected, type);
        if (wfpDir == null) {
            // 包已经安装但还没解压（DXVK / VKD3D 走懒解压，选中时只落配置）：
            // 这里按需解一次再取目录；不是 WFP 包（选的是内置版本号）时下面的 extract 会抛，
            // 吞掉后照旧回落 BuiltinManager。
            try {
                ContentManager.getInstance().extractWfp(selected, type);
            } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                Log.d(TAG, "Not an installed WFP package, fallback to builtin: "
                        + selected, e);
            }
            wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(selected, type);
        }
        if (wfpDir != null)
            ContentManager.getInstance().extractWfpTo(selected, type, windowsDir);
        else
            BuiltinManager.ensureDxvk(context, selected, container.getWinePrefixDir());

        return true;
    }

    /**
     * DirectX 封装不是启动前提：解包或写配置失败只影响容器里跑 DirectX 的游戏，容器本身
     * 能进，用户进去之后可以改封装设置或重新解包。
     */
    @Override
    public boolean isStartupCritical() {
        return false;
    }

    @Override
    public int stageResId() {
        return R.string.directx_wrapper;
    }
}
