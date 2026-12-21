package com.winfusion.feature.launcher.configure;

import static android.content.Context.MODE_PRIVATE;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 内置组件管理器。
 * <p>
 * 管理随 APK 内置的默认组件（wine / box64 / mesa / dxvk / vkd3d）的
 * 解压与版本切换。这些组件属于配置环境的一部分，与用户侧的 WFP 完全分离。
 * </p>
 * <ul>
 *     <li>wine：配置环境阶段把所有内置版本解压到各自独立目录，
 *     启动时按容器选择直接引用对应版本目录。</li>
 *     <li>box64 / mesa：全局唯一，启动时若容器选择与当前记录版本不一致，
 *     先清理旧产物再解压新版本，并更新全局记录。</li>
 *     <li>dxvk / vkd3d：按容器直接解压到对应 wine prefix，全局记录当前生效版本。</li>
 * </ul>
 */
public final class BuiltinManager {

    private static final String KEY_BUILTIN_BOX64 = "builtin_box64_version";
    private static final String KEY_BUILTIN_MESA = "builtin_mesa_version";
    private static final String KEY_BUILTIN_FEX = "builtin_fex_version";
    private static final String KEY_BUILTIN_WOWBOX64 = "builtin_wowbox64_version";
    private static final String KEY_BUILTIN_BOX64EC = "builtin_box64ec_version";

    private static final String ASSET_PREFIX = "builtin/";
    private static final String DIR_WINE = "wine";
    private static final String DIR_BOX64 = "box64";
    private static final String DIR_MESA = "drivers";
    private static final String DIR_GRAPHIC = "graphic";
    private static final String DIR_FEX = "fex";
    private static final String DIR_WOWBOX64 = "wowbox64";
    private static final String DIR_BOX64EC = "box64ec";

    private static final String TZST_SUFFIX = ".tzst";

    /**
     * 全局唯一、内容由版本记录决定的内置组件标识。
     * <p>
     * 取值与 {@link #getCandidateVersions(String)} 的类别名一致，调试设置页的
     * 「重新解包」用它指代目标组件。
     * </p>
     */
    public static final String COMPONENT_BOX64 = "box64";
    public static final String COMPONENT_MESA = "mesa";

    private BuiltinManager() {
    }

    /**
     * 是否还有内置组件未安装（wine 所有版本 / box64 / mesa 默认版本）。
     */
    public static boolean needsInstall(@NonNull Context context) {
        return !wineVersionsInstalled()
                || !isInstalled(context, KEY_BUILTIN_BOX64)
                || !isInstalled(context, KEY_BUILTIN_MESA);
    }

    /**
     * wine 的所有内置版本目录是否都已解压。
     */
    private static boolean wineVersionsInstalled() {
        for (String version : getCandidateVersions("wine")) {
            if (!Files.isDirectory(getWineVersionDir(version)))
                return false;
        }
        return true;
    }

    /**
     * 配置环境阶段解压保底内置组件。
     * wine 解压所有内置版本到各自独立目录；box64 / mesa 解压默认版本。
     * 已解压的组件会跳过。进度回调为所有组件累加的全局进度。
     *
     * @param callback 解压进度回调，可为空
     */
    public static void installDefaults(@NonNull Context context,
                                       @Nullable CompressCallback callback) throws IOException, CompressorException {
        long[] completed = {0};
        CompressCallback merged = (source, dest, size, currentRead) -> {
            if (callback != null)
                callback.onProgress(source, dest, 0, completed[0] + currentRead);
        };
        for (String version : getCandidateVersions("wine")) {
            completed[0] += installWineVersion(context, version, merged);
        }
        completed[0] += install(context, KEY_BUILTIN_BOX64, DIR_BOX64,
                Constants.BUILTIN_BOX64_VERSION, getBox64Dir(), merged);
        install(context, KEY_BUILTIN_MESA, DIR_MESA,
                Constants.BUILTIN_MESA_VERSION, getMesaDir(), merged);
    }

    /**
     * 解压单个 wine 内置版本到其独立目录，已解压则跳过。
     *
     * @return 本次实际解压的包大小；已解压跳过时返回 0
     */
    private static long installWineVersion(@NonNull Context context, @NonNull String version,
                                           @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        Path targetDir = getWineVersionDir(version);
        if (Files.isDirectory(targetDir))
            return 0;
        long size = assetSize(context, assetPath(DIR_WINE, version));
        extractAsset(context, assetPath(DIR_WINE, version), targetDir, callback);
        return size;
    }

