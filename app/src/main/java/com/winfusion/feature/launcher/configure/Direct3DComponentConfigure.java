package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Direct3D 组件配置。
 * <p>
 * 安装原生 DirectX 运行库组件（d3dx9_24~43、d3dcompiler_33~47、d3dx10/11 等），
 * 解压到容器的 drive_c/windows（system32 / syswow64）。
 * 对应的 DllOverrides（native,builtin）由
 * {@code builtin/wineprefix/wine_dll_overrides.json} 的 default 组提供，
 * 在 DirectXWrapperConfigure 阶段随注册表一并写入。
 * </p>
 */
public class Direct3DComponentConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        Path windowsDir = profile.getContainer().getWinePrefixDir()
                .resolve("drive_c/windows");
        if (isInstalled(windowsDir))
            return;

        try (InputStream inStream = context.getAssets()
                .open(Constants.DIRECT3D_COMPONENT_ASSET)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, inStream, windowsDir,
                    FileUtils.getAssetFileSize(context, Constants.DIRECT3D_COMPONENT_ASSET),
                    getProgressCallback());
        } catch (Exception e) {
            throw new LauncherException("Failed to install Direct3D component.", e);
        }
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (isInstalled(profile.getContainer().getWinePrefixDir()
                .resolve("drive_c/windows")))
            return 0;
        try {
            return FileUtils.getAssetFileSize(context, Constants.DIRECT3D_COMPONENT_ASSET);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    @Override
    public int stageResId() {
        return R.string.direct3d_component;
    }

    private static boolean isInstalled(@NonNull Path windowsDir) {
        return Files.isRegularFile(windowsDir.resolve("system32/d3dx9_30.dll")) &&
                Files.isRegularFile(windowsDir.resolve("syswow64/d3dx9_30.dll"));
    }
}
