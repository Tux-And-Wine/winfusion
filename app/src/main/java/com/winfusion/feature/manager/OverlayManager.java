package com.winfusion.feature.manager;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.application.WinfusionApplication;
import com.winfusion.feature.input.overlay.OverlayProfile;
import com.winfusion.feature.input.overlay.utils.OverlayParser;
import com.winfusion.feature.input.overlay.utils.OverlayExporter;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;

/**
 * 叠加层管理器类，用于提供叠加层管理功能，是静态单例的。
 */
public final class OverlayManager {

    public static final String OVERLAYS_DIR = "overlays";
    public static final String ASSETS_OVERLAY_DIR = "builtin/overlay";
    private static final String TAG = "OverlayManager";
    private static OverlayManager INSTANCE;

    private final Path overlayDir;

    private OverlayManager() {
        overlayDir = WinfusionApplication.getInstance().getFilesDir().toPath().resolve(OVERLAYS_DIR);
        try {
            FileUtils.checkDirectory(overlayDir);
        } catch (IOException e) {
            Log.e(TAG, "Failed to create overlays dir.", e);
        }
        installBuiltinOverlay();
    }

    public static OverlayManager getInstance() {
        if (INSTANCE == null)
            INSTANCE = new OverlayManager();
        return INSTANCE;
    }

