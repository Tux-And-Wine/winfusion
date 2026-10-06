package com.winfusion.feature.launcher;

import android.util.Log;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Wine 前缀工具。
 * <p>
 * 把 Wine 本体中的内置库还原回前缀：选择 Wine 自带实现时（DirectX 包装器选 wined3d、
 * Wine 函数库选内建），用 {@code lib/wine/<arch>-windows} 里的同名文件覆盖前缀
 * {@code system32} / {@code syswow64} 中此前装入的原生库。
 * </p>
 */
public final class WinePrefixUtils {

    private static final String TAG = "WinePrefixUtils";

    private WinePrefixUtils() {
    }

    /**
     * 把 wine 本体中的内置库复制回前缀，覆盖 system32 / syswow64 中的同名文件。
     * <p>
     * 64 位目录按 wine 二进制的<b>真实架构</b>取（{@link Profile#isArm64EC()}，见
     * {@link WineBinaryUtils#windowsModuleDirName(boolean)}）：ARM64EC 为
     * {@code lib/wine/aarch64-windows}，否则 {@code lib/wine/x86_64-windows}；32 位目录固定为
     * {@code lib/wine/i386-windows}。源文件不存在时跳过该库 ——
     * 但整个 64 位源目录都不存在是另一回事（架构判断与手里的 wine 对不上），会打一条 WARN，
     * 否则这里会静默地一个库都不复制，表现为「选了内置实现但文件还是老样子」。
     * </p>
     *
     * @param profile    容器启动配置
     * @param windowsDir 前缀的 {@code drive_c/windows} 目录
     * @param libs       库名列表，不含 {@code .dll} 后缀（以 {@code .exe} 结尾的按原名处理）
     * @throws LauncherException 如果 wine 本体未配置或复制失败
     */
    public static void restoreBuiltinDlls(@NonNull Profile profile, @NonNull Path windowsDir,
                                          @NonNull List<String> libs)
            throws LauncherException {
        Path wineHome = profile.getWineHome();
        if (wineHome == null)
            throw new LauncherException("Wine home is not configured.");

        Path wineLibDir = wineHome.resolve("lib/wine");
        Path src64 = wineLibDir.resolve(WineBinaryUtils.windowsModuleDirName(profile.isArm64EC()));
        Path src32 = wineLibDir.resolve("i386-windows");
        Path dst64 = windowsDir.resolve("system32");
        Path dst32 = windowsDir.resolve("syswow64");

        if (!Files.isDirectory(src64))
            Log.w(TAG, "Builtin dll source " + src64 + " is missing: the wine binary's arch "
                    + "does not match, nothing was restored.");

        for (String lib : libs) {
            String dll = lib.endsWith(".exe") ? lib : lib + ".dll";
            copyIfExists(src64.resolve(dll), dst64.resolve(dll));
            copyIfExists(src32.resolve(dll), dst32.resolve(dll));
        }
    }

    private static void copyIfExists(@NonNull Path source, @NonNull Path target)
            throws LauncherException {
        if (!Files.isRegularFile(source))
            return;
        try {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new LauncherException("Failed to restore builtin dll: " + source, e);
        }
    }
}
