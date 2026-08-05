package com.winfusion.feature.launcher.configure;

import static android.content.Context.MODE_PRIVATE;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Rootfs 安装器。
 * <p>
 * Rootfs 是全局共享的，与具体容器无关。安装状态记录在
 * {@code SharedPreferences} 的版本标记中，并提供文件完整性兜底检查。
 * 应用首次启动获得存储权限后自动解压，容器启动阶段也会再次兜底检查。
 * </p>
 */
public final class RootfsInstaller {

    private RootfsInstaller() {
    }

    public static boolean needsInstall(@NonNull Context context) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
        return !Objects.equals(sp.getString(Constants.KEY_BUILTIN_ROOTFS_VERSION, null),
                Constants.BUILTIN_ROOTFS_VERSION) ||
                !Files.isRegularFile(rootfsDir.resolve("usr/lib/libvulkan.so"));
    }

    public static long getArchiveSize(@NonNull Context context) throws IOException {
        return FileUtils.getAssetFileSize(context, Constants.ROOTFS_PACKAGE_NAME);
    }

    public static void install(@NonNull Context context, @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
        sp.edit().remove(Constants.KEY_BUILTIN_ROOTFS_VERSION).commit();
        try (InputStream inStream = context.getAssets().open(Constants.ROOTFS_PACKAGE_NAME)) {
            if (Files.isDirectory(rootfsDir))
                FileUtils.deleteDirectories(rootfsDir);
            TarCompressor.extract(ArchiveType.TAR_ZST, inStream, Rootfs.INSTANCE.getFilesDir(),
                    getArchiveSize(context), callback);
        }

        SharedPreferences.Editor editor = sp.edit();
        editor.putString(Constants.KEY_BUILTIN_ROOTFS_VERSION, Constants.BUILTIN_ROOTFS_VERSION);
        editor.apply();
    }
}
