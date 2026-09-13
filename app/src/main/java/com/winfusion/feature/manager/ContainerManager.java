package com.winfusion.feature.manager;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.JsonConfig;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.SystemUtils;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * 容器管理器类，用于提供容器的管理功能，是静态单例的。
 */
public final class ContainerManager {

    public static final String CONTAINER_BASENAME = "tux";
    public static final String DATA_FORMAT = "yyyy-MM-dd HH:mm:ss";
    private static final String TAG = "ContainerManager";
    private static ContainerManager INSTANCE;

    private final HashMap<String, Container> containerMap = new HashMap<>();
    private final Path containersDir;

    private ContainerManager() {
        containersDir = Rootfs.INSTANCE.getContainersDir();
        try {
            FileUtils.checkDirectory(containersDir);
        } catch (IOException e) {
            Log.e(TAG, "Failed to create containers dir.", e);
        }
    }

    /**
     * 获取 {@link ContainerManager} 的实例。
     *
     * @return 实例
     */
    public static ContainerManager getInstance() {
        if (INSTANCE == null)
            INSTANCE = new ContainerManager();
        return INSTANCE;
    }

    /**
     * 刷新缓存的容器对象。
     */
    public void refreshContainers() {
        containerMap.clear();
        try {
            FileUtils.checkDirectory(containersDir);
            FileUtils.listPaths(containersDir, path -> {
                if (!Files.isDirectory(path))
                    return;
                Container container = buildContainerByHome(path);
                if (container == null)
                    return;
                containerMap.put(container.getUUID(), container);
                checkContainerDirs(container);
            });
        } catch (IOException e) {
            Log.e(TAG, "Failed to refresh containers", e);
        }
    }

    /**
     * 获取 UUID 对应的容器对象。
     * 使用该方法前请至少执行一次 {@link #refreshContainers()} 来创建对象缓存。
     *
     * @param uuid 唯一标识符
     * @return 如果存在对应的唯一标识符，则返回对应的容器对象，否则返回 null
     */
    @Nullable
    public Container getContainerByUUID(@NonNull String uuid) {
        return containerMap.get(uuid);
    }

    /**
     * 获取全部的容器对象的集合。
     * 使用该方法前请至少执行一次 {@link #refreshContainers()} 来创建对象缓存。
     *
     * @return 容器集合，按创建顺序（目录名）排列
     */
    @NonNull
    public Collection<Container> getContainers() {
        ArrayList<Container> list = new ArrayList<>(containerMap.values());
        list.sort(Comparator.comparing(container -> container.getHomeDir().getFileName().toString()));
        return list;
    }

    /**
     * 清空容器缓存。
     * <p>
     * 清空两处内容并保留目录本身：容器 home 下的 {@code .cache}
     * （壁纸 BMP、着色器缓存等）与 App 的全局缓存目录。这些文件都会在
     * 后续运行中自动重建，不影响用户配置。
     * </p>
     *
     * @param context   上下文，用于获取 App 全局缓存目录
     * @param container 容器对象
     * @return 清理成功返回 true，失败返回 false
     */
    public boolean clearCache(@NonNull Context context, @NonNull Container container) {
        try {
            FileUtils.clearDirectory(container.getCacheDir());
            FileUtils.clearDirectory(context.getCacheDir().toPath());
            return true;
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Failed to clear cache.", e);
            return false;
        }
    }

    /**
     * 删除一个容器。
     *
     * @param container 容器对象
     */
    public void deleteContainer(@NonNull Container container) {
        Path home = container.getHomeDir();
        if (!Files.isDirectory(home))
            return;
        try {
            FileUtils.deleteDirectories(home);
            containerMap.remove(container.getUUID());
            Rootfs.INSTANCE.deleteUserHomeSymlink();
        } catch (IOException e) {
            Log.e(TAG, "Failed to delete container.", e);
        }
    }

