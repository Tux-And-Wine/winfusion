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
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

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
            applyWrapper(context, container, dx8_11, WfpType.DXVK);
            applyWrapper(context, container, dx12, WfpType.VKD3D);
        } catch (Exception e) {
            throw new LauncherException("Failed to extract dx wrapper: " + e.getMessage());
        }

        stopWineServer(profile);

        Path userRegistry = profile.getContainer().getRegistryPath(WineRegExporter.RegType.User);
        if (!Files.isRegularFile(userRegistry))
            throw new LauncherException("Wine user registry is not ready: " + userRegistry);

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
     * 自定义 WFP 从压缩包解压到 prefix；内置组件走 BuiltinManager。
     */
    private void applyWrapper(@NonNull Context context, @NonNull Container container,
                              @NonNull String selected, @NonNull WfpType type)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        if (selected.isEmpty() || selected.equals(BUILTIN))
            return;

        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(selected, type);
        if (wfpDir != null) {
            Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
            if (!Files.isDirectory(windowsDir.resolve("system32"))
                    || !Files.isDirectory(windowsDir.resolve("syswow64")))
                return;
            ContentManager.getInstance().extractWfpTo(selected, type, windowsDir);
            return;
        }

        BuiltinManager.ensureDxvk(context, selected, container.getWinePrefixDir());
    }

    /**
     * 完整停止 wineserver，确保其缓存的注册表已经落盘。
     * <p>
     * wineboot 或前面的 reg 命令可能留下仍在运行的 wineserver。直接改写
     * user.reg 会和它的内存状态竞争，退出时还可能覆盖刚写入的 DllOverrides。
     * 先执行 {@code -k}，再执行 {@code -w} 等待它完全退出，后续启动会创建
     * 一个全新的 wineserver。
     * </p>
     */
    private void stopWineServer(@NonNull Profile profile) throws LauncherException {
        if (profile.getWineBinaryPath() == null ||
                (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
            return;
        Path wineserver = profile.getWineBinaryPath().getParent().resolve("wineserver");
        if (!Files.isRegularFile(wineserver))
            return;
        try {
            runWineServerCommand(profile, wineserver, "-k");
            runWineServerCommand(profile, wineserver, "-w");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException)
                Thread.currentThread().interrupt();
            else
                throw new LauncherException(e);
        }
    }

    private void runWineServerCommand(@NonNull Profile profile, @NonNull Path wineserver,
                                      @NonNull String option)
            throws IOException, InterruptedException, LauncherException {
        ShellExecutor command = new ShellExecutor()
                .putEnv(profile.getEnv());
        if (profile.isArm64EC()) {
            command.setCommand(wineserver.toString(), option);
        } else {
            command.setCommand(profile.getBox64BinaryPath().toString(), wineserver.toString(), option);
        }
        command.exec();
        if (!command.waitFor(5, TimeUnit.SECONDS)) {
            command.stopAndWait(true, 1, TimeUnit.SECONDS);
            throw new LauncherException("Timed out waiting for wineserver " + option + ".");
        }
    }

    private static boolean isNative(@NonNull String wrapper) {
        return !Objects.equals(wrapper, "builtin");
    }

    @Override
    public int stageResId() {
        return R.string.directx_wrapper;
    }
}
