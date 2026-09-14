package com.winfusion.feature.launcher.configure;

import android.content.Context;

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
import com.winfusion.feature.launcher.WineServerUtils;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public class DirectXWrapperConfigure extends Configure {

    private static final String NATIVE = "native,builtin";
    private static final String BUILTIN = "builtin";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        SettingWrapper wrapper = profile.getSettingWrapper();
        String dx8_11 = wrapper.getContainerGraphicsDirectXWrapper8_11();
        String dx12 = wrapper.getContainerGraphicsDirectXWrapper12();

        Container container = profile.getContainer();
        try {
            if (applyWrapper(context, wrapper, container, dx8_11, WfpType.DXVK)) {
                wrapper.setContainerInstalledDirectXWrapper8_11(dx8_11);
                profile.saveConfig();
            }
            if (applyWrapper(context, wrapper, container, dx12, WfpType.VKD3D)) {
                wrapper.setContainerInstallDirectXWrapper12(dx12);
                profile.saveConfig();
            }
        } catch (Exception e) {
            throw new LauncherException("Failed to extract dx wrapper: " + e.getMessage());
        }

        // wineboot/前面的步骤可能留下 wineserver，先结束它再直接改写 user.reg，
        // 否则会被 wineserver 的内存状态覆盖。
        WineServerUtils.stop(profile);
        Path userRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.User);
        if (!Files.isRegularFile(userRegistry))
            return;

        try {
            WineDllOverrides dllOverrides = WineDllOverridesParser.parseFromAssets(
                    Constants.WINE_DLL_OVERRIDES_ASSET, context);

            Map<String, String> overrides = new HashMap<>(dllOverrides.getDefaults());
            for (String lib : dllOverrides.getDirect3d("dx8_11"))
                overrides.put(lib, isNative(dx8_11) ? NATIVE : BUILTIN);
            for (String lib : dllOverrides.getDirect3d("dx12"))
                overrides.put(lib, isNative(dx12) ? NATIVE : BUILTIN);

            WineRegistryConfigurator.applyDllOverrides(userRegistry, overrides);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }

        profile.saveConfig();
    }

    /**
     * 使选中的 dxvk / vkd3d 生效。
     * <p>
     * 已装记录按容器保存在各自的 profile.json，与当前选择一致时跳过。
     * 自定义 WFP 从压缩包解压到 prefix；内置组件走 BuiltinManager。
     * </p>
     *
     * @return 是否更新了该容器的已装记录（含选择 builtin / prefix 未就绪等情况）
     */
    private boolean applyWrapper(@NonNull Context context, @NonNull SettingWrapper wrapper,
                                 @NonNull Container container, @NonNull String selected,
                                 @NonNull WfpType type)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        if (selected.isEmpty())
            return false;

        boolean vkd3d = type == WfpType.VKD3D;
        String installed = vkd3d ? wrapper.getContainerInstallDirectXWrapper12()
                : wrapper.getContainerInstalledDirectXWrapper8_11();
        if (Objects.equals(installed, selected))
            return false;

        Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
        if (!Files.isDirectory(windowsDir.resolve("system32"))
                || !Files.isDirectory(windowsDir.resolve("syswow64")))
            return false;

        if (selected.equals(BUILTIN)) {
            // 选择 wine 自带实现，无需解压，仅记录选择
            return true;
        }

        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(selected, type);
        if (wfpDir != null)
            ContentManager.getInstance().extractWfpTo(selected, type, windowsDir);
        else
            BuiltinManager.ensureDxvk(context, selected, container.getWinePrefixDir());

        return true;
    }

    private static boolean isNative(@NonNull String wrapper) {
        return !Objects.equals(wrapper, "builtin");
    }

    @Override
    public int stageResId() {
        return R.string.directx_wrapper;
    }
}