    /**
     * 复制一个容器：连同前缀、快捷方式、图标与配置一起复制到新的容器目录。
     * <p>
     * 复制时保留符号链接本身（不跟随），避免把 {@code dosdevices/z:} 指向的整个
     * rootfs 复制进来；副本会重新生成容器与全部快捷方式的 UUID，并同步重命名
     * 对应的图标缓存文件，避免与源容器在全局 UUID 索引中互相覆盖。
     * </p>
     *
     * @param container 源容器
     * @param newName   副本的显示名称
     * @param progress  复制进度回调（0~100），可为 null
     * @return 复制出的新容器
     * @throws IOException 复制文件或改写配置失败
     */
    @NonNull
    public Container duplicateContainer(@NonNull Container container, @NonNull String newName,
                                        @Nullable IntConsumer progress) throws IOException {
        FileUtils.checkDirectory(containersDir);

        Path srcHome = container.getHomeDir();
        if (!Files.isDirectory(srcHome))
            throw new IOException("Source container dir not found: " + srcHome);

        Path dstHome = FileUtils.getNextAvailableChildPathWithIndex(containersDir,
                CONTAINER_BASENAME, null);
        try {
            long total = FileUtils.calculateFileSize(srcHome);
            copyContainerDirectory(srcHome, dstHome, total, progress);

            String oldUuid = container.getUUID();
            String newUuid = rewriteContainerProfile(dstHome, newName);
            rewriteShortcutProfiles(dstHome);
            renameIcon(dstHome, oldUuid, newUuid);
            return new Container(newUuid, dstHome);
        } catch (IOException e) {
            cleanupQuietly(dstHome);
            throw e;
        } catch (RuntimeException e) {
            cleanupQuietly(dstHome);
            throw new IOException("Failed to duplicate container.", e);
        }
    }

