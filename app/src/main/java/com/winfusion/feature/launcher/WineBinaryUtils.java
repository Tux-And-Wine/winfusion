package com.winfusion.feature.launcher;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.elf.ElfArch;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.manager.ContentManager;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wine 本体的定位与架构判定。
 * <p>
 * 分派依据是<b>真实二进制的 ELF 架构</b>，不是设置里的版本号字符串：
 * </p>
 * <ul>
 *     <li>{@code aarch64} —— ARM64EC Wine，原生运行，x86_64 的 PE 模块由 FEX 转译，
 *         unix 侧在 {@code lib/wine/aarch64-unix}，<b>不需要 box64</b>；</li>
 *     <li>{@code x86_64} —— 交给 box64 包装运行，unix 侧在 {@code lib/wine/x86_64-unix}。</li>
 * </ul>
 * <p>
 * 版本号只是标签（内置包看 {@code _arm64ec} 后缀，wfp 包看 {@code info.json} 的 arch
 * 字段），换包后会与二进制不符：把 aarch64 的 wine 交给 box64 去启动、或把 x86_64 的
 * wine 直接 exec，两种都是起不来。所以这里一律以二进制为准，标签只作为「读不出架构时」
 * 的兜底。
 * </p>
 *
 * @see Profile#isArm64EC()
 */
public final class WineBinaryUtils {

    private static final String TAG = "WineBinaryUtils";

    /**
     * wine 二进制的候选相对路径，按优先级排列。
     * <p>
     * {@code bin/wine} 是常规入口；有些包只放 unix 侧，故按 {@code aarch64-unix} 在前的
     * 顺序试 {@code lib/wine/<arch>-unix/wine}。先后顺序<b>不</b>决定架构（架构由读到的
     * {@code e_machine} 决定），只是让两个 unix 目录都在的包有个确定结果。
     * </p>
     */
    private static final String[] BINARY_CANDIDATES = {
            "bin/wine",
            "lib/wine/aarch64-unix/wine",
            "lib/wine/x86_64-unix/wine",
    };

    private WineBinaryUtils() {
    }

    /**
     * 定位 Wine 本体与二进制，并按其真实架构回填 {@link Profile}。
     * <p>
     * 同一个 {@link Profile} 上重复调用是空操作 —— {@link Profile} 每次启动新建，
     * 所以「已经解析过」等价于「本次启动已经解析过」。启动链上 {@code box64} 与
     * {@code FEX} 两条路的分派都依赖这一步的结果，因此它必须早于两者执行。
     * </p>
     *
     * @param profile 容器启动配置
     * @throws LauncherException wine 二进制不存在时
     */
    public static void resolve(@NonNull Profile profile) throws LauncherException {
        if (profile.getWineBinaryPath() != null)
            return;

        String wineVersion = profile.getSettingWrapper().getContainerWineVersion();
        if (wineVersion.isEmpty())
            wineVersion = Constants.BUILTIN_WINE_VERSION;

        Path wineHome = BuiltinManager.getWineVersionDir(wineVersion);
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(wineVersion, WfpType.Wine);
        if (wfpDir != null)
            wineHome = wfpDir;
        profile.setWineHome(wineHome);

        Path wineBinary = null;
        ElfArch arch = null;
        for (String relative : BINARY_CANDIDATES) {
            Path candidate = wineHome.resolve(relative);
            if (!Files.isRegularFile(candidate))
                continue;
            wineBinary = candidate;
            arch = ElfArch.detect(candidate);
            break;
        }
        if (wineBinary == null)
            throw new LauncherException("Wine binary is not found: " + wineVersion);
        profile.setWineBinaryPath(wineBinary);

        applyArch(profile, wineVersion, wineBinary, arch);

        profile.getSettingWrapper().setContainerInstalledWine(wineVersion);
        profile.saveConfig();
    }

    /**
     * 把探测到的架构写进 {@link Profile}，{@link Profile#isArm64EC()} 此后以它为准。
     *
     * @param profile     容器启动配置
     * @param wineVersion 版本标识（只用于日志与兜底）
     * @param wineBinary  已定位到的 wine 二进制
     * @param arch        探测结果，可能为 {@code null}（不是 ELF / 读不出来）
     */
    private static void applyArch(@NonNull Profile profile, @NonNull String wineVersion,
                                  @NonNull Path wineBinary, @Nullable ElfArch arch) {
        boolean labelledArm64EC = Profile.isArm64ECWineVersion(wineVersion);
        boolean arm64EC;
        if (arch == ElfArch.AARCH64) {
            arm64EC = true;
        } else if (arch == ElfArch.X86_64) {
            arm64EC = false;
        } else {
            // 读不出架构（不是 ELF、无读权限、机器码不认识）：退回版本号标签，
            // 并把原因留在日志里 —— 别让它悄悄退化成旧行为。
            Log.w(TAG, "Cannot detect the ELF arch of " + wineBinary
                    + " (detected: " + arch + "), falling back to the version label.");
            arm64EC = labelledArm64EC;
        }
        profile.setWineArm64EC(arm64EC);

        Log.i(TAG, "Wine " + wineVersion + ": binary=" + wineBinary
                + ", arch=" + (arch == null ? "unknown" : arch.name().toLowerCase())
                + ", route=" + (arm64EC ? "FEX (aarch64 native)" : "box64 (x86_64)"));
        if (arm64EC != labelledArm64EC) {
            Log.w(TAG, "Wine version label says " + (labelledArm64EC ? "arm64ec" : "x86_64")
                    + " but the binary says " + (arm64EC ? "aarch64" : "x86_64")
                    + "; following the binary.");
        }
    }
}
