package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.Constants;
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
 * 两条路：
 * </p>
 * <ul>
 *   <li>普通驱动：自包含 Mesa 包（zink + turnip）由内置组件管理，装在
 *       {@code contents/builtin/drivers/}，本配置器把 {@code rootfs/opt/mesa} 软链到所选包；</li>
 *   <li>Vulkan Wrapper：不是驱动包，{@code libvulkan_wrapper.so} 与 ICD json 由
 *       bionic-rootfs 直接装进 rootfs 的 {@code usr/lib} 与 {@code usr/share/vulkan/icd.d}，
 *       不经过 {@code opt/mesa}，本配置器只保证 loader 的 {@code libvulkan.so.1} 存在。</li>
 * </ul>
 * <p>
 * 环境变量（{@code LD_LIBRARY_PATH}、{@code VK_ICD_FILENAMES} 等）不在这里写 ——
 * 由 {@link com.winfusion.feature.launcher.LaunchPlan} 按所选驱动统一拼。
 * </p>
 */
public class GraphicsDriverConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        // 「Vulkan Wrapper」不是驱动包：libvulkan_wrapper.so 与它的 ICD json 由
        // bionic-rootfs 的 projects/bionic-vulkan-wrapper 直接装进 rootfs 的 usr/lib 与
        // usr/share/vulkan/icd.d，rootfs/opt/mesa 这条软链不参与 wrapper 的加载。
        // 这里既不建也不删那条软链：删掉会让 BuiltinManager.ensureMesa 认为产物丢失，
        // 下次启动重新解压整个 mesa 包；保留着也不会被 wrapper 用到（LaunchPlan 里
        // 选 wrapper 时不引用 opt/mesa）。
        String vulkanDriver = profile.getSettingWrapper().getContainerGraphicsDriverVulkan();
        if (Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkanDriver)
                || vulkanDriver.startsWith(Constants.ADRENOTOOLS_DRIVER_PREFIX)) {
            // 导入的 adrenotools 驱动也不经过 opt/mesa：驱动文件在应用私有目录，
            // 由 wrapper 内部的 adrenotools 直接 dlopen（见 LaunchPlan 的 ADRENOTOOLS_*）。
            ensureVulkanLoaderSymlink(profile);
            return;
        }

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
