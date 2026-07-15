package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Rootfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

public class VulkanDriverConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        setupVulkanSymlink(profile);
        setupEnv(profile);
    }

    @Override
    public int stageResId() {
        return R.string.vulkan;
    }

    private void setupVulkanSymlink(@NonNull Profile profile) throws LauncherException {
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

    private void setupEnv(@NonNull Profile profile) {
        Map<String, String> env = profile.getEnv();
        Rootfs rootfs = profile.getRootfs();

        Path icdJsonPath = rootfs.getRootfsDir()
                .resolve("usr/share/vulkan/icd.d/freedreno_icd.aarch64.json");

        if (!env.containsKey("VK_DRIVER_FILES") && !env.containsKey("VK_ICD_FILENAMES"))
            env.put("VK_DRIVER_FILES", icdJsonPath.toString());
    }
}