    /**
     * 安装全部的内置覆盖层。
     */
    public void installBuiltinOverlay() {
        Context context = WinfusionApplication.getInstance();
        try {
            String[] files = context.getAssets().list(ASSETS_OVERLAY_DIR);
            if (files == null)
                return;
            for (String f : files) {
                if (!f.endsWith(".iec"))
                    continue;
                Path target = overlayDir.resolve(f);
                if (Files.isRegularFile(target))
                    continue;
                String assetsPath = ASSETS_OVERLAY_DIR + "/" + f;
                FileUtils.copyFileFromAssets(context, assetsPath, target);
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed to install builtin overlays.", e);
        }
    }

    /**
     * 恢复覆盖层配置文件为内置。
     *
     * @param fileName 文件名称
     */
    public void resetBuiltinOverlay(@NonNull String fileName) {
        try {
            Path target = overlayDir.resolve(fileName);
            String assetsPath = ASSETS_OVERLAY_DIR + "/" + fileName;
            FileUtils.deleteFileIfExist(target);
            FileUtils.copyFileFromAssets(WinfusionApplication.getInstance(), assetsPath, target);
        } catch (IOException e) {
            Log.e(TAG, "Failed to reset overlay.", e);
        }
    }

    /**
     * 创建一个覆盖层。
     *
     * @param name 覆盖层名称
     * @return 覆盖层对象
     */
    @NonNull
    public Overlay createOverlay(@NonNull String name) {
        String fileName = getAvailableOverlayName(name);
        OverlayProfile profile = new OverlayProfile();
        profile.setName(fileName);
        try {
            OverlayExporter.save(profile, overlayDir.resolve(fileName + ".iec"));
        } catch (IOException e) {
            Log.e(TAG, "Failed to create new overlay file.", e);
        }
        return new Overlay(profile, fileName + ".iec", false);
    }

    /**
     * 删除覆盖层配置文件。
     *
     * @param overlay 覆盖层对象
     */
    public void deleteOverlay(@NonNull Overlay overlay) {
        try {
            FileUtils.deleteFileIfExist(overlayDir.resolve(overlay.getFileName()));
        } catch (IOException e) {
            Log.e(TAG, "Failed to delete overlay.", e);
        }
    }

    /**
     * 保存配置文件对象。
     *
     * @param profile  配置文件对象
     * @param fileName 文件名称
     */
    public void saveOverlay(@NonNull OverlayProfile profile, @NonNull String fileName) {
        try {
            Path target = overlayDir.resolve(fileName);
            OverlayExporter.save(profile, target);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save overlay.", e);
        }
    }

    /**
     * 保存配置文件对象。
     *
     * @param overlay 覆盖层对象
     */
    public void saveOverlay(@NonNull Overlay overlay) {
        saveOverlay(overlay.getProfile(), overlay.getFileName());
    }

    /**
     * 重命名配置文件。
     *
     * @param overlay 覆盖层对象
     * @param newName 新名称
     * @return 重命名是否成功；新名称与现有文件冲突时返回 false
     */
    public boolean renameOverlay(@NonNull Overlay overlay, @NonNull String newName) {
        String cleaned = sanitizeName(newName);
        if (cleaned.isEmpty())
            return false;
        String targetFileName = cleaned + ".iec";
        if (Files.exists(overlayDir.resolve(targetFileName)))
            return false;
        OverlayProfile profile = new OverlayProfile();
        profile.setName(cleaned);
        profile.setConfigs(overlay.getProfile().getConfigs());
        try {
            OverlayExporter.save(profile, overlayDir.resolve(targetFileName));
        } catch (IOException e) {
            Log.e(TAG, "Failed to save overlay on rename.", e);
            return false;
        }
        String oldFileName = overlay.getFileName();
        if (!oldFileName.equals(targetFileName)) {
            try {
                FileUtils.deleteFileIfExist(overlayDir.resolve(oldFileName));
            } catch (IOException e) {
                Log.e(TAG, "Failed to delete old overlay file.", e);
            }
        }
        return true;
    }

    /**
     * 克隆覆盖层，并保存配置文件。
     *
     * @param overlay 覆盖层对象
     * @return 新的覆盖层对象
     */
    @NonNull
    public Overlay duplicateOverlay(@NonNull Overlay overlay) {
        String fileName = getAvailableOverlayName(overlay.getFileName().replace(".iec", ""));
        OverlayProfile profile = new OverlayProfile();
        profile.setName(fileName);
        profile.setConfigs(overlay.getProfile().getConfigs());
        try {
            OverlayExporter.save(profile, overlayDir.resolve(fileName + ".iec"));
        } catch (IOException e) {
            Log.e(TAG, "Failed to duplicate overlay.", e);
        }
        return new Overlay(profile, fileName + ".iec", false);
    }

    /**
     * 从 Uri 导入覆盖层，并保存配置文件。
     *
     * @param uri uri 对象
     * @return 覆盖层对象
     */
    @Nullable
    public Overlay importOverlay(@NonNull Uri uri) {
        try {
            OverlayProfile profile = OverlayParser.parse(uri, WinfusionApplication.getInstance());
            String baseName = extractNameFromUri(uri);
            String fileName = getAvailableImportName(baseName);
            profile.setName(fileName);
            OverlayExporter.save(profile, overlayDir.resolve(fileName + ".iec"));
            return new Overlay(profile, fileName + ".iec", false);
        } catch (IOException | OverlayParser.BadOverlayProfileFormatException e) {
            Log.e(TAG, "Failed to import overlay.", e);
            return null;
        } catch (RuntimeException e) {
            /* 选错文件是常态（文件管理器里随手点一个 .json 很常见）：内容能当 JSON 读、
             * 但缺字段的那些会在解析深处抛 NPE / IllegalStateException。这条路跑在
             * 容器页里，抛出去就是整个游戏跟着崩，所以统一按"导入失败"处理。 */
            Log.e(TAG, "Failed to import overlay: malformed profile.", e);
            return null;
        }
    }

    /**
     * 从 Uri 提取文件名（去掉目录前缀与 .iec 后缀）。
     */
    @NonNull
    private String extractNameFromUri(@NonNull Uri uri) {
        String segment = uri.getLastPathSegment();
        if (segment == null)
            return "overlay";
        // SAF 返回的路径形如 primary:xxx.iec 或 document/xxx.iec，剥掉前缀
        int colon = segment.lastIndexOf(':');
        if (colon >= 0)
            segment = segment.substring(colon + 1);
        int slash = segment.lastIndexOf('/');
        if (slash >= 0)
            segment = segment.substring(slash + 1);
        int dot = segment.lastIndexOf('.');
        return dot > 0 ? segment.substring(0, dot) : segment;
    }

    /**
     * 生成不冲突的覆盖层文件名（非导入场景，重名追加 -1、-2...）。
     */
    @NonNull
    private String getAvailableOverlayName(@NonNull String baseName) {
        String cleaned = sanitizeName(baseName);
        if (cleaned.isEmpty())
            cleaned = "overlay";
        if (!Files.exists(overlayDir.resolve(cleaned + ".iec")))
            return cleaned;
        for (int i = 1; i <= 1024; i++) {
            String candidate = cleaned + "-" + i;
            if (!Files.exists(overlayDir.resolve(candidate + ".iec")))
                return candidate;
        }
        throw new IllegalStateException("Tried 1024 times but no available overlay name: " + cleaned);
    }

    /**
     * 生成不冲突的导入文件名（重名追加 (副本)，再次重名继续累加）。
     */
    @NonNull
    private String getAvailableImportName(@NonNull String baseName) {
        String cleaned = sanitizeName(baseName);
        if (cleaned.isEmpty())
            cleaned = "overlay";
        if (!Files.exists(overlayDir.resolve(cleaned + ".iec")))
            return cleaned;
        String candidate = cleaned;
        do {
            candidate += "(副本)";
        } while (Files.exists(overlayDir.resolve(candidate + ".iec")));
        return candidate;
    }

    /**
     * 清洗文件名中的非法字符，避免生成无效路径。
     */
    @NonNull
    private static String sanitizeName(@NonNull String name) {
        return name.replaceAll("[/\\\\:*?\"<>|]", "_").trim();
    }

    /**
     * 通过文件名获取覆盖层对象。
     *
     * @return 如果文件存在，则解析并返回覆盖层对象，否则返回 null
     */
    @Nullable
    public Overlay getOverlayByFileName(@NonNull String fileName) {
        try {
            Path path = overlayDir.resolve(fileName);
            OverlayProfile profile = OverlayParser.parse(path);
            return new Overlay(profile, fileName, false);
        } catch (IOException | OverlayParser.BadOverlayProfileFormatException e) {
            return null;
        }
    }

    /**
     * 扫描并返回所有的覆盖层。
     *
     * @return 覆盖层集合
     */
    @NonNull
    public Collection<Overlay> getOverlays() {
        ArrayList<Overlay> list = new ArrayList<>();
        try {
            FileUtils.listPaths(overlayDir, path -> {
                if (!Files.isRegularFile(path))
                    return;
                OverlayProfile profile;
                try {
                    profile = OverlayParser.parse(path);
                } catch (IOException | OverlayParser.BadOverlayProfileFormatException e) {
                    return;
                }
                String fileName = path.getFileName().toString();
                list.add(new Overlay(profile, fileName, fileName.startsWith("default")));
            });
            list.sort(Comparator.comparing(Overlay::getFileName));
        } catch (IOException e) {
            Log.e(TAG, "Failed to get overlays.", e);
        }
        return list;
    }
}
