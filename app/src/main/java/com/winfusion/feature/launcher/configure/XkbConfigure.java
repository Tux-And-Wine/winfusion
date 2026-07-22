package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public class XkbConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        installXkbIfNeeded(profile, context);
        setupEnv(profile);
    }

    @Override
    public int stageResId() {
        return R.string.xkb;
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (!needsInstall(profile))
            return 0;
        try {
            return FileUtils.getAssetFileSize(context, Constants.XKB_PACKAGE_NAME);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    private boolean needsInstall(@NonNull Profile profile) {
        Path xkbDir = profile.getRootfs().getXkbDir();
        return !Files.isRegularFile(xkbDir.resolve("rules/evdev")) ||
                !Files.isRegularFile(xkbDir.resolve("keycodes/evdev"));
    }

    private void installXkbIfNeeded(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        if (!needsInstall(profile))
            return;

        try (InputStream inputStream = context.getAssets().open(Constants.XKB_PACKAGE_NAME)) {
            TarCompressor.extract(ArchiveType.TAR_XZ, inputStream, profile.getFilesDir(),
                    FileUtils.getAssetFileSize(context, Constants.XKB_PACKAGE_NAME),
                    getProgressCallback());
        } catch (IOException | CompressorException e) {
            throw new LauncherException(e);
        }
    }

    private void setupEnv(@NonNull Profile profile) {
        profile.getEnv().put("XDG_CONFIG_ROOT", profile.getRootfs().getXkbDir().toString());
    }
}