    /**
     * 重装内置 wine：删掉已解压的版本目录，然后重新解压全部内置版本。
     * <p>
     * wine 的版本目录名就是版本号，重新打包内置 wine 时版本号并不会变，因此设备上那份
     * 旧产物在版本一致时永远不会被替换（表现是「补丁改了、日志却没有」）。按项目约定
     * （见 AGENTS.md §3.1）这里不引入任何包内容/大小探测，而是把这个决定权交给用户：
     * 调试设置页的「重装 wine」手动触发一次。
     * </p>
     * <p>
     * 只动 {@code rootfs/opt/wine}（wine 专属目录）；容器与 Wine prefix 位于
     * {@code rootfs/home}，不受影响。box64 / mesa 已装时会被
     * {@link #installDefaults} 跳过。
     * </p>
     *
     * @param callback 解压进度回调，可为空
     */
    public static void reinstallWine(@NonNull Context context,
                                     @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        for (String version : getCandidateVersions("wine"))
            FileUtils.deletePath(getWineVersionDir(version));
        installDefaults(context, callback);
    }

    /**
     * 强制重新解压全局内置组件（box64 / mesa），忽略已装版本记录。
     * <p>
     * 这两个组件在设备上各只有一份解压目录，正常启动时按「版本记录与容器选择一致」直接
     * 跳过（{@link #ensureBox64} / {@link #ensureMesa}）。内置包内容改了、版本号却没变时，
     * 那份旧产物就永远不会被替换。与「重装 wine」一样，这里不做任何包内容探测
     * （见 AGENTS.md §3.1），只把这个动作交给用户在调试设置页手动触发。
     * </p>
     * <p>
     * 换掉的是<strong>版本记录里的那个版本</strong>，也就是设备上当前生效的那一份，而不是
     * 某个容器单独准备的版本；两者不一致时（例如容器选 0.4.0 而记录停在 0.4.4），要换
     * 容器选的那个得先让容器用它启动一次。rootfs 本体、容器与 Wine prefix 都不动。
     * </p>
     * <p>
     * 实现上只清掉版本记录，随后走正常安装路径 —— {@code ensure*} 在记录缺失时会自己删掉
     * 旧产物（mesa 连 {@code rootfs/opt/mesa} 软链一起）再重新解压。
     * </p>
     *
     * @param component 组件标识，见 {@link #COMPONENT_BOX64} / {@link #COMPONENT_MESA}
     */
    public static void reinstallGlobalComponent(@NonNull Context context,
                                                @NonNull String component)
            throws IOException, CompressorException {
        if (!COMPONENT_MESA.equals(component) && !COMPONENT_BOX64.equals(component))
            throw new IllegalArgumentException("Unknown builtin component: " + component);

        boolean mesa = COMPONENT_MESA.equals(component);
        String key = mesa ? KEY_BUILTIN_MESA : KEY_BUILTIN_BOX64;
        String version = getGlobalComponentVersion(context, component);
        // 失败时把记录写回去：解压抛异常时产物目录已经被删掉，记录要是也丢了，设备就停在
        // "既没产物也没记录"的状态上。写回旧记录不影响自愈（ensure* 见目录不存在仍会重解），
        // 但保留了"这台设备本来该用哪个版本"这个信息。
        String previous = recordedVersion(context, key);
        clearVersion(context, key);
        try {
            if (mesa)
                ensureMesa(context, version);
            else
                ensureBox64(context, version);
        } catch (IOException | CompressorException | RuntimeException e) {
            if (previous != null)
                recordVersion(context, key, previous);
            throw e;
        }
    }

    /**
     * 全局内置组件当前在设备上生效的版本。
     * <p>
     * 取版本记录；记录缺失、或记录的不是内置版本（容器选了 WFP 包时，记录可能停在旧的
     * 内置版本上）时回落到默认版本 —— 那个版本一定有对应的内置包，解压不会找不到 asset。
     * </p>
     *
     * @param component 组件标识，见 {@link #COMPONENT_BOX64} / {@link #COMPONENT_MESA}
     */
    @NonNull
    public static String getGlobalComponentVersion(@NonNull Context context,
                                                   @NonNull String component) {
        boolean mesa = COMPONENT_MESA.equals(component);
        String recorded = recordedVersion(context, mesa ? KEY_BUILTIN_MESA : KEY_BUILTIN_BOX64);
        if (recorded != null && getCandidateVersions(component).contains(recorded))
            return recorded;
        return mesa ? Constants.BUILTIN_MESA_VERSION : Constants.BUILTIN_BOX64_VERSION;
    }

