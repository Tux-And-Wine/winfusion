package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.env.Drives;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * 挂载盘配置器。
 * <p>
 * 通过 wine 前缀 {@code dosdevices/} 目录下的
 * {@code <盘符>:} 软链挂载盘。每次启动重建除 z: 外的全部盘软链，
 * 使配置变更立即生效。z: 保留 wineboot 默认指向，不管理。
 * </p>
 */
public class DriveConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        Path prefixDir = profile.getContainer().getWinePrefixDir();
        Path dosdevices = prefixDir.resolve("dosdevices");
        try {
            Files.createDirectories(dosdevices);
            clearManagedSymlinks(dosdevices);
            linkSystemDrive(dosdevices, prefixDir);
            linkUserDrives(dosdevices, profile);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    /**
     * 删除 dosdevices 下所有 {@code <盘符>:} 软链，保留 z:（wineboot 默认，不管理）。
     */
    private void clearManagedSymlinks(@NonNull Path dosdevices) throws IOException {
        if (!Files.isDirectory(dosdevices))
            return;
        try (var stream = Files.newDirectoryStream(dosdevices)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (name.length() == 2 && name.charAt(1) == ':' &&
                        Character.isLowerCase(name.charAt(0)) && name.charAt(0) != 'z')
                    Files.deleteIfExists(entry);
            }
        }
    }

    /**
     * 创建 drive_c 目录并确保 c: 指向它。
     */
    private void linkSystemDrive(@NonNull Path dosdevices, @NonNull Path prefixDir)
            throws IOException {
        Path driveC = prefixDir.resolve("drive_c");
        Files.createDirectories(driveC);
        Files.createSymbolicLink(dosdevices.resolve("c:"), Paths.get("../drive_c"));
    }

    /**
     * 按容器配置创建自定义盘软链。
     */
    private void linkUserDrives(@NonNull Path dosdevices, @NonNull Profile profile)
            throws IOException {
        Drives drives = new Drives(profile.getSettingWrapper().getContainerDrives());
        for (String letter : drives) {
            String path = drives.get(letter);
            if (path.isEmpty())
                continue;
            Path target = Paths.get(path);
            Files.createSymbolicLink(
                    dosdevices.resolve(letter.toLowerCase(Locale.ENGLISH) + ":"),
                    target.toAbsolutePath());
        }
    }

    @Override
    public int stageResId() {
        return R.string.drives;
    }
}
