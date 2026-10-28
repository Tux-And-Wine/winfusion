package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 图形驱动配置器。
 * <p>
 * 驱动以自包含 Mesa 包（内含 zink + turnip）由内置组件管理，装在
 * {@code contents/builtin/drivers/}。本配置器只做文件层面的两件事：把
 * {@code rootfs/opt/mesa} 软链到所选包、补齐 {@code libvulkan.so.1}。
 * </p>
 * <p>
 * 环境变量（{@code LD_LIBRARY_PATH}、{@code VK_ICD_FILENAMES} 等）不在这里写 ——
 * 由 {@link com.winfusion.feature.launcher.LaunchPlan} 按这条软链统一拼。切换驱动只重建软链，
 * 所以那些路径不用跟着改。
 * </p>
 */
public class GraphicsDriverConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        Path mesaSource = BuiltinManager.getMesaDir().resolve("mesa");
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(
                profile.getSettingWrapper().getContainerGraphicsDriverVulkan(),
                WfpType.Mesa);
        if (wfpDir != null)
            mesaSource = wfpDir.resolve("mesa");
        if (!Files.isDirectory(mesaSource))
            throw new LauncherException("Graphics driver has no mesa tree");

        linkOptMesa(profile, mesaSource);
        ensureVulkanLoaderSymlink(profile);
    }

    /**
     * 将 {@code rootfs/opt/mesa} 链接到所选 Mesa 包的 mesa 目录。
     * 切换驱动即重建该软链，指向新版本，其余环境变量路径保持不变。
     */
    private void linkOptMesa(@NonNull Profile profile, @NonNull Path mesaSource)
            throws LauncherException {

        Path optDir = profile.getRootfs().getRootfsDir().resolve("opt");
        Path optMesa = optDir.resolve("mesa");

        try {
            Files.createDirectories(optDir);
            Files.deleteIfExists(optMesa);
            Files.createSymbolicLink(optMesa, mesaSource.toAbsolutePath());
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    private void ensureVulkanLoaderSymlink(@NonNull Profile profile) throws LauncherException {
        Rootfs rootfs = profile.getRootfs();
        Path libDir = rootfs.getRootfsDir().resolve("usr/lib");
        Path vulkanSo = libDir.resolve("libvulkan.so");
        Path vulkanSo1 = libDir.resolve("libvulkan.so.1");

        if (Files.isRegularFile(vulkanSo) && !Files.exists(vulkanSo1)) {
            try {
                Files.createSymbolicLink(vulkanSo1, Paths.get("libvulkan.so"));
            } catch (IOException e) {
                throw new LauncherException(e);
            }
        }
    }

    @Override
    public int stageResId() {
        return R.string.graphics_driver;
    }
}