    /**
     * @return 本次实际解压的包大小；已装跳过时返回 0
     */
    private static long install(@NonNull Context context, @NonNull String key,
                                @NonNull String dir, @NonNull String version,
                                @NonNull Path targetDir, @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        if (isInstalled(context, key))
            return 0;
        if (Files.isDirectory(targetDir))
            FileUtils.deleteDirectories(targetDir);
        long size = assetSize(context, assetPath(dir, version));
        extractAsset(context, assetPath(dir, version), targetDir, callback);
        recordVersion(context, key, version);
        return size;
    }

    /**
     * 配置环境阶段预计解压的内置组件总大小，用于进度条展示。
     */
    public static long getPendingDefaultSize(@NonNull Context context) {
        long total = 0;
        try {
            for (String version : getCandidateVersions("wine")) {
                if (!Files.isDirectory(getWineVersionDir(version)))
                    total += assetSize(context, assetPath(DIR_WINE, version));
            }
            if (!isInstalled(context, KEY_BUILTIN_BOX64))
                total += assetSize(context, assetPath(DIR_BOX64, Constants.BUILTIN_BOX64_VERSION));
            if (!isInstalled(context, KEY_BUILTIN_MESA))
                total += assetSize(context, assetPath(DIR_MESA, Constants.BUILTIN_MESA_VERSION));
        } catch (IOException ignored) {
        }
        return total;
    }

    /**
     * wine 全部内置版本的包大小合计。
     * <p>
     * wine 版本目录位于 {@code rootfs/opt/wine/&lt;version&gt;}，即在 rootfs 内部：
     * rootfs 重装会连它们一起清掉、随后必须重新解压。重装进度需要把这一部分算进总量，
     * 否则进度条到 100% 之后还要再跑两轮 wine 解压。
     * </p>
     *
     * @return 所有内置 wine 版本的资产大小合计
     */
    public static long getWineTotalSize(@NonNull Context context) {
        long total = 0;
        try {
            for (String version : getCandidateVersions("wine"))
                total += assetSize(context, assetPath(DIR_WINE, version));
        } catch (IOException ignored) {
        }
        return total;
    }

    /**
     * 确保 box64 的当前生效版本与容器选择一致。
     * 不一致时清理旧产物并解压新版本。
     */
    public static void ensureBox64(@NonNull Context context, @NonNull String selectedVersion)
            throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            selectedVersion = Constants.BUILTIN_BOX64_VERSION;
        Path box64Dir = getBox64Dir();
        // 除版本记录外还要校验产物本身：产物目录可能被外部清掉（rootfs 重装、用户手动删），
        // 只看版本号会在这里提前返回，让设备永远缺 box64 却没有自愈机会。
        if (Objects.equals(recordedVersion(context, KEY_BUILTIN_BOX64), selectedVersion)
                && Files.isDirectory(box64Dir))
            return;

