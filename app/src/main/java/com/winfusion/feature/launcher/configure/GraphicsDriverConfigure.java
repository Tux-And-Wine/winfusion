package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.winfusion.R;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

/**
 * 图形驱动配置器。
 * <p>
 * 驱动以自包含 Mesa 包（内含 zink + turnip）由 WFP 统一管理，装在
 * {@code contents/wfp/mesa-{版本}/}。本配置器只做一件事：把环境变量
 * 指向所选 Mesa 包的目录，切换驱动即切换包、改环境变量，零文件覆盖。
 * </p>
 */
public class GraphicsDriverConfigure extends Configure {

    private static final String BUILTIN_MESA_DRIVER = "mesa-26.2.0";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        SettingWrapper wrapper = profile.getSettingWrapper();
        String vulkan = wrapper.getContainerGraphicsDriverVulkan();
        String opengl = wrapper.getContainerGraphicsDriverOpenGL();

        String mesa = pick(profile, opengl, vulkan);
        applyMesa(profile, mesa);
    }

    @NonNull
    private static String pick(@NonNull Profile profile, @NonNull String opengl,
                               @NonNull String vulkan) {
        Wfp openglWfp = profile.getWfpContent(opengl);
        if (openglWfp != null && openglWfp.getWfpType() == WfpType.Mesa)
            return opengl;
        Wfp vulkanWfp = profile.getWfpContent(vulkan);
        if (vulkanWfp != null && vulkanWfp.getWfpType() == WfpType.Mesa)
            return vulkan;
        return BUILTIN_MESA_DRIVER;
    }

    private void applyMesa(@NonNull Profile profile, @NonNull String driver)
            throws LauncherException {

        Wfp wfp = profile.getWfpContent(driver);
        if (wfp == null || wfp.getWfpHome() == null)
            throw new LauncherException("Graphics driver is not found: " + driver);

        Path mesaSource = Paths.get(wfp.getWfpHome()).resolve("mesa");
        if (!Files.isDirectory(mesaSource))
            throw new LauncherException("Graphics driver has no mesa tree: " + driver);

        linkOptMesa(profile, mesaSource);

        Path optMesa = profile.getRootfs().getRootfsDir().resolve("opt/mesa");
        Path libDir = optMesa.resolve("lib");
        Map<String, String> env = profile.getEnv();

        String ld = libDir.toString();
        String existing = env.get("LD_LIBRARY_PATH");
        env.put("LD_LIBRARY_PATH", existing == null || existing.isEmpty()
                ? ld : ld + ":" + existing);
        env.put("VK_ICD_FILENAMES", createIcdManifest(profile, mesaSource, libDir));
        env.put("LIBGL_DRIVERS_PATH", libDir.resolve("dri").toString());
        env.put("MESA_LOADER_DRIVER_OVERRIDE", "zink");
        env.put("GALLIUM_DRIVER", "zink");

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

    @NonNull
    private String createIcdManifest(@NonNull Profile profile, @NonNull Path mesaSource,
                                     @NonNull Path libDir) throws LauncherException {
        Path directory = profile.getRootfs().getRootfsDir().resolve("usr/etc/vulkan/icd.d");
        Path manifest = directory.resolve("winfusion_freedreno.aarch64.json");
        Path source = mesaSource.resolve("share/vulkan/icd.d/freedreno_icd.aarch64.json");
        try {
            JsonObject root;
            try (java.io.Reader reader = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
                root = JsonParser.parseReader(reader).getAsJsonObject();
            }
            JsonObject icd = root.getAsJsonObject("ICD");
            if (icd == null)
                throw new IOException("Mesa ICD manifest has no ICD object.");
            icd.addProperty("library_path", libDir.resolve("libvulkan_freedreno.so").toString());
            Files.createDirectories(directory);
            try (java.io.Writer writer = Files.newBufferedWriter(manifest,
                    StandardCharsets.UTF_8)) {
                writer.write(root.toString());
            }
            return manifest.toString();
        } catch (IOException | RuntimeException e) {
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