    /**
     * 递归复制容器目录。
     * <p>
     * 符号链接原样重建（不复制其目标内容），普通文件复制并保留属性。
     * 每复制一个文件按累计字节量上报进度（仅在百分比变化时回调）。
     * </p>
     */
    private static void copyContainerDirectory(@NonNull Path source, @NonNull Path target,
                                               long total, @Nullable IntConsumer progress)
            throws IOException {
        long[] copied = {0};
        int[] lastPercent = {-1};
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @NonNull
            @Override
            public FileVisitResult preVisitDirectory(@NonNull Path dir,
                                                     @NonNull BasicFileAttributes attrs)
                    throws IOException {
                checkInterrupted();
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @NonNull
            @Override
            public FileVisitResult visitFile(@NonNull Path file,
                                             @NonNull BasicFileAttributes attrs)
                    throws IOException {
                // 页面销毁取消任务时尽快中止，抛异常交由调用方清理半成品
                checkInterrupted();
                Path destination = target.resolve(source.relativize(file));
                if (Files.isSymbolicLink(file)) {
                    Files.createSymbolicLink(destination, Files.readSymbolicLink(file));
                    return FileVisitResult.CONTINUE;
                }

                Files.copy(file, destination, StandardCopyOption.COPY_ATTRIBUTES);
                copied[0] += attrs.size();
                if (progress != null && total > 0) {
                    int percent = (int) Math.min(100, copied[0] * 100 / total);
                    if (percent != lastPercent[0]) {
                        lastPercent[0] = percent;
                        progress.accept(percent);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            private void checkInterrupted() throws IOException {
                if (Thread.currentThread().isInterrupted())
                    throw new IOException("Container copy interrupted.");
            }
        });
    }

    /**
     * 改写副本的容器配置：生成新的 UUID、更新名称与创建时间。
     *
     * @return 新生成的容器 UUID
     */
    @NonNull
    private static String rewriteContainerProfile(@NonNull Path dstHome, @NonNull String newName)
            throws IOException {
        Path profile = dstHome.resolve(Container.PROFILE_JSON);
        JsonConfig config = new JsonConfig();
        try {
            config.getGlobal().load(profile);
        } catch (BadConfigFileFormatException e) {
            throw new IOException("Bad container profile: " + profile, e);
        }

        String newUuid = UUID.randomUUID().toString();
        SettingWrapper wrapper = new SettingWrapper(config);
        wrapper.setContainerInfoUUID(newUuid);
        wrapper.setContainerInfoName(newName);
        wrapper.setContainerInfoCreatedTime(LocalDateTime.now().format(
                DateTimeFormatter.ofPattern(DATA_FORMAT)));
        config.getGlobal().save(profile);
        return newUuid;
    }

    /**
     * 改写副本内全部快捷方式的 UUID，并同步重命名对应的图标缓存。
     */
    private static void rewriteShortcutProfiles(@NonNull Path dstHome) throws IOException {
        Path shortcutDir = dstHome.resolve(Container.SHORTCUT_DIR);
        if (!Files.isDirectory(shortcutDir))
            return;

        try (var stream = Files.newDirectoryStream(shortcutDir, "*.json")) {
            for (Path profile : stream) {
                if (!Files.isRegularFile(profile))
                    continue;
                JsonConfig config = new JsonConfig();
                try {
                    config.getLocal().load(profile);
                } catch (BadConfigFileFormatException e) {
                    Log.w(TAG, "Skip bad shortcut profile: " + profile, e);
                    continue;
                }

                SettingWrapper wrapper = new SettingWrapper(config);
                String oldUuid = wrapper.getShortcutInfoUUID();
                String newUuid = UUID.randomUUID().toString();
                wrapper.setShortcutInfoUUID(newUuid);
                config.getLocal().save(profile);
                renameIcon(dstHome, oldUuid, newUuid);
            }
        }
    }

    /**
     * 把图标缓存文件从旧 UUID 重命名为新 UUID（不存在时跳过）。
     */
    private static void renameIcon(@NonNull Path dstHome, @Nullable String oldUuid,
                                   @NonNull String newUuid) {
        if (oldUuid == null || oldUuid.isEmpty() || oldUuid.equals(newUuid))
            return;
        Path iconDir = dstHome.resolve(Container.ICON_DIR);
        Path oldIcon = iconDir.resolve(oldUuid + ".png");
        if (!Files.isRegularFile(oldIcon))
            return;
        try {
            Files.move(oldIcon, iconDir.resolve(newUuid + ".png"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Log.w(TAG, "Failed to rename icon: " + oldIcon, e);
        }
    }

    /**
     * 复制失败时清理未完成的副本目录，忽略清理过程中的异常。
     */
    private static void cleanupQuietly(@NonNull Path path) {
        try {
            if (Files.isDirectory(path))
                FileUtils.deleteDirectories(path);
        } catch (IOException e) {
            Log.w(TAG, "Failed to clean up partial container copy: " + path, e);
        }
    }

    /**
     * 创建新容器，并返回容器对象。
     *
     * @param containerName 容器名称
     * @return 容器对象
     * @throws IllegalStateException 如果创建容器的文件夹或配置文件失败。
     */
    @NonNull
    public Container createContainer(@NonNull String containerName) {
        try {
            FileUtils.checkDirectory(containersDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create containers dir.", e);
        }
        Path home = FileUtils.getNextAvailableChildPathWithIndex(containersDir, CONTAINER_BASENAME,
                null);
        JsonConfig config = new JsonConfig();
        Config.Source global = config.getGlobal();
        String uuid = UUID.randomUUID().toString();

        global.loadEmpty();
        SettingWrapper wrapper = new SettingWrapper(config);
        wrapper.setContainerInfoName(containerName);
        wrapper.setContainerInfoRegion(SystemUtils.getRegion());
        wrapper.setContainerInfoCreatedTime(LocalDateTime.now().format(
                DateTimeFormatter.ofPattern(DATA_FORMAT)));
        wrapper.setContainerInfoUUID(uuid);
        wrapper.setContainerInfoWineVersionAtCreation("");

        try {
            Files.createDirectories(home);
            global.save(home.resolve(Container.PROFILE_JSON));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create container.", e);
        }

        return new Container(uuid, home);
    }

    /**
     * 从容器主目录构建容器对象。
     *
     * @param home 容器主目录路径
     * @return 如果成功则返回容器对象，否则返回 null
     */
    @Nullable
    private Container buildContainerByHome(@NonNull Path home) {
        Path profile = home.resolve(Container.PROFILE_JSON);
        if (!Files.isRegularFile(profile))
            return null;
        Config config = new JsonConfig();
        try {
            config.getGlobal().load(profile);
        } catch (IOException | BadConfigFileFormatException e) {
            Log.e(TAG, "Failed to load config", e);
            return null;
        }
        SettingWrapper wrapper = new SettingWrapper(config);
        try {
            return new Container(wrapper.getContainerInfoUUID(), home);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to read uuid from config", e);
            return null;
        }
    }

    /**
     * 检查一个容器的目录结构，并创建缺少的子目录。
     *
     * @param container 容器对象
     */
    private void checkContainerDirs(@NonNull Container container) {
        try {
            FileUtils.checkDirectory(container.getIconDir());
            FileUtils.checkDirectory(container.getShortcutDir());
            FileUtils.checkDirectory(container.getWinePrefixDir());
        } catch (IOException e) {
            Log.e(TAG, "Failed to create container dirs.", e);
        }
    }
}
