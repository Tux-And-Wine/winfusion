package com.winfusion.feature.manager;

import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;
import static com.winfusion.feature.manager.Constants.BuiltinSoundfontAsset;
import static com.winfusion.feature.manager.Constants.Cache;
import static com.winfusion.feature.manager.Constants.Contents;
import static com.winfusion.feature.manager.Constants.Soundfont;
import static com.winfusion.feature.manager.Constants.Wfp;
import static com.winfusion.feature.manager.Constants.WfpProfile;
import static com.winfusion.feature.manager.Constants.contentDirs;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.ArchiveTypeDetector;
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
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.StreamUtils;
import com.winfusion.utils.UriUtils;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ContentManager {

    private static final String TAG = "ContentsManager";

    /**
     * 入库归档的固定文件名。
     * <p>
     * 后续解压用 {@link #findWfpFile} 按 {@code *.wfp} 查找归档，清理载荷时也只保留
     * {@code info.json} 与 {@code *.wfp}。导入/下载时的临时文件名（本地导入的原始名、
     * 远程下载的 {@code remote-<uuid>}）都不可靠，统一改成固定名字，避免包入库后
     * 找不到归档。
     * </p>
     */
    private static final String ARCHIVE_FILE_NAME = "package.wfp";

    private static ContentManager instance;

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

    /**
     * 确保内置音色库已解压到 {@code contents/soundfont}。
     * <p>
     * 音色库目录不存在时一并建好；文件已经在就只做一次 stat。
     * 设置页默认选中的就是它，所以启动配置音色库之前要先保证它在。
     * </p>
     */
    public void ensureBuiltinSoundfont() {
        createContentDirs();
        installBuiltinSoundfont();
    }

    /**
     * 已安装的音色库文件名，按名字升序。
     * <p>
     * 只列 .sf2，且<b>不解析文件内容</b> —— 设置页只是要一份可勾选的清单，
     * 没必要为它把 100 MB 级的音色库读一遍。.sf3 也不列：rootfs 里的 fluidsynth
     * 没有 libsndfile，加载不了。
     * </p>
     *
     * @return 音色库文件名列表，可能为空
     */
    @NonNull
    public List<String> listSoundfontNames() {
        ensureBuiltinSoundfont();

        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(contentsPath.resolve(Soundfont))) {
            for (Path path : paths) {
                String fileName = path.getFileName().toString();
                if (Files.isRegularFile(path) && fileName.toLowerCase(Locale.ROOT).endsWith(".sf2"))
                    names.add(fileName);
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read soundfont dir.");
        }

        Collections.sort(names);
        return names;
    }

    @Nullable
    public SoundfontInstaller installSoundfont(@NonNull Uri source) {
        // 解析流走 BufferedInputStream：SoundFontParser 会成块地跳过 sdta 等大块，
        // 对一个一次性、逐字节读的 content 流来说那会慢到不可接受。
        try (InputStream stream = WinfusionApplication.getInstance().getContentResolver().openInputStream(source)) {
            if (stream == null) {
                Log.w(TAG, "Cannot open the SoundFont: " + source);
                return null;
            }

            SoundFontParser parser = new SoundFontParser();
            parser.load(new BufferedInputStream(stream, 64 * 1024));

            SoundFontInfo info = parser.getInfo();
            if (info == null) {
                Log.w(TAG, "No SoundFont info chunk found in: " + source);
                return null;
            }

            String fileName = UriUtils.getFileNameFromUri(WinfusionApplication.getInstance(), source);
            if (fileName == null) {
                Log.w(TAG, "Cannot resolve the file name of: " + source);
                return null;
            }
            Path path = contentsPath.resolve(Soundfont).resolve(fileName);

            return new SoundfontInstaller(info, source, path);
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            // 调用方只会把这个 null 显示成「文件格式无效」，所以至少在这里留下是哪一步失败的记录
            Log.w(TAG, "Failed to parse the SoundFont " + source + ": " + e);
            return null;
        } catch (RuntimeException e) {
            Log.w(TAG, "Unexpected failure while parsing the SoundFont " + source, e);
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

    /**
     * 把某个音色库从所有容器的「加载的音色库」列表里摘掉。
     * <p>
     * 在音色库刚被删除时调用：文件都不在了，列表里还留着那个名字，设置页就会显示一个
     * 根本加载不出来的项（{@code AudioSession} 会跳过它并记一条 WARN）。摘空了的
     * 容器回落到内置音色库（见 {@code SettingWrapper#setContainerAudioMIDISoundFonts}）。
     * </p>
     *
     * @param fileName 刚被删掉的音色库文件名
     */
    public void removeSoundfontFromLoadLists(@NonNull String fileName) {
        for (Container container : ContainerManager.getInstance().getContainers()) {
            try {
                Config config = container.getConfig();
                SettingWrapper wrapper = new SettingWrapper(config);
                List<String> names = wrapper.getContainerAudioMIDISoundFonts();
                if (!names.remove(fileName))
                    continue;
                wrapper.setContainerAudioMIDISoundFonts(names);
                container.saveConfig();
            } catch (RuntimeException e) {
                // 某个容器的配置读不出来不该让「删音色库」这件事本身失败
                Log.w(TAG, "Failed to update the soundfont list of a container: " + e);
            }
        }
    }

    /**
     * 校验并暂存一个 wfp 压缩包，返回待确认安装的实例。
     * 压缩包先拷贝到缓存目录，安装确认时再拷贝到目标位置。
     * 安装时只保存压缩包本身与提取的 info.json，不展开包内容。
     */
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
        // 缓存文件名固定：入库时会统一改名为 <name>.wfp（见 WfpInstaller#install），
        // 源文件名既不参与识别，也不该被 content provider 的显示名带进路径。
        Path cachedFile = cachePath.resolve(ARCHIVE_FILE_NAME);
        try (InputStream inputStream = WinfusionApplication.getInstance().getContentResolver()
                .openInputStream(source)) {
            if (inputStream == null)
                throw new IOException("Failed to open source file.");
            Files.copy(inputStream, cachedFile);
        }

        return new WfpInstaller(wfp, contentsPath, type, cachedFile);
    }

    /**
     * 下载远程内容包并暂存，返回待确认安装的实例。
     * 压缩包保留在缓存目录，安装确认时拷贝到目标位置。
     *
     * @param content  远程内容信息
     * @param callback 下载进度回调
     * @param cancellation 下载取消信号，可为 null
     */
    @NonNull
    public WfpInstaller installRemoteContent(@NonNull RemoteContent content,
                                             @Nullable Downloader.OnProgressListener callback,
                                             @Nullable Downloader.Cancellation cancellation)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException,
            WfpAlreadyExistsException {

        Path downloadPath = contentsPath.resolve(Cache)
                .resolve("remote-" + UUID.randomUUID());
        try {
            boolean downloaded = Downloader.downloadFile(content.getRemoteUrl(), downloadPath,
                    callback, cancellation);
            if (!downloaded)
                throw new IOException("Failed to download: " + content.getRemoteUrl());
            if (cancellation != null && cancellation.isCancelled())
                throw new IOException("Download cancelled.");

            ArchiveType type = ArchiveTypeDetector.detect(downloadPath);
            if (type == null)
                throw new CompressorException("Unknown archive type.");
            return installFromArchive(type, downloadPath);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException
                 | WfpAlreadyExistsException | RuntimeException e) {
            // 下载完成，但识别归档、解析 info.json 或查重失败时，坏包不能留在缓存里。
            // 下载本身失败/取消时 Downloader 已经删过一遍，这里统一兜底。
            try {
                Files.deleteIfExists(downloadPath);
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    /**
     * 从压缩包文件校验，返回待确认安装的实例。
     * 压缩包保留在原始位置，安装确认时拷贝到目标位置。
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

        return new WfpInstaller(wfp, contentsPath, type, source);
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

    public void uninstallWfp(@NonNull Wfp wfp) throws IOException, WfpInUseException {
        String wfpIdentifier = wfp.toIdentifier();
        if (isWfpReferenced(wfpIdentifier))
            throw new WfpInUseException(wfpIdentifier);

        FileUtils.deletePath(getWfpProductsDir(wfp.getWfpType(), wfpIdentifier));
        FileUtils.deletePath(getWfpSourceDir(wfp.getWfpType(), wfpIdentifier));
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
        if (wrapper.getContainerFexVersion().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerBox64EcVersion().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerWowBox64Version().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDirectXWrapper8_11().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDirectXWrapper12().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverVulkan().equals(wfpIdentifier))
            return true;
        if (wrapper.getContainerGraphicsDriverOpenGL().equals(wfpIdentifier))
            return true;
        return false;
    }

    public static class WfpInUseException extends Exception {

        public WfpInUseException(@NonNull String wfpIdentifier) {
            super("Wfp is in use: " + wfpIdentifier);
        }
    }

    /**
     * 检查包是否可以安装：同名包已安装则拒绝。
     */
    public boolean checkWfpUnique(@NonNull Wfp wfp) {
        if (Files.isRegularFile(
                getWfpSourceDir(wfp.getWfpType(), wfp.toIdentifier()).resolve(WfpProfile)))
            return false;
        // wine 的产物目录与内置 wine 共用，重名会覆盖内置版本，卸载还会把它删掉
        return wfp.getWfpType() != WfpType.Wine
                || !Files.exists(getWfpProductsDir(WfpType.Wine, wfp.toIdentifier()));
    }

    /**
     * 清空安装缓存目录（安装完成或取消后调用）。
     * <p>
     * 这个方法由安装确认/取消的回调触发，跑在<b>主线程</b>上，所以它必须保证不抛任何异常：
     * 用 {@link FileUtils#deletePath} 而不是 {@code deleteDirectories}，因为后者要求目标
     * 必须真的是个目录，否则抛 {@link IllegalArgumentException}——而
     * {@code contents/cache} 既可能根本还没建出来（{@code contentDirs} 里没有它，只有
     * 装过 WFP / 远程包之后才会存在），也可能里面残留普通文件（中断的 remote 下载直接在
     * 缓存目录下生成文件）。两种情况都会让这里变成「导入完成的一瞬间闪退」。
     * </p>
     */
    public void clearInstallCache() {
        try {
            Path path = contentsPath.resolve(Cache);
            FileUtils.deletePath(path);
            Files.createDirectories(path);
        } catch (IOException | RuntimeException e) {
            Log.d(TAG, "Failed to clear install cache: " + e.getMessage());
        }
    }

    @NonNull
    private Path getWfpDir() {
        return contentsPath.resolve(Wfp);
    }

    /**
     * wfp 包目录（压缩包与 info.json）。所有类型都在这里，包括 wine。
     */
    @NonNull
    private Path getWfpSourceDir(@NonNull WfpType type, @NonNull String id) {
        return getWfpDir().resolve(type.getId()).resolve(id);
    }

    /**
     * wfp 解压产物的存放位置，即启动链真正读取的地方。
     * wine 必须落在 {@code rootfs/opt/wine/<id>}（{@code BuiltinManager#getWineVersionDir}），
     * 其余类型就解在包目录里。
     */
    @NonNull
    private Path getWfpProductsDir(@NonNull WfpType type, @NonNull String id) {
        if (type == WfpType.Wine)
            return Rootfs.INSTANCE.getRootfsDir().resolve("opt/wine").resolve(id);
        return getWfpSourceDir(type, id);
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
     * <p>
     * 逐个删除时用 {@link FileUtils#deletePath}：缓存目录下除了临时目录，还可能躺着
     * 一个普通文件（中断的 remote 下载），而 {@code deleteDirectories} 遇到非目录会抛
     * {@link IllegalArgumentException}，只 catch IOException 是拦不住的。
     * </p>
     */
    private void cleanupStaleCache() {
        Path cacheDir = contentsPath.resolve(Cache);
        if (!Files.isDirectory(cacheDir))
            return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir)) {
            for (Path child : stream) {
                try {
                    FileUtils.deletePath(child);
                } catch (IOException | RuntimeException e) {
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
            parser.load(new BufferedInputStream(stream, 64 * 1024));
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            Log.w(TAG, "Skipping unreadable soundfont: " + filePath + ": " + e);
            return null;
        } catch (RuntimeException e) {
            // 单个文件解析崩掉不能连累整张列表（这个方法在刷新列表时逐个文件调用），
            // 否则一个坏文件会让新品（比如刚导入的那个）永远不出现。
            Log.w(TAG, "Skipping soundfont that failed to parse: " + filePath, e);
            return null;
        }

        SoundFontInfo info = parser.getInfo();
        if (info == null) {
            Log.w(TAG, "Skipping soundfont without info chunk: " + filePath);
            return null;
        }

        String fileName = filePath.getFileName().toString();
        SoundfontModel model = new SoundfontModel(fileName, info);
        model.setTitle(fileName);
        model.setBuiltin(fileName.equals(BuiltinSoundfont));

        return model;
    }

    private void generateWfpModels(@NonNull List<BaseContentModel> list) {
        generateInstalledWfpModels(list);
    }

    /**
     * 解压指定 wfp 的产物到其包目录（与 .wfp 压缩包、info.json 平级）。
     * 解压前先清理该目录下已存在的旧产物。
     *
     * @param id   wfp 包标识（info.json 的 name）
     * @param type wfp 包类型
     */
    public void extractWfp(@NonNull String id, @NonNull WfpType type)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        ensureArchiveFileName(getWfpSourceDir(type, id));
        Path wfpFile = findWfpFile(getWfpSourceDir(type, id));
        if (wfpFile == null)
            throw new IOException("Wfp archive is not found: " + id);

        Path productsDir = getWfpProductsDir(type, id);
        clearWfpProducts(productsDir);
        try (InputStream inputStream = Files.newInputStream(wfpFile)) {
            ArchiveType archiveType = ArchiveTypeDetector.detect(wfpFile);
            if (archiveType == null)
                throw new CompressorException("Unknown archive type.");
            TarCompressor.extract(archiveType, inputStream, productsDir, null);
        }
    }

    /**
     * 解压指定 wfp 的产物到目标目录（如 wine prefix 的 windows 目录）。
     * 解压后删除混入目标目录的 info.json。
     *
     * @param id       wfp 包标识（info.json 的 name）
     * @param type     wfp 包类型
     * @param targetDir 解压目标目录
     */
    public void extractWfpTo(@NonNull String id, @NonNull WfpType type,
                             @NonNull Path targetDir)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {
        ensureArchiveFileName(getWfpSourceDir(type, id));
        Path wfpFile = findWfpFile(getWfpSourceDir(type, id));
        if (wfpFile == null)
            throw new IOException("Wfp archive is not found: " + id);

        try (InputStream inputStream = Files.newInputStream(wfpFile)) {
            ArchiveType archiveType = ArchiveTypeDetector.detect(wfpFile);
            if (archiveType == null)
                throw new CompressorException("Unknown archive type.");
            TarCompressor.extract(archiveType, inputStream, targetDir, null);
        }
        Files.deleteIfExists(targetDir.resolve(WfpProfile));
    }

    /**
     * 获取已解压产物的 wfp 包目录；产物未解压或包不存在时返回 null。
     *
     * @param id   wfp 包标识（info.json 的 name）
     * @param type wfp 包类型
     */
    @Nullable
    public Path getWfpDirIfExtracted(@NonNull String id, @NonNull WfpType type) {
        Path sourceDir = getWfpSourceDir(type, id);
        Path productsDir = getWfpProductsDir(type, id);
        if (!Files.isRegularFile(sourceDir.resolve(WfpProfile))
                || !Files.isDirectory(productsDir))
            return null;
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(productsDir)) {
            for (Path path : paths) {
                String name = path.getFileName().toString();
                // 包目录与产物目录重合时，压缩包和 info.json 只是包本身
                if (!productsDir.equals(sourceDir)
                        || (!name.equals(WfpProfile) && !name.endsWith(".wfp")))
                    return productsDir;
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    /**
     * 读取 wfp 包的元数据（info.json），包不存在或格式错误时返回 null。
     *
     * @param id   wfp 包标识（info.json 的 name）
     * @param type wfp 包类型
     */
    @Nullable
    public Wfp loadWfp(@NonNull String id, @NonNull WfpType type) {
        Path profile = getWfpSourceDir(type, id).resolve(WfpProfile);
        if (!Files.isRegularFile(profile))
            return null;
        try {
            return WfpParser.parse(profile);
        } catch (IOException | WfpParser.BadWfpFormatException e) {
            return null;
        }
    }

    /**
     * 清理同 type 的闲置 wfp 产物。
     * 保留：当前选中的包、仍被其他容器/快捷方式引用的包。
     * 被清理的包仅删除解压产物，.wfp 压缩包与 info.json 保留。
     *
     * @param selectedId 当前选中的 wfp 标识
     * @param type       wfp 包类型
     * @param replacedId 本次切换前选中的 wfp 标识（已切走，视为不再引用）
     */
    public void pruneWfpProducts(@NonNull String selectedId, @NonNull WfpType type,
                                 @Nullable String replacedId) {
        Path typeDir = getWfpDir().resolve(type.getId());
        if (!Files.isDirectory(typeDir))
            return;
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(typeDir)) {
            for (Path path : paths) {
                if (!Files.isDirectory(path))
                    continue;
                String id = path.getFileName().toString();
                if (id.equals(selectedId))
                    continue;
                if (Objects.equals(id, replacedId))
                    continue;
                if (isWfpReferenced(id))
                    continue;
                clearWfpProducts(getWfpProductsDir(type, id));
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to prune wfp products.", e);
        }
    }

    /**
     * 删除包目录下的解压产物，保留 .wfp 压缩包与 info.json。
     */
    private static void clearWfpProducts(@NonNull Path home) throws IOException {
        // wine 的产物目录首次切换时还不存在
        if (!Files.isDirectory(home))
            return;
        // 先给旧版本入库的归档改名：清理逻辑只保留 *.wfp，否则旧归档会被当成载荷删掉
        ensureArchiveFileName(home);
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(home)) {
            for (Path path : paths) {
                String name = path.getFileName().toString();
                if (name.equals(WfpProfile) || name.endsWith(".wfp"))
                    continue;
                if (Files.isDirectory(path))
                    FileUtils.deleteDirectories(path);
                else
                    Files.deleteIfExists(path);
            }
        }
    }

    /**
     * 把旧版本入库的归档改名成固定的 {@link #ARCHIVE_FILE_NAME}。
     * <p>
     * 旧代码按导入/下载时的文件名保存归档：本地导入可能留下 {@code *.tar.xz} 之类的名字，
     * 远程安装则留下不带后缀的 {@code remote-<uuid>}。这些文件既不会被
     * {@link #findWfpFile} 找到，也会在清理载荷时被当成产物删掉。这里在解压或清理前
     * 就地改名，让升级前已经导入的包继续可用。
     * </p>
     * <p>
     * 只认导入入口可能产生的名字，并再用归档探测确认一次，避免把载荷里的普通文件
     * 改名成归档。已经有 {@code *.wfp} 时什么都不做。
     * </p>
     *
     * @param home 包目录（或包目录与产物目录重合的产品目录）
     */
    private static void ensureArchiveFileName(@NonNull Path home) {
        try {
            if (!Files.isDirectory(home) || findWfpFile(home) != null)
                return;
            try (DirectoryStream<Path> paths = Files.newDirectoryStream(home)) {
                for (Path path : paths) {
                    if (!Files.isRegularFile(path))
                        continue;
                    String name = path.getFileName().toString();
                    if (name.equals(WfpProfile) || !looksLikeArchiveName(name))
                        continue;
                    if (ArchiveTypeDetector.detect(path) == null)
                        continue;
                    Files.move(path, home.resolve(ARCHIVE_FILE_NAME),
                            StandardCopyOption.REPLACE_EXISTING);
                    Log.i(TAG, "Renamed legacy wfp archive: " + name);
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            // 改名只是兼容旧数据，失败时让后续流程按「归档不存在」报错即可
            Log.d(TAG, "Failed to normalize wfp archive name.", e);
        }
    }

    /**
     * 文件名是否像导入入口可能保存下来的归档名。
     * <p>
     * {@code remote-} 是远程下载的临时名；其余是导入入口放行的后缀。大小写不敏感，
     * 因为导入时按小写判断后缀，但保存的是原始文件名。
     * </p>
     */
    private static boolean looksLikeArchiveName(@NonNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".wfp")
                || lower.endsWith(".tar.xz")
                || lower.endsWith(".tar.zst")
                || lower.endsWith(".tar.gz")
                || lower.startsWith("remote-");
    }

    @Nullable
    private static Path findWfpFile(@NonNull Path home) throws IOException {
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(home)) {
            for (Path path : paths) {
                if (Files.isRegularFile(path) && path.getFileName().toString().endsWith(".wfp"))
                    return path;
            }
        }
        return null;
    }

    private void generateInstalledWfpModels(@NonNull List<BaseContentModel> list) {
        Path wfpDir = getWfpDir();

        try (DirectoryStream<Path> types = Files.newDirectoryStream(wfpDir)) {
            for (Path typeDir : types) {
                if (!Files.isDirectory(typeDir))
                    continue;
                try (DirectoryStream<Path> paths = Files.newDirectoryStream(typeDir)) {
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
                }
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read wfp dir.");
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

        /**
         * 安装后的文件名，即它在 {@code contents/soundfont} 下的名字。
         * <p>
         * 同时就是 {@code SettingKeys.ContainerAudioMIDISoundFont} 里存的值，
         * 所以导入完成后可以直接拿它把这个音色库选中。
         * </p>
         */
        @NonNull
        public String getFileName() {
            return path.getFileName().toString();
        }
    }

    public static class WfpInstaller implements Installable {

        private final com.winfusion.core.wfp.Wfp wfp;
        private final Path contentsPath;
        private final ArchiveType type;
        private final Path source;

        public WfpInstaller(@NonNull Wfp wfp, @NonNull Path contentsPath,
                            @NonNull ArchiveType type, @NonNull Path source) {
            this.wfp = wfp;
            this.contentsPath = contentsPath;
            this.type = type;
            this.source = source;
        }

        @Override
        public void install() throws InstallFailedException {
            try {
                Path target = contentsPath.resolve(Wfp)
                        .resolve(wfp.getWfpType().getId()).resolve(wfp.toIdentifier());
                Files.createDirectories(target);
                Files.copy(source, target.resolve(ARCHIVE_FILE_NAME),
                        StandardCopyOption.REPLACE_EXISTING);
                try (InputStream inputStream = TarCompressor.extractFile(type, source,
                        Paths.get(WfpProfile));
                     OutputStream outputStream = Files.newOutputStream(
                             target.resolve(WfpProfile))) {
                    StreamUtils.copyStream(inputStream, outputStream);
                }
            } catch (IOException | CompressorException e) {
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
