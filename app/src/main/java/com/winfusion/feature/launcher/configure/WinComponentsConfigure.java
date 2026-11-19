package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.env.WinComponentsSelection;
import com.winfusion.core.registry.WinComponents;
import com.winfusion.core.registry.WinComponentsParser;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.WinePrefixUtils;
import com.winfusion.feature.launcher.WineServerUtils;
import com.winfusion.feature.manager.Container;
import com.winfusion.utils.FileUtils;

import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wine 函数库配置。
 * <p>
 * 按容器的选择逐组件切换实现：
 * <ul>
 *     <li><b>原生</b>：解压 {@code wincomponents/<标识>.tzst} 覆盖到前缀的
 *     {@code drive_c/windows}，并在 {@code Software\Wine\DllOverrides} 中把这些库标为
 *     {@code native,builtin}；</li>
 *     <li><b>内建</b>：清单里 {@code restoreBuiltinDlls} 为真时从 Wine 本体复制内置库回来
 *     （见 {@link WinePrefixUtils#restoreBuiltinDlls}），为假时把此前装入的文件删掉；
 *     同时从 DllOverrides 中删去对应项，让 Wine 按默认加载（内建优先）。</li>
 *     <li><b>仅内建</b>：文件处理与内建相同，但把 DllOverrides 标为 {@code builtin}，
 *     只认 Wine 内建实现，不回落到磁盘上的原生库。</li>
 *     <li><b>游戏自带</b>：不替换任何文件（既不装入也不还原），只把这些库在 DllOverrides
 *     中标为 {@code native}，让游戏目录里自带的动态库优先被加载。</li>
 * </ul>
 * DirectSound 与 Windows Media 解码器另有 CLSID / InprocServer32 注册表项，随组件切换
 * 同步写入（见 {@link WineRegistryConfigurator#applyWinComponentKeys}）。
 * </p>
 * <p>
 * 已生效的选择记录在前缀根目录的 {@code .wincomponents} 文件里，而不是容器配置：
 * 前缀被删除重建（切换 wine 版本、重装 rootfs 等）时记录随之消失，
 * 下次启动会按当前选择重新应用，不会出现「记录说装过、前缀里其实没有」的漂移。
 * 只有在选择与记录不一致时才动文件与注册表。
 * </p>
 */
public class WinComponentsConfigure extends Configure {

    /** 原生库在 DllOverrides 中的覆盖值。 */
    private static final String NATIVE_OVERRIDE = "native,builtin";

    /** 游戏自带库在 DllOverrides 中的覆盖值：只认原生库，不做任何文件替换。 */
    private static final String GAME_OVERRIDE = "native";

    /** 仅内建模式在 DllOverrides 中的覆盖值：只认 Wine 内建实现，不回落到原生库。 */
    private static final String BUILTIN_ONLY_OVERRIDE = "builtin";

    /**
     * 已生效记录的内容版本，写在记录文件首行。
     * <p>
     * 记录里只有「每个组件选了哪一档」，记不下注册表里实际写到的值。当档位没变、但该档对应的
     * 注册表内容变了时（例如 Windows Media 解码器的 {@code InprocServer32} 曾指向
     * {@code winegstreamer.dll}，而该模块自 wine 9.16 起已不再提供那两个 DMO 类），
     * 比对结果一致、{@code configure} 会整段跳过，脏值就永远留在前缀里。
     * 递增这个版本号让旧记录整体失效，触发一次完整重应用；没有版本行的老记录同理。
     * </p>
     */
    private static final String APPLIED_RECORD_VERSION = "2";

    /** 已生效选择的记录文件，位于 wine 前缀根目录（随前缀一起被删除重建）。 */
    private static final String APPLIED_RECORD_FILE = ".wincomponents";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        apply(profile, context, false);
    }

    /**
     * 强制重新应用全部组件，忽略前缀里的已生效记录，按当前选择把每个组件重装一遍。
     * <p>
     * 供调试入口使用：包内容改了但标识没变（例如原生库换了实现）时，
     * {@link #configure} 会因「选择与记录一致」而整段跳过，旧文件就永远留在前缀里。
     * 本方法把记录视为空，从而走完解包与注册表写入的完整流程。
     * 与首次应用等价，只是不做「有没有变过」的比对 —— 因此比重装 Rootfs 轻，比什么都不做重。
     * </p>
     *
     * @param profile 目标容器/快照的运行配置
     * @param context 上下文，用于读取组件包资产
     */
    public void forceReapply(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        apply(profile, context, true);
    }

    private void apply(@NonNull Profile profile, @NonNull Context context, boolean force)
            throws LauncherException {
        AppliedState state = readState(profile, context, force);

        Container container = profile.getContainer();
        Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
        if (!Files.isDirectory(windowsDir.resolve("system32"))
                || !Files.isDirectory(windowsDir.resolve("syswow64")))
            return;

        List<ComponentChange> changes = collectChanges(state);
        if (changes.isEmpty())
            return;

        // 原生组件是逐包解压的，每个包的回调 currentRead 都从 0 开始；
        // 上层按「本阶段已完成字节 + 当前包已读字节」算进度，所以这里要跨包累加已完成大小。
        CompressCallback callback = getProgressCallback();
        long[] completedBytes = {0};
        CompressCallback mergedCallback = callback == null ? null
                : (source, dest, archiveSize, currentRead) ->
                callback.onProgress(source, dest, archiveSize,
                        completedBytes[0] + currentRead);

        // 逐组件同步文件。删除/还原是幂等的：内建组件无论此前装没装过都可以直接执行。
        Map<String, String> overrideChanges = new LinkedHashMap<>();
        List<String> specialKeyComponents = new ArrayList<>();
        for (ComponentChange change : changes) {
            try {
                switch (change.mode()) {
                    case NATIVE -> {
                        String assetPath = assetPathOf(change.identifier());
                        extractComponent(context, assetPath, windowsDir, mergedCallback);
                        completedBytes[0] += FileUtils.getAssetFileSize(context, assetPath);
                    }
                    case BUILTIN, BUILTIN_ONLY -> {
                        if (change.component().isRestoreBuiltinDlls())
                            WinePrefixUtils.restoreBuiltinDlls(profile, windowsDir,
                                    change.component().getDllNames());
                        else
                            removeExtractedFiles(context, change.identifier(), windowsDir);
                    }
                    // 游戏自带：文件一概不碰，只改注册表（见下方 overrideChanges）
                    case GAME -> {
                    }
                }
            } catch (IOException | CompressorException e) {
                throw new LauncherException("Failed to apply win component: "
                        + change.identifier(), e);
            }

            for (String lib : change.component().getDllNames())
                overrideChanges.put(lib, switch (change.mode()) {
                    case NATIVE -> NATIVE_OVERRIDE;
                    case GAME -> GAME_OVERRIDE;
                    case BUILTIN_ONLY -> BUILTIN_ONLY_OVERRIDE;
                    case BUILTIN -> null;
                });
            if (change.identifier().equals("directsound")
                    || change.identifier().equals("wmdecoder"))
                specialKeyComponents.add(change.identifier());
        }

        applyRegistry(profile, context, overrideChanges, specialKeyComponents, state.selection());

        try {
            // writeBytesToFile 拒绝覆盖已存在的文件，记录文件是「重写」语义，直接用 Files.write
            Files.write(container.getWinePrefixDir().resolve(APPLIED_RECORD_FILE),
                    (APPLIED_RECORD_VERSION + "\n" + state.selection())
                            .getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new LauncherException("Failed to write wine libraries record.", e);
        }
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        long total = 0;
        for (ComponentChange change : collectChanges(readState(profile, context, false))) {
            if (change.mode() != WinComponentsSelection.Mode.NATIVE)
                continue;
            try {
                total += FileUtils.getAssetFileSize(context, assetPathOf(change.identifier()));
            } catch (IOException e) {
                throw new LauncherException(e);
            }
        }
        return total;
    }

    /**
     * 函数库覆盖不是启动前提：这一步失败最多是容器里的某个实现没换过去，wine 照样能起，
     * 用户进去之后可以改「函数库」设置再重试。
     */
    @Override
    public boolean isStartupCritical() {
        return false;
    }

    @Override
    public int stageResId() {
        return R.string.win_components;
    }

    /**
     * 读取本次启动所需的全部状态：清单、当前选择、前缀中的已生效记录。
     *
     * @param force 为真时把已生效记录视为空，使每个组件都判定为「需要应用」
     */
    @NonNull
    private AppliedState readState(@NonNull Profile profile, @NonNull Context context, boolean force)
            throws LauncherException {
        WinComponents winComponents;
        try {
            winComponents = WinComponentsParser.parseFromAssets(
                    Constants.WINCOMPONENTS_CONFIG_ASSET, context);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }

        WinComponentsSelection selection =
                profile.getSettingWrapper().getContainerWinComponentsSelection();
        WinComponentsSelection applied = force
                ? new WinComponentsSelection()
                : readAppliedSelection(profile.getContainer().getWinePrefixDir());
        return new AppliedState(winComponents, selection, applied);
    }

    /**
     * 找出选择与已生效记录不一致的组件。
     * <p>
     * 清单里有、但选择字符串里没写的组件，按内建（{@code 0}）论处。
     * 记录里没有的组件一律视为需要应用。
     * </p>
     */
    @NonNull
    private List<ComponentChange> collectChanges(@NonNull AppliedState state) {
        List<ComponentChange> changes = new ArrayList<>();
        for (String identifier : state.winComponents().getIdentifiers()) {
            WinComponents.Component component = state.winComponents().getComponent(identifier);
            if (component == null)
                continue;
            WinComponentsSelection.Mode mode = state.selection().getMode(identifier);
            if (state.applied().contains(identifier)
                    && state.applied().getMode(identifier) == mode)
                continue;
            changes.add(new ComponentChange(identifier, component, mode));
        }
        return changes;
    }

    /**
     * 把 DllOverrides 与 DirectSound / WMA 解码器的特殊键写进注册表。
     * <p>
     * 写之前先结束 wineserver：它会把注册表缓存在内存中并异步回写，
     * 在它存活期间直接改文件会被无视甚至覆盖（与 DirectX 包装器的处理一致）。
     * </p>
     */
    private void applyRegistry(@NonNull Profile profile,
                               @NonNull Context context,
                               @NonNull Map<String, String> overrideChanges,
                               @NonNull List<String> specialKeyComponents,
                               @NonNull WinComponentsSelection selection)
            throws LauncherException {
        WineServerUtils.stop(profile, context);

        try {
            WineRegistryConfigurator.applyDllOverrides(
                    profile.getContainer().getRegistryPath(WineRegExporter.RegType.User),
                    overrideChanges);
            Path systemReg = profile.getContainer().getRegistryPath(WineRegExporter.RegType.System);
            for (String identifier : specialKeyComponents)
                WineRegistryConfigurator.applyWinComponentKeys(
                        systemReg, identifier,
                        selection.getMode(identifier) == WinComponentsSelection.Mode.NATIVE);
        } catch (IOException | RegistryException e) {
            throw new LauncherException(e);
        }
    }

    /**
     * 读取前缀中记录的已生效选择。记录不存在、内容为空，或首行不是当前
     * {@link #APPLIED_RECORD_VERSION} 时返回空集合（即所有组件都视为要应用）。
     */
    @NonNull
    private static WinComponentsSelection readAppliedSelection(@NonNull Path prefixDir)
            throws LauncherException {
        Path record = prefixDir.resolve(APPLIED_RECORD_FILE);
        if (!Files.isRegularFile(record))
            return new WinComponentsSelection();
        try (InputStream in = Files.newInputStream(record)) {
            String content = new String(FileUtils.readAllBytes(in), StandardCharsets.UTF_8).trim();
            int newline = content.indexOf('\n');
            if (newline < 0
                    || !APPLIED_RECORD_VERSION.equals(content.substring(0, newline).trim()))
                return new WinComponentsSelection();
            return new WinComponentsSelection(content.substring(newline + 1).trim());
        } catch (IOException e) {
            throw new LauncherException("Failed to read wine libraries record.", e);
        }
    }

    /**
     * 解压原生组件包到前缀。
     */
    private void extractComponent(@NonNull Context context, @NonNull String assetPath,
                                  @NonNull Path windowsDir,
                                  @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        try (InputStream in = context.getAssets().open(assetPath)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, in, windowsDir,
                    FileUtils.getAssetFileSize(context, assetPath), callback);
        }
    }

    /**
     * 移除此前装入的原生文件。
     * <p>
     * 用于没有内置实现可还原的组件（{@code restoreBuiltinDlls} 为假）：只按包里的条目清理
     * {@code .dll} / {@code .manifest} / {@code *_deadbeef}，不写入任何文件 ——
     * 与「解开包、遇到这些文件就删掉、其余跳过」等效，但不产生任何中间文件。
     * </p>
     */
    private void removeExtractedFiles(@NonNull Context context, @NonNull String identifier,
                                      @NonNull Path windowsDir) throws IOException {
        String assetPath = assetPathOf(identifier);
        try (InputStream in = context.getAssets().open(assetPath);
             ArchiveInputStream<TarArchiveEntry> ais = new TarArchiveInputStream(
                     new ZstdCompressorInputStream(in))) {
            TarArchiveEntry entry;
            while ((entry = ais.getNextEntry()) != null) {
                if (!ais.canReadEntryData(entry))
                    continue;
                // 目录条目的名字带结尾斜杠，按解析后的最后一段判断
                Path path = windowsDir.resolve(entry.getName());
                Path fileName = path.getFileName();
                String name = fileName == null ? "" : fileName.toString();
                if (!name.endsWith(".dll") && !name.endsWith(".manifest")
                        && !name.endsWith("_deadbeef"))
                    continue;
                FileUtils.deletePath(path);
            }
        }
    }

    @NonNull
    private static String assetPathOf(@NonNull String identifier) {
        return Constants.WINCOMPONENTS_ASSET_DIR + identifier + ".tzst";
    }

    /**
     * 一次启动的输入状态。
     */
    private record AppliedState(@NonNull WinComponents winComponents,
                                @NonNull WinComponentsSelection selection,
                                @NonNull WinComponentsSelection applied) {
    }

    /**
     * 一个需要应用的组件变更。
     */
    private record ComponentChange(@NonNull String identifier,
                                   @NonNull WinComponents.Component component,
                                   @NonNull WinComponentsSelection.Mode mode) {
    }
}
