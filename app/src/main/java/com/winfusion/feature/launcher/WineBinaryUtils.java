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
 * <p>
 * <b>没有「必须先调用 resolve()」这种前提</b>：{@link Profile#isArm64EC()} 在还没探测过时会
 * 自己找上来（{@link #ensureArchResolved(Profile)}），设置页那种拿不到 {@link Profile} 的场景
 * 用 {@link #isArm64ECVersion(String)}。三条入口共用同一套定位与判据，避免各自退回版本号标签。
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

        String wineVersion = versionOf(profile);
        profile.setWineHome(locateWineHome(wineVersion));

        Path wineBinary = findBinary(profile.getWineHome());
        if (wineBinary == null)
            throw new LauncherException("Wine binary is not found: " + wineVersion);
        profile.setWineBinaryPath(wineBinary);

        applyArch(profile, wineVersion, wineBinary, ElfArch.detect(wineBinary));

        profile.getSettingWrapper().setContainerInstalledWine(wineVersion);
        profile.saveConfig();
    }

    /**
     * 按需探测架构并回填 {@link Profile#setWineArm64EC(boolean)}：已经探测过就什么也不做。
     * <p>
     * 与 {@link #resolve(Profile)} 的分工：这里<b>只</b>回答「这份 wine 是什么架构」，
     * 因此不写 {@code wineBinaryPath}、不写已装记录、不 {@code saveConfig}，也不抛异常，
     * 找不到二进制就静默返回（尚未安装属正常情形，调用方会用版本号标签兜底）。这样它就能
     * 被 {@link Profile#isArm64EC()} 直接调用，而不必要求调用方先跑过启动流程。
     * </p>
     *
     * @param profile 容器启动配置
     */
    public static void ensureArchResolved(@NonNull Profile profile) {
        if (profile.getWineArm64EC() != null)
            return;

        String wineVersion = versionOf(profile);
        Path wineBinary = findBinary(locateWineHome(wineVersion));
        if (wineBinary == null)
            return;

        Boolean detected = archOf(ElfArch.detect(wineBinary));
        if (detected == null) {
            Log.w(TAG, "Cannot detect the ELF arch of " + wineBinary
                    + ", falling back to the version label.");
            return;
        }

        profile.setWineArm64EC(detected);
        Log.i(TAG, "Wine " + wineVersion + ": binary=" + wineBinary
                + ", arch=" + (detected ? "aarch64" : "x86_64") + ", probed on demand");
    }

    /**
     * 判断某个 wine 版本实际是不是 ARM64EC —— 供拿不到 {@link Profile} 的场景（设置页）使用。
     * <p>
     * 判据与启动时完全一致：先读该版本已解压出来的 wine 二进制的 ELF 头，只有二进制还不在
     * 磁盘上（尚未安装）或读不出架构时，才退回版本号标签。
     * </p>
     *
     * @param wineVersion Wine 版本标识（内置包名或 wfp 的 name）
     * @return 该版本的 wine 是否按 aarch64 运行
     */
    public static boolean isArm64ECVersion(@NonNull String wineVersion) {
        Path wineBinary = findBinary(locateWineHome(wineVersion));
        Boolean detected = wineBinary == null ? null : archOf(ElfArch.detect(wineBinary));
        return detected != null ? detected : Profile.isArm64ECWineVersion(wineVersion);
    }

    /**
     * wine 本体中 64 位 PE 模块的目录名（相对 {@code lib/wine}）。
     * <p>
     * 这个映射只写在这里：{@code aarch64} 的 wine 用 {@code aarch64-windows}，
     * {@code x86_64} 的用 {@code x86_64-windows}（32 位固定 {@code i386-windows}，与此无关）。
     * </p>
     *
     * @param arm64EC 该 wine 是否按 aarch64 运行（见 {@link Profile#isArm64EC()}）
     * @return 目录名，不含路径分隔符
     */
    @NonNull
    public static String windowsModuleDirName(boolean arm64EC) {
        return arm64EC ? "aarch64-windows" : "x86_64-windows";
    }

    /**
     * 取配置里选定的 wine 版本标识；未配置时用内置版本。
     */
    @NonNull
    private static String versionOf(@NonNull Profile profile) {
        String wineVersion = profile.getSettingWrapper().getContainerWineVersion();
        return wineVersion.isEmpty() ? Constants.BUILTIN_WINE_VERSION : wineVersion;
    }

    /**
     * 该版本的 wine 本体目录：已解压的 wfp 包优先（装在 contents 里），否则内置目录。
     */
    @NonNull
    private static Path locateWineHome(@NonNull String wineVersion) {
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(wineVersion, WfpType.Wine);
        return wfpDir != null ? wfpDir : BuiltinManager.getWineVersionDir(wineVersion);
    }

    /**
     * 在本体目录里按 {@link #BINARY_CANDIDATES} 找可执行文件。
     *
     * @return 找到的路径；一个都没有时返回 {@code null}
     */
    @Nullable
    private static Path findBinary(@NonNull Path wineHome) {
        for (String relative : BINARY_CANDIDATES) {
            Path candidate = wineHome.resolve(relative);
            if (Files.isRegularFile(candidate))
                return candidate;
        }
        return null;
    }

    /**
     * 把 ELF 机器码收敛成「是否 ARM64EC」。
     *
     * @param arch 探测结果
     * @return {@code null} 表示这份二进制读不出架构（不是 ELF / 读不出来）
     */
    @Nullable
    private static Boolean archOf(@Nullable ElfArch arch) {
        if (arch == ElfArch.AARCH64)
            return Boolean.TRUE;
        if (arch == ElfArch.X86_64)
            return Boolean.FALSE;
        return null;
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
        Boolean detected = archOf(arch);
        if (detected == null) {
            // 读不出架构（不是 ELF、无读权限、机器码不认识）：退回版本号标签，
            // 并把原因留在日志里 —— 别让它悄悄退化成旧行为。
            Log.w(TAG, "Cannot detect the ELF arch of " + wineBinary
                    + " (detected: " + arch + "), falling back to the version label.");
        }
        boolean arm64EC = detected != null ? detected : labelledArm64EC;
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
