package com.winfusion.feature.manager;

import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;
import static com.winfusion.feature.manager.Constants.BuiltinSoundfontAsset;
import static com.winfusion.feature.manager.Constants.BuiltinVersion;
import static com.winfusion.feature.manager.Constants.BuiltinWfpPackages;
import static com.winfusion.feature.manager.Constants.BuiltinWfpManifest;
import static com.winfusion.feature.manager.Constants.Cache;
import static com.winfusion.feature.manager.Constants.Contents;
import static com.winfusion.feature.manager.Constants.Soundfont;
import static com.winfusion.feature.manager.Constants.Wfp;
import static com.winfusion.feature.manager.Constants.WfpProfile;
import static com.winfusion.feature.manager.Constants.contentDirs;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.ArchiveTypeDetector;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.soundfont.SoundFontInfo;
import com.winfusion.core.soundfont.SoundFontParser;
import com.winfusion.core.wfp.RemoteContent;
import com.winfusion.core.wfp.RemoteContentParser;
import com.winfusion.core.wfp.Downloader;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.content.model.WfpModel;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.UriUtils;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ContentManager {

    private static final String TAG = "ContentsManager";
    private static ContentManager instance;

    private static volatile Map<String, String> builtinIdToPath;
    private static volatile Map<String, String> builtinPathToId;
    private static volatile Map<String, Wfp> builtinWfpByPath;
    private final AtomicBoolean cacheCleaned = new AtomicBoolean(false);

    private final Path contentsPath;

    private ContentManager() {
        contentsPath = Paths.get(WinfusionApplication.getInstance().getFilesDir().getAbsolutePath(), Contents);
    }

    @NonNull
    public static ContentManager getInstance() {
        if (instance == null)
            instance = new ContentManager();

        return instance;
    }

    @NonNull
    public List<BaseContentModel> generateModels() {
        createContentDirs();
        installBuiltinSoundfont();
        ArrayList<BaseContentModel> models = new ArrayList<>();
        generateSoundfontModels(models);
        generateWfpModels(models);
        return models;
    }

    /**
     * 只包含已安装组件的模型列表，不读取 assets 包内容。
     */
    @NonNull
    public List<BaseContentModel> generateInstalledModels() {
        createContentDirs();
        installBuiltinSoundfont();
        ArrayList<BaseContentModel> models = new ArrayList<>();
        generateSoundfontModels(models);
        generateInstalledWfpModels(models);
        return models;
    }

    @Nullable
    public SoundfontInstaller installSoundfont(@NonNull Uri source) {
        try (InputStream stream = WinfusionApplication.getInstance().getContentResolver().openInputStream(source)) {
            SoundFontParser parser = new SoundFontParser();
            if (stream == null)
                return null;

            parser.load(stream);

            SoundFontInfo info = parser.getInfo();
            if (info == null)
                return null;

            String fileName = UriUtils.getFileNameFromUri(WinfusionApplication.getInstance(), source);
            Path path = contentsPath.resolve(Soundfont).resolve(fileName);

            return new SoundfontInstaller(info, source, path);
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            return null;
        }
    }

    public void uninstallSoundfont(@NonNull String fileName) {
        try {
            Files.delete(contentsPath.resolve(Soundfont).resolve(fileName));
        } catch (IOException e) {
            Log.d(TAG, "Failed to uninstall soundfont: " + e.getMessage());
        }
    }

    @NonNull
    public WfpInstaller installWfp(@NonNull Uri source) throws IOException, CompressorException,
            WfpParser.BadWfpFormatException, WfpAlreadyExistsException {

        com.winfusion.core.wfp.Wfp wfp;
        ArchiveType type = ArchiveTypeDetector.detect(WinfusionApplication.getInstance(), source);
        if (type == null)
            throw new CompressorException("Unknown archive type.");

        try (InputStream inputStream = TarCompressor.extractFile(type, source, Paths.get(WfpProfile),
                WinfusionApplication.getInstance())) {

            wfp = WfpParser.parse(inputStream);
        }

        if (!checkWfpUnique(wfp))
            throw new WfpAlreadyExistsException(wfp);

        Path cachePath = contentsPath.resolve(Cache).resolve(UUID.randomUUID().toString());
        Files.createDirectories(cachePath);
        wfp.setWfpHome(cachePath.toAbsolutePath().toString());

        TarCompressor.extract(type, source, cachePath, null, WinfusionApplication.getInstance());

        return new WfpInstaller(wfp, contentsPath);
    }

    /**
     * 下载远程内容包并解压到缓存，返回待确认安装的实例。
     *
     * @param content  远程内容信息
     * @param callback 下载进度回调
     */
    @NonNull
    public WfpInstaller installRemoteContent(@NonNull RemoteContent content,
                                             @Nullable Downloader.OnProgressListener callback)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException,
            WfpAlreadyExistsException {

        Path downloadPath = contentsPath.resolve(Cache)
                .resolve("remote-" + UUID.randomUUID());
        boolean downloaded = Downloader.downloadFile(content.getRemoteUrl(), downloadPath,
                callback, null);
        if (!downloaded)
            throw new IOException("Failed to download: " + content.getRemoteUrl());

        try {
            ArchiveType type = ArchiveTypeDetector.detect(downloadPath);
            if (type == null)
                throw new CompressorException("Unknown archive type.");
            return installFromArchive(type, downloadPath);
        } finally {
            Files.deleteIfExists(downloadPath);
        }
    }

    /**
     * 从压缩包文件校验并解压到缓存，返回待确认安装的实例。
     */
    @NonNull
    private WfpInstaller installFromArchive(@NonNull ArchiveType type, @NonNull Path source)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException,
            WfpAlreadyExistsException {

        Wfp wfp;
        try (InputStream inputStream = TarCompressor.extractFile(type, source,
                Paths.get(WfpProfile))) {
            wfp = WfpParser.parse(inputStream);
        }

        if (!checkWfpUnique(wfp))
            throw new WfpAlreadyExistsException(wfp);

        Path cachePath = contentsPath.resolve(Cache).resolve(UUID.randomUUID().toString());
        Files.createDirectories(cachePath);
        wfp.setWfpHome(cachePath.toAbsolutePath().toString());

        TarCompressor.extract(type, source, cachePath, null);

        return new WfpInstaller(wfp, contentsPath);
    }

    /**
     * 从远程仓库地址拉取内容清单。
     */
    @NonNull
    public List<RemoteContent> fetchRemoteContents(@NonNull String url) {
        StringBuilder json = new StringBuilder();
        if (!Downloader.downloadString(url, json))
            return new ArrayList<>();
        return RemoteContentParser.parse(json.toString());
    }

    private void installBuiltinWfp(@NonNull String path, @NonNull String version,
                                   @NonNull Context context, @Nullable CompressCallback callback)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {

        ArchiveType type;
        try (InputStream inputStream = context.getAssets().open(path)) {
            type = ArchiveTypeDetector.detect(inputStream);
            if (type == null)
                throw new CompressorException("Unknown archive type.");
        }

        Path cachePath = contentsPath.resolve(Cache).resolve(UUID.randomUUID().toString());
        Files.createDirectories(cachePath);
        try {
            try (InputStream inputStream = context.getAssets().open(path)) {
                TarCompressor.extract(type, inputStream, cachePath,
                        FileUtils.getAssetFileSize(context, path), callback);
            }

            com.winfusion.core.wfp.Wfp wfp = WfpParser.parse(cachePath.resolve(WfpProfile));
            Files.write(cachePath.resolve(BuiltinVersion), version.getBytes(StandardCharsets.UTF_8));
            Path wfpHome = getWfpHomeById(wfp.toIdentifier());
            Path backupPath = contentsPath.resolve(Cache).resolve(
                    wfpHome.getFileName() + ".backup-" + UUID.randomUUID());
            Files.createDirectories(wfpHome.getParent());
            boolean backedUp = false;
            try {
                if (Files.exists(wfpHome)) {
                    Files.move(wfpHome, backupPath, StandardCopyOption.ATOMIC_MOVE);
                    backedUp = true;
                }
                Files.move(cachePath, wfpHome, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                if (backedUp && !Files.exists(wfpHome))
                    Files.move(backupPath, wfpHome, StandardCopyOption.ATOMIC_MOVE);
                throw e;
            }
            pruneBuiltinSiblings(wfp.toIdentifier(), wfp.getWfpType());
            if (backedUp) {
                try {
                    FileUtils.deleteDirectories(backupPath);
                } catch (IOException e) {
                    Log.w(TAG, "Failed to remove WFP backup: " + backupPath, e);
                }
            }
        } finally {
            if (Files.exists(cachePath))
                FileUtils.deleteDirectories(cachePath);
        }
    }

    public void uninstallWfp(@NonNull String wfpIdentifier) throws IOException, WfpInUseException {
        if (isBuiltinPackage(wfpIdentifier))
            return;
        if (isWfpReferenced(wfpIdentifier))
            throw new WfpInUseException(wfpIdentifier);

        Path wfpHome = getWfpHomeById(wfpIdentifier);
        if (Files.isDirectory(wfpHome))
            FileUtils.deleteDirectories(wfpHome);
    }

    /**
     * 检查包是否被任意容器或快捷方式的配置引用。
     */
    public boolean isWfpReferenced(@NonNull String wfpIdentifier) {
        for (Container container : ContainerManager.getInstance().getContainers()) {
            if (configReferencesWfp(new SettingWrapper(container.getConfig()), wfpIdentifier))
                return true;
        }
        for (Shortcut shortcut : ShortcutManager.getInstance().getShortcuts()) {
            if (configReferencesWfp(new SettingWrapper(shortcut.getConfig()), wfpIdentifier))
                return true;
        }
        return false;
    }

    private static boolean configReferencesWfp(@NonNull SettingWrapper wrapper,
                                               @NonNull String wfpIdentifier) {
        if (wrapper.getContainerWineVersion().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerBox64Version().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDirectXWrapper8_11().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDirectXWrapper12().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverVulkan().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverOpenGL().equals(wfpIdentifier))
            return true;

        // 未显式配置的项按默认值引用
        if (wrapper.getContainerWineVersion().isEmpty() &&
                com.winfusion.feature.launcher.Constants.BUILTIN_WINE_VERSION.equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerBox64Version().isEmpty() &&
                com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION.equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverVulkan().isEmpty() &&
                com.winfusion.feature.launcher.Constants.BUILTIN_MESA_VERSION.equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverOpenGL().isEmpty() &&
                com.winfusion.feature.launcher.Constants.BUILTIN_MESA_VERSION.equals(wfpIdentifier))
            return true;
        return false;
    }

    public static class WfpInUseException extends Exception {

        public WfpInUseException(@NonNull String wfpIdentifier) {
            super("Wfp is in use: " + wfpIdentifier);
        }
    }

    /**
     * 安装默认内置包（wine / box64 / mesa 默认版本），缺失才安装。
     */
    public void installDefaultBuiltinPackages(@Nullable CompressCallback callback) {
        installRequiredBuiltinPackages(Arrays.asList(Constants.DEFAULT_BUILTIN_PACKAGES), callback);
    }

    /**
     * 按需安装内置包：仅补装指定的包中尚未安装的部分。
     *
     * @param ids 需要的包标识（即 info.json 的 name）
     */
    public void installRequiredBuiltinPackages(@NonNull Collection<String> ids) {
        installRequiredBuiltinPackages(ids, null);
    }

    private void installRequiredBuiltinPackages(@NonNull Collection<String> ids,
                                                @Nullable CompressCallback callback) {
        synchronized (this) {
            long completed = 0;
        for (String id : ids) {
            if (id == null)
                continue;
            String path = builtinAssetPathById(id);
            if (path == null || isBuiltinPackageInstalled(path, builtinVersion(path)))
                continue;
                long size = 0;
                try {
                    size = FileUtils.getAssetFileSize(WinfusionApplication.getInstance(), path);
                } catch (IOException e) {
                    Log.e(TAG, "Failed to read builtin package size: " + path, e);
                }
                long base = completed;
                final long packageSize = size;
                final long packageBase = base;
                try {
                    installBuiltinWfp(path, builtinVersion(path),
                            WinfusionApplication.getInstance(),
                            callback == null ? null : (source, dest, totalSize, currentRead) ->
                                    callback.onProgress(source, dest, packageBase + packageSize,
                                            packageBase + Math.min(currentRead, packageSize)));
                } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                    Log.e(TAG, "Failed to install builtin package: " + id, e);
                }
                completed += size;
            }
        }
    }

    /**
     * 安装指定的内置包，无论其是否已安装。
     *
     * @param id 包标识（info.json 的 name）
     */
    public void installBuiltinWfpById(@NonNull String id) throws IOException,
            CompressorException, WfpParser.BadWfpFormatException {
        String path = builtinAssetPathById(id);
        if (path == null)
            throw new IOException("No builtin package: " + id);
        installBuiltinWfp(path, builtinVersion(path), WinfusionApplication.getInstance(), null);
    }

    /**
     * 按容器/快捷方式配置确保其所引用的内置包均已解压（按需、幂等）。
     * 仅解压缺失的包，已解压的跳过；id 取自 info.json 的 name，与资产文件名无关。
     */
    public void ensureBuiltinPackagesForConfig(@NonNull SettingWrapper wrapper) {
        ArrayList<String> ids = new ArrayList<>();
        String wine = wrapper.getContainerWineVersion();
        ids.add(wine.isEmpty() ? com.winfusion.feature.launcher.Constants.BUILTIN_WINE_VERSION : wine);
        String box64 = wrapper.getContainerBox64Version();
        ids.add(box64.isEmpty() ? com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION : box64);
        String dx8_11 = wrapper.getContainerGraphicsDirectXWrapper8_11();
        if (!dx8_11.isEmpty() && !dx8_11.equals("builtin"))
            ids.add(dx8_11);
        String dx12 = wrapper.getContainerGraphicsDirectXWrapper12();
        if (!dx12.isEmpty() && !dx12.equals("builtin"))
            ids.add(dx12);
        String vulkan = wrapper.getContainerGraphicsDriverVulkan();
        ids.add(vulkan.isEmpty() ? com.winfusion.feature.launcher.Constants.BUILTIN_MESA_VERSION : vulkan);
        String opengl = wrapper.getContainerGraphicsDriverOpenGL();
        ids.add(opengl.isEmpty() ? com.winfusion.feature.launcher.Constants.BUILTIN_MESA_VERSION : opengl);
        installRequiredBuiltinPackages(ids);
    }

    /**
     * 默认内置包中尚未安装部分的总体积。
     */
    public long getPendingDefaultBuiltinWfpSize(@NonNull Context context) {
        long total = 0;
        synchronized (this) {
            for (String id : Constants.DEFAULT_BUILTIN_PACKAGES) {
                String path = builtinAssetPathById(id);
                if (path == null || isBuiltinPackageInstalled(path, builtinVersion(path)))
                    continue;
                try {
                    total += FileUtils.getAssetFileSize(context, path);
                } catch (IOException e) {
                    Log.e(TAG, "Failed to read builtin package size: " + path, e);
                }
            }
        }
        return total;
    }

    private boolean isBuiltinPackageInstalled(@NonNull String packageName,
                                              @NonNull String version) {
        ensureBuiltinIndex();
        String id = builtinPathToId != null ? builtinPathToId.get(packageName) : null;
        if (id == null)
            id = identifierOf(packageName);
        Path wfpHome = getWfpHomeById(id);
        if (!Files.isRegularFile(wfpHome.resolve(WfpProfile)))
            return false;
        if (version.equals("1"))
            return true;
        try {
            return version.equals(new String(Files.readAllBytes(wfpHome.resolve(BuiltinVersion)),
                    StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    @NonNull
    private static String builtinVersion(@NonNull String packageName) {
        return "1";
    }

    private static String identifierOf(@NonNull String packageName) {
        String fileName = packageName.substring(packageName.lastIndexOf('/') + 1);
        return fileName.substring(0, fileName.length() - ".wfp".length());
    }

    /**
     * 惰性构建内置包「info.json name ↔ assets 路径」双向索引。
     * 优先从内置清单 {@link Constants#BuiltinWfpManifest} 加载（清单内保存了每个包
     * info.json 的真实内容，无需解压）；仅当某包不在清单中时才回退读取包内 info.json。
     */
    private static void ensureBuiltinIndex() {
        if (builtinIdToPath != null)
            return;
        synchronized (ContentManager.class) {
            if (builtinIdToPath != null)
                return;
            Map<String, String> idToPath = new HashMap<>();
            Map<String, String> pathToId = new HashMap<>();
            Map<String, Wfp> profileByPath = new HashMap<>();
            Map<String, JsonObject> manifest = loadBuiltinManifest();
            for (String packageName : BuiltinWfpPackages) {
                Wfp wfp = null;
                JsonObject info = manifest == null ? null : manifest.get(packageName);
                if (info != null)
                    wfp = WfpParser.parse(info);
                if (wfp == null)
                    wfp = readBuiltinProfile(packageName);
                if (wfp == null || wfp.getName() == null)
                    continue;
                idToPath.put(wfp.getName(), packageName);
                pathToId.put(packageName, wfp.getName());
                profileByPath.put(packageName, wfp);
            }
            builtinIdToPath = idToPath;
            builtinPathToId = pathToId;
            builtinWfpByPath = profileByPath;
        }
    }

    /**
     * 读取内置 WFP 包清单：assets 路径 → 该包 info.json 内容。
     * 清单与包一并打包发布，新增/更换包时需同步更新。
     */
    @Nullable
    private static Map<String, JsonObject> loadBuiltinManifest() {
        try (InputStream stream = WinfusionApplication.getInstance().getAssets()
                .open(BuiltinWfpManifest);
             InputStreamReader reader = new InputStreamReader(stream)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, JsonObject> map = new HashMap<>();
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if (entry.getValue().isJsonObject())
                    map.put(entry.getKey(), entry.getValue().getAsJsonObject());
            }
            return map;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to load builtin WFP manifest.", e);
            return null;
        }
    }

    /**
     * 查找内置包标识对应的 assets 路径。
     *
     * @param id 包标识（info.json 的 name）
     * @return assets 路径；未找到返回 null
     */
    @Nullable
    private static String builtinAssetPathById(@NonNull String id) {
        ensureBuiltinIndex();
        if (id == null)
            return null;
        return builtinIdToPath == null ? null : builtinIdToPath.get(id);
    }

    /**
     * 是否为内置包：以安装来源标记 .builtin-version 判定，与 info.json 的 name 无关，
     * 因此即使用户自定义/伪造的 name（如 dxvk-gplasync-114514）也能正确识别且不可卸载。
     */
    public boolean isBuiltinPackage(@Nullable String id) {
        if (id == null)
            return false;
        return Files.isRegularFile(getWfpHomeById(id).resolve(BuiltinVersion));
    }

    /**
     * 切换内置版本后清理同类型的旧版本：删除 contents/wfp 下、同 WfpType、且未被任何
     * 容器/快捷方式引用的其他内置包文件夹，仅保留 selectedId。box64/wine 等同适用，
     * 但绝不删除仍被其他配置引用的版本（避免破坏别的容器）。
     */
    public void pruneBuiltinSiblings(@Nullable String selectedId, @NonNull WfpType type) {
        if (selectedId == null)
            return;
        Path wfpDir = getWfpDir();
        if (!Files.isDirectory(wfpDir))
            return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(wfpDir)) {
            for (Path child : stream) {
                if (!Files.isDirectory(child))
                    continue;
                String id = child.getFileName().toString();
                if (id.equals(selectedId))
                    continue;
                if (!isBuiltinPackage(id))
                    continue;
                if (isWfpReferenced(id))
                    continue;
                try {
                    Wfp wfp = WfpParser.parse(child.resolve(WfpProfile));
                    if (wfp.getWfpType() != type)
                        continue;
                } catch (IOException | WfpParser.BadWfpFormatException e) {
                    continue;
                }
                try {
                    FileUtils.deleteDirectories(child);
                } catch (IOException e) {
                    Log.w(TAG, "Failed to prune builtin sibling: " + child, e);
                }
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to list wfp dir for pruning.", e);
        }
    }

    /**
     * 检查包是否可以安装：同名包已安装则拒绝。
     */
    public boolean checkWfpUnique(@NonNull Wfp wfp) {
        return !Files.isRegularFile(getWfpHomeById(wfp.toIdentifier()).resolve(WfpProfile));
    }

    public void clearInstallCache() {
        try {
            Path path = contentsPath.resolve(Cache);
            FileUtils.deleteDirectories(path);
            Files.createDirectories(path);
        } catch (IOException e) {
            Log.d(TAG, "Failed to clear install cache: " + e.getMessage());
        }
    }

    @NonNull
    private Path getWfpDir() {
        return contentsPath.resolve(Wfp);
    }

    @NonNull
    private Path getWfpHomeById(@NonNull String id) {
        return getWfpDir().resolve(id);
    }

    private void createContentDirs() {
        for (String dir : contentDirs) {
            Path path = contentsPath.resolve(dir);
            if (!Files.isDirectory(path)) {
                try {
                    if (Files.exists(path))
                        Files.delete(path);
                    Files.createDirectories(path);
                } catch (IOException e) {
                    Log.d(TAG, "Failed to create content dirs.", e);
                }
            }
        }
        if (cacheCleaned.compareAndSet(false, true))
            cleanupStaleCache();
    }

    /**
     * 清理安装过程中残留的临时目录（如解压中断留下的 contents/cache/install-*）。
     * 仅在启动时、安装并发尚未大规模发起前调用一次。
     */
    private void cleanupStaleCache() {
        Path cacheDir = contentsPath.resolve(Cache);
        if (!Files.isDirectory(cacheDir))
            return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir)) {
            for (Path child : stream) {
                try {
                    FileUtils.deleteDirectories(child);
                } catch (IOException e) {
                    Log.w(TAG, "Failed to clean stale cache: " + child, e);
                }
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to list cache dir.", e);
        }
    }

    private void installBuiltinSoundfont() {
        Path target = contentsPath.resolve(Soundfont).resolve(BuiltinSoundfont);
        if (Files.isRegularFile(target))
            return;

        Path temporary = target.resolveSibling(BuiltinSoundfont + ".tmp");
        try {
            Files.deleteIfExists(temporary);
            FileUtils.copyFileFromAssets(WinfusionApplication.getInstance(),
                    BuiltinSoundfontAsset, temporary);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
            }
            Log.e(TAG, "Failed to install builtin SoundFont.", e);
        }
    }

    private void generateSoundfontModels(@NonNull List<BaseContentModel> list) {
        Path soundfontDir = contentsPath.resolve(Soundfont);

        try (DirectoryStream<Path> paths = Files.newDirectoryStream(soundfontDir)) {
            for (Path path : paths) {
                if (!Files.isRegularFile(path) || (!path.getFileName().toString().endsWith(".sf3") &&
                        !path.getFileName().toString().endsWith(".sf2")))
                    continue;

                SoundfontModel soundfontModel = buildSoundfontModelFromFile(path);
                if (soundfontModel == null)
                    continue;

                list.add(soundfontModel);
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read soundfont dir.");
        }
    }

    @Nullable
    private SoundfontModel buildSoundfontModelFromFile(@NonNull Path filePath) {
        SoundFontParser parser = new SoundFontParser();

        try (FileInputStream stream = new FileInputStream(filePath.toFile())) {
            parser.load(stream);
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            return null;
        }

        SoundFontInfo info = parser.getInfo();
        if (info == null)
            return null;

        String fileName = filePath.getFileName().toString();
        SoundfontModel model = new SoundfontModel(fileName, info);
        model.setTitle(fileName);
        model.setBuiltin(fileName.equals(BuiltinSoundfont));

        return model;
    }

    private void generateWfpModels(@NonNull List<BaseContentModel> list) {
        generateInstalledWfpModels(list);
        addBuiltinWfpCandidates(list);
    }

    private void generateInstalledWfpModels(@NonNull List<BaseContentModel> list) {
        Path wfpDir = getWfpDir();

        try (DirectoryStream<Path> paths = Files.newDirectoryStream(wfpDir)) {
            for (Path path : paths) {
                if (!Files.isDirectory(path))
                    continue;

                Path profile = path.resolve(WfpProfile);
                if (!Files.isRegularFile(profile))
                    continue;

                BaseContentModel model = generateWfpModelFromFile(profile);
                if (model == null)
                    continue;

                list.add(model);
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read wfp dir.");
        }
    }

    /**
     * 把未安装的内置包作为可安装候选加入列表。
     */
    private void addBuiltinWfpCandidates(@NonNull List<BaseContentModel> list) {
        ensureBuiltinIndex();
        for (String packageName : BuiltinWfpPackages) {
            String id = builtinPathToId != null ? builtinPathToId.get(packageName) : null;
            if (id == null)
                id = identifierOf(packageName);
            boolean installed = false;
            for (BaseContentModel model : list) {
                if (model instanceof WfpModel wfpModel) {
                    String existingId = wfpModel.getWfp().toIdentifier();
                    if (existingId != null && existingId.equals(id)) {
                        installed = true;
                        break;
                    }
                }
            }
            if (installed)
                continue;

            Wfp wfp = readBuiltinProfile(packageName);
            if (wfp == null)
                continue;

            WfpModel model = new WfpModel(wfp);
            model.setTitle(wfp.getName());
            model.setBuiltin(true);
            model.setInstalled(true);
            list.add(model);
        }
    }

    /**
     * 读取内置压缩包内的 info.json，不展开包内容。
     * 索引构建后直接命中缓存，避免重复解压。
     */
    @Nullable
    private static Wfp readBuiltinProfile(@NonNull String packageName) {
        Map<String, Wfp> cache = builtinWfpByPath;
        if (cache != null) {
            Wfp cached = cache.get(packageName);
            if (cached != null)
                return cached;
        }

        Context context = WinfusionApplication.getInstance();
        ArchiveType type;
        try (InputStream inputStream = context.getAssets().open(packageName)) {
            type = ArchiveTypeDetector.detect(inputStream);
            if (type == null)
                return null;
        } catch (IOException e) {
            return null;
        }

        try (InputStream inputStream = context.getAssets().open(packageName);
             InputStream profileStream = TarCompressor.extractFile(type, inputStream,
                     Paths.get(WfpProfile))) {
            return WfpParser.parse(profileStream);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            return null;
        }
    }

    @Nullable
    private BaseContentModel generateWfpModelFromFile(@NonNull Path profile) {
        com.winfusion.core.wfp.Wfp wfp;

        try {
            wfp = WfpParser.parse(profile);
        } catch (IOException | WfpParser.BadWfpFormatException e) {
            Log.d(TAG, "Failed to load wfp profile: " + e.getMessage());
            return null;
        }

        WfpModel model = new WfpModel(wfp);
        model.setTitle(wfp.getName());
        String id = wfp.toIdentifier();
        if (id != null && isBuiltinPackage(id))
            model.setBuiltin(true);

        return model;
    }

    public static class SoundfontInstaller implements Installable {

        private final SoundFontInfo info;
        private final Uri source;
        private final Path path;

        public SoundfontInstaller(@NonNull SoundFontInfo info, @NonNull Uri source, @NonNull Path path) {
            this.info = info;
            this.source = source;
            this.path = path;
        }

        @Override
        public void install() throws InstallFailedException {
            try {
                UriUtils.copyFileFromUri(WinfusionApplication.getInstance(), source, path);
            } catch (IOException e) {
                throw new InstallFailedException(e);
            }
        }

        @NonNull
        public SoundFontInfo getInfo() {
            return info;
        }
    }

    public static class WfpInstaller implements Installable {

        private final com.winfusion.core.wfp.Wfp wfp;
        private final Path contentsPath;

        public WfpInstaller(@NonNull Wfp wfp, @NonNull Path contentsPath) {
            this.wfp = wfp;
            this.contentsPath = contentsPath;
        }

        @Override
        public void install() throws InstallFailedException {
            try {
                Path target = contentsPath.resolve(Wfp).resolve(wfp.toIdentifier());
                Files.move(Paths.get(wfp.getWfpHome()), target);
            } catch (IOException e) {
                throw new InstallFailedException(e);
            }
        }

        @NonNull
        public Wfp getWfp() {
            return wfp;
        }
    }

    public static class WfpAlreadyExistsException extends Exception {

        public WfpAlreadyExistsException(@NonNull Wfp wfp) {
            super("Wfp already exists: " + wfp.toIdentifier());
        }
    }
}
