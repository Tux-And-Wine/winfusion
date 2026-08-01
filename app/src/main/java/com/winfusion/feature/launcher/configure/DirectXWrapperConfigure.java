package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.install.WfpInstallContext;
import com.winfusion.core.wfp.install.WfpInstallers;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;

public class DirectXWrapperConfigure extends Configure {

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

        wrapper.setContainerInstalledDirectXWrapper8_11(dx8_11);
        wrapper.setContainerInstallDirectXWrapper12(dx12);
        profile.saveConfig();

        try {
            WineRegistryConfigurator.applyDirect3DLibOverrides(
                    profile.getContainer().getRegistryPath(WineRegExporter.RegType.User),
                    isNative(dx8_11),
                    isNative(dx12)
            );
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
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
