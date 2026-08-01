package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_WINE_VERSION;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;

public class WineConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        setupWineBinaryPath(profile);
        setupEnv(profile);
        setupWinePrefixIfNeeded(profile);
    }

    @Override
    public int stageResId() {
        return R.string.wine;
    }

    private void setupWineBinaryPath(@NonNull Profile profile) throws LauncherException {
        String wineVersion = profile.getSettingWrapper().getContainerWineVersion();
        if (wineVersion.isEmpty())
            wineVersion = BUILTIN_WINE_VERSION;

        Wfp wfp = profile.getWfpContent(wineVersion);
        if (wfp == null || wfp.getWfpHome() == null)
            throw new LauncherException("Wine is not found: " + wineVersion);

        Path wfpHome = Paths.get(wfp.getWfpHome());
        Path wineAlsaPath = wfpHome.resolve("lib/wine/x86_64-unix/winealsa.so");
        if (!Files.isRegularFile(wineAlsaPath))
            throw new LauncherException("Wine package does not include winealsa.so: " + wineVersion);

        Path wineBinaryPath = wfpHome.resolve("bin/wine");
        if (!Files.isRegularFile(wineBinaryPath)) {
            wineBinaryPath = wfpHome.resolve("lib/wine/x86_64-unix/wine");
            if (!Files.isRegularFile(wineBinaryPath))
                throw new LauncherException("Wine binary is not found: " + wineVersion);
        }
        profile.setWineBinaryPath(wineBinaryPath);

        profile.getSettingWrapper().setContainerInstalledWine(wineVersion);
        profile.saveConfig();
    }

    private void setupEnv(@NonNull Profile profile) {
        profile.getEnv().put("WINEPREFIX", profile.getContainer().getWinePrefixDir().toString());
    }

    private void setupWinePrefixIfNeeded(@NonNull Profile profile) throws LauncherException {
        Path prefixPath = profile.getContainer().getWinePrefixDir();
        if (Files.exists(prefixPath) && !FileUtils.isDirectoryEmpty(prefixPath))
            return;

        if (profile.getBox64BinaryPath() == null)
            throw new LauncherException("Box64 must be configured before wine.");

        try {
            new ShellExecutor()
                    .putEnv(profile.getEnv())
                    .setCommand(
                            profile.getBox64BinaryPath().toString(),
                            Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                            "wineboot"
                    )
                    .exec()
                    .waitFor();
        } catch (IOException | InterruptedException e) {
            throw new LauncherException(e);
        }

        SettingWrapper wrapper = profile.getSettingWrapper();
        wrapper.setContainerInfoWineVersionAtCreation(wrapper.getContainerWineVersion());
        profile.saveConfig();
    }
}