        if (Files.isDirectory(box64Dir))
            FileUtils.deleteDirectories(box64Dir);
        extractAsset(context, assetPath(DIR_BOX64, selectedVersion), box64Dir, null);
        recordVersion(context, KEY_BUILTIN_BOX64, selectedVersion);
    }

    /**
     * 确保 mesa 的当前生效版本与容器选择一致。
     * 不一致时清理旧产物与 rootfs 软链，解压新版本后重建软链。
     */
    public static void ensureMesa(@NonNull Context context, @NonNull String selectedVersion)
            throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            selectedVersion = Constants.BUILTIN_MESA_VERSION;

        Path mesaDir = getMesaDir();
        Path rootfsOptMesa = getRootfsOptMesa();
        // rootfs 重装会带走 rootfs/opt/mesa 这个软链接（它在 rootfs 内，而解压目录
        // files/contents/builtin 在外面），此时版本记录仍在，只比对版本号会提前返回，
        // 设备上就永远没有 mesa 可用。故一并校验产物与软链接是否都还在。
        if (Objects.equals(recordedVersion(context, KEY_BUILTIN_MESA), selectedVersion)
                && Files.isDirectory(mesaDir)
                && Files.exists(rootfsOptMesa))
            return;

        if (Files.isDirectory(mesaDir))
            FileUtils.deleteDirectories(mesaDir);
        Files.deleteIfExists(rootfsOptMesa);
        extractAsset(context, assetPath(DIR_MESA, selectedVersion), mesaDir, null);
        Path mesaSource = mesaDir.resolve("mesa");
        if (Files.isDirectory(mesaSource)) {
            Files.createDirectories(rootfsOptMesa.getParent());
            Files.createSymbolicLink(rootfsOptMesa, mesaSource.toAbsolutePath());
        }
        recordVersion(context, KEY_BUILTIN_MESA, selectedVersion);
    }

    /**
     * 解压内置 dxvk / vkd3d 到指定 wine prefix 的 windows 目录。
     * 包内为 system32 / syswow64 结构，解压后自动覆盖对应 dll。
     * 是否已装由调用方按容器判断，此处只负责解压。
     *
     * @return 实际执行了解压返回 true；prefix 未初始化跳过时返回 false
     */
    public static boolean ensureDxvk(@NonNull Context context, @NonNull String selectedVersion,
                                     @NonNull Path winePrefixDir)
            throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            return false;

        Path windowsDir = winePrefixDir.resolve("drive_c/windows");
        if (!Files.isDirectory(windowsDir.resolve("system32"))
                || !Files.isDirectory(windowsDir.resolve("syswow64")))
            return false;

        extractAsset(context, assetPath(DIR_GRAPHIC, selectedVersion), windowsDir, null);
        return true;
    }

    /**
     * 解压内置 FEX 到指定目录（临时目录）。
     * 包内为 system32 结构（libarm64ecfex.dll / libwow64fex.dll / wowbox64.dll）。
     * 是否解压由调用方判断，此处只执行解压。
     */
    public static void extractFexTo(@NonNull Context context, @NonNull String selectedVersion,
                                    @NonNull Path targetDir) throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            return;
        extractAsset(context, assetPath(DIR_FEX, selectedVersion), targetDir, null);
    }

    /**
     * 读取全局记录中最后解压的 FEX 版本。
     *
     * @return 最后解压的 FEX 版本，未记录时返回 null
     */
    @Nullable
    public static String getRecordedFexVersion(@NonNull Context context) {
        return recordedVersion(context, KEY_BUILTIN_FEX);
    }

    /**
     * 记录最后解压的 FEX 版本。
     */
    public static void recordFexVersion(@NonNull Context context, @NonNull String version) {
        recordVersion(context, KEY_BUILTIN_FEX, version);
    }

    /**
     * 解压内置 wowbox64 到指定目录（临时目录）。
     * <p>
     * 包内为 {@code system32/wowbox64.dll} 结构。它只在容器的 HODLL 选了 wowbox64
     * 时才需要，是 fex 包之外的增量；是否解压由调用方判断，此处只执行解压。
     * </p>
     */
    public static void extractWowBox64To(@NonNull Context context,
                                         @NonNull String selectedVersion,
                                         @NonNull Path targetDir)
            throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            return;
        extractAsset(context, assetPath(DIR_WOWBOX64, selectedVersion), targetDir, null);
    }

    /**
     * 读取全局记录中最后解压的 wowbox64 版本。
     *
     * @return 最后解压的 wowbox64 版本，未记录时返回 null
     */
    @Nullable
    public static String getRecordedWowBox64Version(@NonNull Context context) {
        return recordedVersion(context, KEY_BUILTIN_WOWBOX64);
    }

    /**
     * 记录最后解压的 wowbox64 版本。
     */
    public static void recordWowBox64Version(@NonNull Context context, @NonNull String version) {
        recordVersion(context, KEY_BUILTIN_WOWBOX64, version);
    }

    /**
     * 解压内置 box64ec 到指定目录（临时目录）。
     * <p>
     * 包内为 {@code system32/box64ec.dll} 结构。它只在容器的 64 位后端选 box64ec
     * 时才需要，是独立于 fex 包的增量包；是否解压由调用方判断，此处只执行解压。
     * </p>
     */
    public static void extractBox64EcTo(@NonNull Context context,
                                        @NonNull String selectedVersion,
                                        @NonNull Path targetDir)
            throws IOException, CompressorException {
        if (selectedVersion.isEmpty())
            return;
        extractAsset(context, assetPath(DIR_BOX64EC, selectedVersion), targetDir, null);
    }

    /**
     * 读取全局记录中最后解压的 box64ec 版本。
     *
     * @return 最后解压的 box64ec 版本，未记录时返回 null
     */
    @Nullable
    public static String getRecordedBox64EcVersion(@NonNull Context context) {
        return recordedVersion(context, KEY_BUILTIN_BOX64EC);
    }

    /**
     * 记录最后解压的 box64ec 版本。
     */
    public static void recordBox64EcVersion(@NonNull Context context, @NonNull String version) {
        recordVersion(context, KEY_BUILTIN_BOX64EC, version);
    }

    @NonNull
    public static Path getWineDir() {
        return Rootfs.INSTANCE.getRootfsDir().resolve("opt/wine");
    }

    @NonNull
    public static Path getWineVersionDir(@NonNull String version) {
        return getWineDir().resolve(version);
    }

    @NonNull
    public static Path getBox64Dir() {
        return getBuiltinDir().resolve(DIR_BOX64);
    }

    @NonNull
    public static Path getMesaDir() {
        return getBuiltinDir().resolve(DIR_MESA);
    }

    @NonNull
    private static Path getBuiltinDir() {
        return Rootfs.INSTANCE.getFilesDir().resolve("contents/builtin");
    }

    /**
     * 内置组件的版本候选列表，按组件类别过滤。
     * 内置包随 APK 打包，版本列表固定写死，新增/删除需同步修改此处与 assets。
     *
     * @param category 组件类别（box64 / wine / dxvk / vkd3d / mesa）
     * @return 版本标识列表，如 {@code [box64-0.4.0, box64-0.4.4]}
     */
    @NonNull
    public static List<String> getCandidateVersions(@NonNull String category) {
        return switch (category) {
            // 一律新版本在前。选择页最终按标题倒序排，同版本号的架构变体（wine 的
            // arm64ec / x86_64）跟标题字母序走，与这里的书写顺序无关。
            case "box64" -> List.of("box64-0.4.4", "box64-0.4.2", "box64-0.4.0");
            case "wine" -> List.of("wine-10.10_arm64ec", "wine-10.10_x86_64");
            case "mesa" -> List.of(
                    "mesa-27.0.0", "mesa-26.3.2", "mesa-26.2.0");
            // -interop-r1 是按 interop 链路重打的变体，与同版本号的常规包并存
            case "dxvk" -> List.of(
                    "dxvk-2.4.1", "dxvk-2.3.1-interop-r1", "dxvk-2.3.1", "dxvk-1.10.3");
            case "vkd3d" -> List.of(
                    "vkd3d-3.1.0-interop-r1", "vkd3d-3.1.0", "vkd3d-3.0.1",
                    "vkd3d-2.14.1");
            case "fex" -> List.of("FEX-2612", "FEX-2611", "FEX-2610");
            // 版本号即 wowbox64.dll 内的 "WowBox64 arm64 vX.Y.Z" 串，
            // 分别编自 box64 上游 tag v0.4.3-4 / v0.4.4 / v0.4.5-2
            case "wowbox64" -> List.of("wowbox64-0.4.5", "wowbox64-0.4.4", "wowbox64-0.4.3");
            // 版本号即 box64ec.dll 里的 "Box64EC arm64 vX.Y.Z" 串
            case "box64ec" -> List.of(Constants.BUILTIN_BOX64EC_VERSION);
            default -> List.of();
        };
    }

    @NonNull
    private static Path getRootfsOptMesa() {
        return Rootfs.INSTANCE.getRootfsDir().resolve("opt/mesa");
    }

    private static void extractAsset(@NonNull Context context, @NonNull String assetPath,
                                     @NonNull Path targetDir, @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        try (InputStream in = context.getAssets().open(assetPath)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, in, targetDir,
                    assetSize(context, assetPath), callback);
        }
    }

    private static long assetSize(@NonNull Context context, @NonNull String assetPath)
            throws IOException {
        return FileUtils.getAssetFileSize(context, assetPath);
    }

    private static String assetPath(@NonNull String dir, @NonNull String version) {
        return ASSET_PREFIX + dir + "/" + version + TZST_SUFFIX;
    }

    private static boolean isInstalled(@NonNull Context context, @NonNull String key) {
        return recordedVersion(context, key) != null;
    }

    private static void recordVersion(@NonNull Context context, @NonNull String key,
                                      @NonNull String version) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        sp.edit().putString(key, version).apply();
    }

    @Nullable
    private static String recordedVersion(@NonNull Context context, @NonNull String key) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        return sp.getString(key, null);
    }

    private static void clearVersion(@NonNull Context context, @NonNull String key) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        sp.edit().remove(key).apply();
    }
}
