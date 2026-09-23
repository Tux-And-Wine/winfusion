package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.exception.CompressorException;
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
import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.launcher.WineServerUtils;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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

    private static final String TAG = "DirectXWrapperConfigure";

    private static final String NATIVE = "native,builtin";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        SettingWrapper wrapper = profile.getSettingWrapper();
        String dx8_11 = wrapper.getContainerGraphicsDirectXWrapper8_11();
        String dx12 = wrapper.getContainerGraphicsDirectXWrapper12();

        WineDllOverrides dllOverrides;
        try {
            dllOverrides = WineDllOverridesParser.parseFromAssets(
                    Constants.WINE_DLL_OVERRIDES_ASSET, context);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }

        Container container = profile.getContainer();
        try {
            if (applyWrapper(context, wrapper, container, profile, dx8_11, WfpType.DXVK,
                    dllOverrides.getDirect3d("dx8_11"))) {
                wrapper.setContainerInstalledDirectXWrapper8_11(dx8_11);
                profile.saveConfig();
            }
            if (applyWrapper(context, wrapper, container, profile, dx12, WfpType.VKD3D,
                    dllOverrides.getDirect3d("dx12"))) {
                wrapper.setContainerInstallDirectXWrapper12(dx12);
                profile.saveConfig();
            }
        } catch (Exception e) {
            throw new LauncherException("Failed to apply dx wrapper: " + e.getMessage());
        }

        // wineboot/前面的步骤可能留下 wineserver，先结束它再直接改写 user.reg，
        // 否则会被 wineserver 的内存状态覆盖。
        WineServerUtils.stop(profile);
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
            restoreBuiltinDlls(profile, windowsDir, libs);
            return !Objects.equals(installed, selected);
        }

        if (Objects.equals(installed, selected))
            return false;

        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(selected, type);
        if (wfpDir != null)
            ContentManager.getInstance().extractWfpTo(selected, type, windowsDir);
        else
            BuiltinManager.ensureDxvk(context, selected, container.getWinePrefixDir());

        return true;
    }

    /**
     * 把 wine 本体中的内置 d3d dll 复制回前缀，覆盖 system32 / syswow64 中的同名文件。
     * <p>
     * 64 位目录按 wine 二进制的<b>真实架构</b>取（{@link Profile#isArm64EC()}，见
     * {@link WineBinaryUtils#windowsModuleDirName(boolean)}）：ARM64EC 为
     * {@code lib/wine/aarch64-windows}，否则 {@code lib/wine/x86_64-windows}；32 位目录固定为
     * {@code lib/wine/i386-windows}。源文件不存在时跳过该 dll ——
     * 但整个 64 位源目录都不存在是另一回事（架构判断与手里的 wine 对不上），会打一条 WARN，
     * 否则这里会静默地一个 dll 都不复制，表现为「选了内置实现但 d3d 还是老样子」。
     * </p>
     */
    private void restoreBuiltinDlls(@NonNull Profile profile, @NonNull Path windowsDir,
                                    @NonNull List<String> libs) throws LauncherException {
        Path wineHome = profile.getWineHome();
        if (wineHome == null)
            throw new LauncherException("Wine home is not configured.");

        Path wineLibDir = wineHome.resolve("lib/wine");
        Path src64 = wineLibDir.resolve(WineBinaryUtils.windowsModuleDirName(profile.isArm64EC()));
        Path src32 = wineLibDir.resolve("i386-windows");
        Path dst64 = windowsDir.resolve("system32");
        Path dst32 = windowsDir.resolve("syswow64");

        if (!Files.isDirectory(src64))
            Log.w(TAG, "Builtin dll source " + src64 + " is missing: the wine binary's arch "
                    + "does not match, nothing was restored.");

        for (String lib : libs) {
            String dll = lib + ".dll";
            copyIfExists(src64.resolve(dll), dst64.resolve(dll));
            copyIfExists(src32.resolve(dll), dst32.resolve(dll));
        }
    }

    private static void copyIfExists(@NonNull Path source, @NonNull Path target)
            throws LauncherException {
        if (!Files.isRegularFile(source))
            return;
        try {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new LauncherException("Failed to restore builtin dll: " + source, e);
        }
    }

    @Override
    public int stageResId() {
        return R.string.directx_wrapper;
    }
}
