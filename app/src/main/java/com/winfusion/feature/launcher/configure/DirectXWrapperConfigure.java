package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.registry.WineDllOverrides;
import com.winfusion.core.registry.WineDllOverridesParser;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.install.WfpInstallContext;
import com.winfusion.core.wfp.install.WfpInstallers;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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

        WfpInstallContext installContext = buildInstallContext(profile);

        applyWrapper(profile, installContext,
                dx8_11, wrapper.getContainerInstalledDirectXWrapper8_11());
        applyWrapper(profile, installContext,
                dx12, wrapper.getContainerInstallDirectXWrapper12());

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

        wrapper.setContainerInstalledDirectXWrapper8_11(dx8_11);
        wrapper.setContainerInstallDirectXWrapper12(dx12);
        profile.saveConfig();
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
        if (profile.getBox64BinaryPath() == null || profile.getWineBinaryPath() == null)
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
                .putEnv(profile.getEnv())
                .setCommand(profile.getBox64BinaryPath().toString(), wineserver.toString(), option)
                .exec();
        if (!command.waitFor(5, TimeUnit.SECONDS)) {
            command.stopAndWait(true, 1, TimeUnit.SECONDS);
            throw new LauncherException("Timed out waiting for wineserver " + option + ".");
        }
    }

    /**
     * 使安装的包装器与所选一致。
     * 仅当选择发生变化时：先撤销旧包装器散布的文件，再应用新包装器。
     */
    private void applyWrapper(@NonNull Profile profile, @NonNull WfpInstallContext context,
                              @NonNull String selected, @NonNull String installed)
            throws LauncherException {

        if (Objects.equals(selected, installed))
            return;

        Wfp installedWfp = profile.getWfpContent(installed);
        if (installedWfp != null && installedWfp.hasFileMapping())
            apply(installedWfp, context, false);

        Wfp selectedWfp = profile.getWfpContent(selected);
        if (selectedWfp != null && selectedWfp.hasFileMapping())
            apply(selectedWfp, context, true);
    }

    private void apply(@NonNull Wfp wfp, @NonNull WfpInstallContext context, boolean install)
            throws LauncherException {
        try {
            if (install)
                WfpInstallers.forWfp(wfp).apply(wfp, context);
            else
                WfpInstallers.forWfp(wfp).unapply(wfp, context);
        } catch (Exception e) {
            throw new LauncherException(e);
        }
    }

    @NonNull
    private WfpInstallContext buildInstallContext(@NonNull Profile profile) {
        Container container = profile.getContainer();
        Path rootfsDir = profile.getRootfs().getRootfsDir();

        Wfp wineWfp = profile.getWfpContent(
                profile.getSettingWrapper().getContainerWineVersion());
        Path wineInstallDir = wineWfp != null && wineWfp.getWfpHome() != null
                ? Paths.get(wineWfp.getWfpHome()) : null;

        return new WfpInstallContext(container.getWinePrefixDir(), rootfsDir, wineInstallDir);
    }

    private static boolean isNative(@NonNull String wrapper) {
        return !Objects.equals(wrapper, "builtin");
    }

    @Override
    public int stageResId() {
        return R.string.directx_wrapper;
    }
}
