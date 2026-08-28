package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_WINE_VERSION;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.log.WineLogFile;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public class WineConfigure extends Configure {

    private static final String TAG = "WineConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        setupWineBinaryPath(profile);
        setupEnv(profile);
        setupWinePrefixIfNeeded(profile, context);
    }

    @Override
    public int stageResId() {
        return R.string.wine;
    }

    private void setupWineBinaryPath(@NonNull Profile profile) throws LauncherException {
        String wineVersion = profile.getSettingWrapper().getContainerWineVersion();
        if (wineVersion.isEmpty())
            wineVersion = BUILTIN_WINE_VERSION;

        Path wfpHome = BuiltinManager.getWineVersionDir(wineVersion);
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(
                wineVersion, WfpType.Wine);
        if (wfpDir != null)
            wfpHome = wfpDir;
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

    private void setupWinePrefixIfNeeded(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        Path prefixPath = profile.getContainer().getWinePrefixDir();
        // 判断前缀是否已初始化：checkContainerDirs 会预创建空的 prefix 目录，
        // 所以不能只凭目录存在与否判断，必须以 wineboot 的产物为准。
        if (Files.isRegularFile(prefixPath.resolve("system.reg")))
            return;

        if (profile.getBox64BinaryPath() == null)
            throw new LauncherException("Box64 must be configured before wine.");

        WinebootLogWriter winebootLog = null;
        try {
            if (DebugSettingsConfig.getInstance().isWriteWinebootLog())
                winebootLog = new WinebootLogWriter(context);

            ShellExecutor executor = new ShellExecutor()
                    .putEnv(profile.getEnv())
                    .setCommand(
                            profile.getBox64BinaryPath().toString(),
                            Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                            "wineboot"
                    );

            if (winebootLog != null) {
                executor.onStdOut(winebootLog::writeLine);
                executor.onStdErr(winebootLog::writeLine);
            }

            executor.exec().waitFor();

            installFonts(profile.getContainer().getWinePrefixDir(), context);
        } catch (IOException | InterruptedException | CompressorException e) {
            throw new LauncherException(e);
        } finally {
            if (winebootLog != null) {
                try {
                    winebootLog.close();
                } catch (IOException e) {
                    Log.w(TAG, "Failed to close wineboot log.", e);
                }
            }
        }

        SettingWrapper wrapper = profile.getSettingWrapper();
        wrapper.setContainerInfoWineVersionAtCreation(wrapper.getContainerWineVersion());
        profile.saveConfig();
    }

    private void installFonts(@NonNull Path prefixPath, @NonNull Context context)
            throws IOException, CompressorException {
        Path fontsDir = prefixPath.resolve("drive_c/windows/Fonts");
        if (Files.isRegularFile(fontsDir.resolve("msyh.ttc")))
            return;

        try (InputStream inStream = context.getAssets()
                .open(Constants.FONTS_COMPONENT_ASSET)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, inStream,
                    prefixPath.resolve("drive_c/windows"),
                    FileUtils.getAssetFileSize(context, Constants.FONTS_COMPONENT_ASSET),
                    getProgressCallback());
        }
    }

    private static final class WinebootLogWriter implements AutoCloseable {

        private final BufferedWriter writer;

        WinebootLogWriter(@NonNull Context context) throws IOException {
            writer = new BufferedWriter(new OutputStreamWriter(
                    WineLogFile.openTruncated(context, WineLogFile.WINEBOOT_LOG_FILE_NAME),
                    StandardCharsets.UTF_8));
        }

        synchronized void writeLine(@NonNull String line) {
            try {
                writer.write(line);
                writer.newLine();
                writer.flush();
            } catch (IOException e) {
                Log.w(TAG, "Failed to write wineboot log.", e);
            }
        }

        @Override
        public synchronized void close() throws IOException {
            writer.close();
        }
    }
}
