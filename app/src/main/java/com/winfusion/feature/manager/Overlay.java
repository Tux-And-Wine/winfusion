package com.winfusion.feature.manager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.input.overlay.OverlayProfile;
import com.winfusion.feature.input.overlay.utils.OverlayExporter;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 覆盖层类，持有覆盖层配置文件的对象，用于管理配置文件。
 */
public final class Overlay {

    private final OverlayProfile profile;
    private final String fileName;

    /**
     * 构造函数。
     *
     * @param profile  配置文件
     * @param fileName 文件名称
     */
    Overlay(@NonNull OverlayProfile profile, @NonNull String fileName) {
        this.profile = profile;
        this.fileName = fileName;
    }

    /**
     * 获取覆盖层配置文件对象。
     *
     * @return 配置文件对象。
     */
    @NonNull
    public OverlayProfile getProfile() {
        return profile;
    }

    /**
     * 获取覆盖层配置文件名称。
     *
     * @return 配置文件名称
     */
    @NonNull
    public String getFileName() {
        return fileName;
    }

    /**
     * 导出配置文件到外部存储。
     *
     * @return 导出的文件路径
     */
    @Nullable
    public Path export() {
        try {
            Path downloadDir = FileUtils.getOrCreateWinFusionDir();
            Path target = downloadDir.resolve(profile.getName() + ".iec");
            OverlayExporter.save(profile, target);
            return target;
        } catch (IOException e) {
            return null;
        }
    }
}
