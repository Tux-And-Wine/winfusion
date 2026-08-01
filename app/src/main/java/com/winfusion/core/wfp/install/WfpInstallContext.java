package com.winfusion.core.wfp.install;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * WFP 安装上下文。
 * <p>
 * 持有安装/散布文件所需的目录信息，并把目标模板字符串（如
 * {@code ${wine_system32}/d3d11.dll}）解析为实际路径。
 * </p>
 */
public final class WfpInstallContext {

    private final Path winePrefixDir;
    private final Path rootfsDir;
    @Nullable
    private final Path wineInstallDir;
    private final Map<String, String> templateMap = new LinkedHashMap<>();

    public WfpInstallContext(@NonNull Path winePrefixDir, @NonNull Path rootfsDir,
                             @Nullable Path wineInstallDir) {
        this.winePrefixDir = winePrefixDir;
        this.rootfsDir = rootfsDir;
        this.wineInstallDir = wineInstallDir;

        templateMap.put("${wine_prefix}", winePrefixDir.toString());
        templateMap.put("${wine_system32}",
                winePrefixDir.resolve("drive_c/windows/system32").toString());
        templateMap.put("${wine_syswow64}",
                winePrefixDir.resolve("drive_c/windows/syswow64").toString());
        templateMap.put("${rootfs}", rootfsDir.toString());
        templateMap.put("${rootfs_lib}", rootfsDir.resolve("usr/lib").toString());
        templateMap.put("${rootfs_bin}", rootfsDir.resolve("usr/bin").toString());
        templateMap.put("${rootfs_share}", rootfsDir.resolve("usr/share").toString());
        templateMap.put("${localbin}", rootfsDir.resolve("usr/local/bin").toString());
        if (wineInstallDir != null)
            templateMap.put("${wine_install}", wineInstallDir.toString());
    }

    @NonNull
    public Path getWinePrefixDir() {
        return winePrefixDir;
    }

    @NonNull
    public Path getRootfsDir() {
        return rootfsDir;
    }

    @Nullable
    public Path getWineInstallDir() {
        return wineInstallDir;
    }

    /**
     * 解析目标模板为实际路径。
     * 未识别的模板占位符会原样保留。
     *
     * @param targetTemplate 目标模板
     * @return 解析后的路径
     */
    @NonNull
    public Path resolve(@NonNull String targetTemplate) {
        String resolved = targetTemplate;
        for (Map.Entry<String, String> entry : templateMap.entrySet())
            resolved = resolved.replace(entry.getKey(), entry.getValue());
        return Paths.get(resolved);
    }
}
