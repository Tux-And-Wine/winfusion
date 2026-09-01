package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_WINE_VERSION;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.fex.FEXPresetManager;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpParser;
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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Objects;

public class WineConfigure extends Configure {

    private static final String TAG = "WineConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        setupWineBinaryPath(profile);
        setupEnv(profile, context);
        setupFexBinary(profile, context);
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
        profile.setWineHome(wfpHome);

        String unixDir = profile.isArm64EC() ? "aarch64-unix" : "x86_64-unix";
        Path wineAlsaPath = wfpHome.resolve("lib/wine/" + unixDir + "/winealsa.so");
        if (!Files.isRegularFile(wineAlsaPath))
            throw new LauncherException("Wine package does not include winealsa.so: " + wineVersion);

        Path wineBinaryPath = wfpHome.resolve("bin/wine");
        if (!Files.isRegularFile(wineBinaryPath)) {
            wineBinaryPath = wfpHome.resolve("lib/wine/" + unixDir + "/wine");
            if (!Files.isRegularFile(wineBinaryPath))
                throw new LauncherException("Wine binary is not found: " + wineVersion);
        }
        profile.setWineBinaryPath(wineBinaryPath);

        profile.getSettingWrapper().setContainerInstalledWine(wineVersion);
        profile.saveConfig();
    }

    private void setupEnv(@NonNull Profile profile, @NonNull Context context) {
        profile.getEnv().put("WINEPREFIX", profile.getContainer().getWinePrefixDir().toString());
        if (profile.isArm64EC())
            setupFexEnv(profile, context);
    }

    /**
     * ARM64EC 下由 FEX 转译 x86_64 PE。这里按容器选择的 FEX 预设注入环境变量，
     * 并依据 HODLL 选择设置 32 位（wow64）模拟器。
     */
    private void setupFexEnv(@NonNull Profile profile, @NonNull Context context) {
        Map<String, String> env = profile.getEnv();
        SettingWrapper wrapper = profile.getSettingWrapper();

        int hodll = wrapper.getContainerFexHodll();
        if (hodll == 0) {
            env.put("HODLL", "libwow64fex.dll");
        } else if (hodll == 1) {
            env.put("HODLL", "wowbox64.dll");
        } else {
            env.remove("HODLL");
        }

        EnvVars fexEnv = FEXPresetManager.getEnvVars(context, wrapper.getContainerFexPreset());
        for (String key : fexEnv)
            env.put(key, fexEnv.get(key));
    }

    /**
     * ARM64EC 下把选中的 FEX 二进制解压到 wine 本体与 wine 前缀。
     * <p>
     * FEX 包内为 system32 结构，解压后把其 DLL 同时写入：
     * <ul>
     *     <li>wine 本体的 {@code lib/wine/aarch64-windows} 与 {@code lib/wine/i386-windows}（直接覆盖）；</li>
     *     <li>wine 前缀的 {@code system32} 与 {@code syswow64}（前缀存在且这两个目录存在时才写）。</li>
     * </ul>
     * 在 wineboot 之前执行：首次启动前缀尚未初始化时跳过前缀写入，
     * 由 wineboot 从 wine 本体复制；已初始化（切换 FEX 版本）时则覆盖前缀中的旧 DLL。
     * 已解压且版本一致时跳过。
     * </p>
     */
    private void setupFexBinary(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (!profile.isArm64EC())
            return;
        String fexVersion = profile.getSettingWrapper().getContainerFexVersion();
        if (fexVersion.isEmpty())
            return;
        if (Objects.equals(fexVersion, BuiltinManager.getRecordedFexVersion(context)))
            return;

        Path wineHome = profile.getWineHome();
        if (wineHome == null)
            throw new LauncherException("Wine home is not configured.");

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory(profile.getFilesDir(), "fex-extract-");
            extractFexPackage(context, fexVersion, tempDir);
            Path fexSystem32 = tempDir.resolve("system32");
            if (!Files.isDirectory(fexSystem32))
                throw new LauncherException("FEX package has no system32 dir: " + fexVersion);

            // wine 本体：64 位与 32 位目录都放一份，直接覆盖
            copyFiles(fexSystem32, wineHome.resolve("lib/wine/aarch64-windows"));
            copyFiles(fexSystem32, wineHome.resolve("lib/wine/i386-windows"));

            // wine 前缀：存在且 system32/syswow64 就位才写
            Path prefixDir = profile.getContainer().getWinePrefixDir();
            Path system32 = prefixDir.resolve("drive_c/windows/system32");
            Path syswow64 = prefixDir.resolve("drive_c/windows/syswow64");
            if (Files.isDirectory(system32) && Files.isDirectory(syswow64)) {
                copyFiles(fexSystem32, system32);
                copyFiles(fexSystem32, syswow64);
            }

            BuiltinManager.recordFexVersion(context, fexVersion);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            throw new LauncherException("Failed to extract FEX: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                try {
                    FileUtils.deleteDirectories(tempDir);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * 把 FEX 包解压到临时目录。wfp 包走 {@code extractWfpTo}，内置包走内置 asset。
     */
    private void extractFexPackage(@NonNull Context context, @NonNull String fexVersion,
                                   @NonNull Path targetDir)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        Wfp wfp = ContentManager.getInstance().loadWfp(fexVersion, WfpType.FEX);
        if (wfp != null) {
            ContentManager.getInstance().extractWfpTo(fexVersion, WfpType.FEX, targetDir);
        } else {
            BuiltinManager.extractFexTo(context, fexVersion, targetDir);
        }
    }

    /**
     * 把 srcDir 下的普通文件复制到 dstDir（覆盖同名文件）。
     */
    private void copyFiles(@NonNull Path srcDir, @NonNull Path dstDir) throws IOException {
        Files.createDirectories(dstDir);
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(srcDir)) {
            for (Path src : paths) {
                if (Files.isRegularFile(src))
                    Files.copy(src, dstDir.resolve(src.getFileName().toString()),
                            StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void setupWinePrefixIfNeeded(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        Path prefixPath = profile.getContainer().getWinePrefixDir();
        // 判断前缀是否已初始化：checkContainerDirs 会预创建空的 prefix 目录，
        // 所以不能只凭目录存在与否判断，必须以 wineboot 的产物为准。
        if (Files.isRegularFile(prefixPath.resolve("system.reg")))
            return;

        if (!profile.isArm64EC() && profile.getBox64BinaryPath() == null)
            throw new LauncherException("Box64 must be configured before wine.");

        WinebootLogWriter winebootLog = null;
        try {
            if (DebugSettingsConfig.getInstance().isWriteWinebootLog())
                winebootLog = new WinebootLogWriter(context);

            ShellExecutor executor = new ShellExecutor()
                    .putEnv(profile.getEnv());
            if (profile.isArm64EC()) {
                executor.setCommand(
                        Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                        "wineboot"
                );
            } else {
                executor.setCommand(
                        profile.getBox64BinaryPath().toString(),
                        Objects.requireNonNull(profile.getWineBinaryPath()).toString(),
                        "wineboot"
                );
            }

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
