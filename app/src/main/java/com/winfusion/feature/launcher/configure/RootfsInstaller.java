package com.winfusion.feature.launcher.configure;

import static android.content.Context.MODE_PRIVATE;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Rootfs 安装器。
 * <p>
 * Rootfs 是全局共享的，与具体容器无关。安装状态记录在
 * {@code SharedPreferences} 的版本标记中。
 * 应用首次启动获得存储权限后自动解压，容器启动阶段也会再次检查。
 * </p>
 * <p>
 * <b>重装不等于清空用户数据</b>：容器目录本身就是 {@code rootfs/home/containers/<name>}
 * （见 {@link Rootfs#getContainersDir()}），且容器没有任何独立于目录的元数据，
 * 所以整目录删除会让用户的所有容器与 Wine prefix 一起消失。重装时只清空
 * {@code home} 之外的内容，让用户数据原地留存。
 * </p>
 */
public final class RootfsInstaller {

    private static final String TAG = "RootfsInstaller";

    /**
     * 重装 rootfs 时保留的顶层目录名。
     * <p>
     * 容器数据（{@code rootfs/home/containers/<name>}）与用户主目录软链接
     * （{@code rootfs/home/tux}，指向当前容器的数据目录）都在这棵子树下，
     * 二者都是运行时生成的、内置包里没有的内容，必须原样留存。
     * </p>
     */
    private static final String USER_DATA_DIR_NAME = "home";

    /**
     * 容器派生缓存目录名（位于容器目录下，如
     * {@code rootfs/home/containers/tux1/.cache}）。
     */
    private static final String CACHE_DIR_NAME = ".cache";

    private RootfsInstaller() {
    }

    /**
     * 判断是否需要（重新）解压内置 rootfs。
     * <p>
     * 判据只有一个：版本标记与编译期常量是否一致。换了内置包就同步改
     * {@link Constants#BUILTIN_ROOTFS_VERSION}，这是“该重装了”的唯一出口，
     * 不做任何内容探测。调试期间不想动版本号时，用调试设置页的
     * “重装 Rootfs”手动触发（见 {@code DebugSettingsFragment}）。
     * </p>
     */
    public static boolean needsInstall(@NonNull Context context) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        return !Objects.equals(sp.getString(Constants.KEY_BUILTIN_ROOTFS_VERSION, null),
                Constants.BUILTIN_ROOTFS_VERSION);
    }

    /**
     * 内置 rootfs 两个包的合计大小（rootfs + rootfs-extra），用于进度总量。
     * 调用方按这个数算百分比，所以必须与实际解压的总字节数一致。
     */
    public static long getArchiveSize(@NonNull Context context) throws IOException {
        return FileUtils.getAssetFileSize(context, Constants.ROOTFS_PACKAGE_NAME)
                + FileUtils.getAssetFileSize(context, Constants.ROOTFS_EXTRA_PACKAGE_NAME);
    }

    public static void install(@NonNull Context context, @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
        long rootfsSize = FileUtils.getAssetFileSize(context, Constants.ROOTFS_PACKAGE_NAME);
        long extraSize = FileUtils.getAssetFileSize(context, Constants.ROOTFS_EXTRA_PACKAGE_NAME);
        long cncDdrawSize = FileUtils.getAssetFileSize(context, Constants.CNC_DDRAW_PACKAGE_NAME);
        long archiveSize = rootfsSize + extraSize + cncDdrawSize;
        sp.edit().remove(Constants.KEY_BUILTIN_ROOTFS_VERSION).commit();
        try (InputStream inStream = context.getAssets().open(Constants.ROOTFS_PACKAGE_NAME)) {
            if (Files.isDirectory(rootfsDir)) {
                purgeRootfs(rootfsDir);
                clearContainerCaches();
            }
            TarCompressor.extract(ArchiveType.TAR_ZST, inStream, Rootfs.INSTANCE.getFilesDir(),
                    rootfsSize, offsetProgress(callback, archiveSize, 0));
        }

        // 补充包（字体、光标主题）走同一个入口，落点与剥层规则只有一处定义
        installExtra(context, offsetProgress(callback, archiveSize, rootfsSize));
        installCncDdraw(context, rootfsDir,
                offsetProgress(callback, archiveSize, rootfsSize + extraSize));

        SharedPreferences.Editor editor = sp.edit();
        editor.putString(Constants.KEY_BUILTIN_ROOTFS_VERSION, Constants.BUILTIN_ROOTFS_VERSION);
        editor.apply();
    }

    /**
     * 解压 cnc-ddraw 到 {@code rootfs/opt/cnc-ddraw}。
     *
     * <p>它属于内置资源，全局只放一份；容器选了 cnc-ddraw 时从这里把 dll 拷进前缀的
     * windows、把 ddraw.ini 与着色器拷进 {@code ProgramData/cnc-ddraw}。放进环境配置
     * 这一步是因为它跟 rootfs 一样是「装一次、所有容器共用」的东西，没必要每个容器
     * 各解一遍，也不该为它单独加一个进度步骤。</p>
     */
    private static void installCncDdraw(@NonNull Context context, @NonNull Path rootfsDir,
                                        @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        Path target = rootfsDir.resolve("opt/cnc-ddraw");
        long size = FileUtils.getAssetFileSize(context, Constants.CNC_DDRAW_PACKAGE_NAME);
        FileUtils.deletePath(target);
        try (InputStream in = context.getAssets().open(Constants.CNC_DDRAW_PACKAGE_NAME)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, in, target, size, callback);
        }
    }

    /**
     * 只重装内置补充包 rootfs-extra（字体与光标主题）。
     * <p>
     * rootfs-extra 的条目比 rootfs 多套了一层 {@code rootfs/}：剥掉它、解到
     * {@code <rootfs>/usr}，内容就落在 {@code usr/share/fonts} 与
     * {@code usr/share/icons} —— 与 fonts.conf、XCURSOR_PATH 的约定一致。
     * </p>
     * <p>
     * 与 {@link #install} 的区别：不动 rootfs 本体、不清任何目录、也不碰
     * {@link Constants#KEY_BUILTIN_ROOTFS_VERSION}。用于「误删了内置字体或光标主题」
     * 这类情况——整包重装会连 {@code rootfs/opt/wine} 一起重解，代价差几十倍。不写版本
     * 标记的理由与 {@link #installFromArchive} 一样：标记留着，下次启动才不会因为版本
     * 不符把整个 rootfs 重装掉。
     * </p>
     * <p>
     * 覆盖式解压，不做删除：用户自己导进来的光标主题、丢进 fonts 目录的字体都留着，
     * 只有与内置包同名的文件会被换回内置那份。前缀里的 {@code drive_c/windows/Fonts}
     * 不在本包范围内，由 {@code WineConfigure#installFonts} 在下次启动容器时按
     * 「缺失或大小不符才拷」补回去，这里不碰正在跑的前缀。
     * </p>
     *
     * @throws IOException rootfs 本体还没装（那时应该走 {@link #install}），或包读取失败
     */
    public static void installExtra(@NonNull Context context,
                                    @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        Path rootfsDir = Rootfs.INSTANCE.getRootfsDir();
        if (!Files.isDirectory(rootfsDir))
            throw new IOException("rootfs is not installed yet: " + rootfsDir);

        long extraSize = FileUtils.getAssetFileSize(context, Constants.ROOTFS_EXTRA_PACKAGE_NAME);
        try (InputStream inStream = context.getAssets().open(Constants.ROOTFS_EXTRA_PACKAGE_NAME)) {
            TarCompressor.extract(ArchiveType.TAR_ZST, inStream, rootfsDir.resolve("usr"),
                    extraSize, 1, callback);
        }
    }

    /**
     * rootfs-extra 单包的体积，供「只重装补充包」算进度总量。
     */
    public static long getExtraArchiveSize(@NonNull Context context) throws IOException {
        return FileUtils.getAssetFileSize(context, Constants.ROOTFS_EXTRA_PACKAGE_NAME);
    }

    /**
     * 把两次解压的进度接成一条：{@code offset + currentRead}，总量统一报
     * {@code totalSize}，调用方的百分比计算才不会被第二次解压重置。
     */
    @Nullable
    private static CompressCallback offsetProgress(@Nullable CompressCallback callback,
                                                   long totalSize, long offset) {
        if (callback == null)
            return null;
        return (source, dest, size, currentRead) ->
                callback.onProgress(source, dest, totalSize, offset + currentRead);
    }

    /**
     * 用外部 tar 包覆盖安装 rootfs。
     * <p>
     * 包内容就是构建系统 {@code pkgs/} 下那一层的布局（{@code ./opt/...}、{@code ./usr/...}，
     * 相对 rootfs 根），所以直接解到 {@link Rootfs#getRootfsDir()} 上等于把包里那些文件
     * 换掉，其余原样保留。用于「只重编了某个组件、不想重打 rootfs.tzst」的调试场景。
     * </p>
     * <p>
     * 刻意不碰 {@code KEY_BUILTIN_ROOTFS_VERSION}：导入的是临时产物，写版本标记会让
     * 下次启动按内置包重装一遍，把刚导入的东西冲掉。
     * </p>
     */
    @NonNull
    public static TarCompressor.ExtractStats installFromArchive(@NonNull Context context,
                                                                @NonNull Uri source,
                                                                @NonNull ArchiveType type,
                                                                @Nullable CompressCallback callback)
            throws IOException, CompressorException {
        // 用带统计的解压：导入完要能说清解了多少条目、剥掉了什么前缀、关键文件在不在。
        // 包内若是构建系统的 data/data/<pkg>/files/rootfs/ 前缀，TarCompressor 会自动剥掉。
        return TarCompressor.extractWithStats(type, source, Rootfs.INSTANCE.getRootfsDir(),
                callback, context);
    }

    /**
     * 清空 rootfs 的一级子项，但保留 {@link #USER_DATA_DIR_NAME}。
     * <p>
     * 保留而非“搬出去再搬回来”，是为了让用户数据从头到尾不离开原位：
     * 解压中途被系统杀掉（80 MiB 的包解压要跑几十秒，切后台很容易被杀）也不会丢容器，
     * 不需要额外的暂存目录与崩溃自愈逻辑。
     * </p>
     * <p>
     * 逐个删除一级子项而不是删父目录，语义上等于“换掉系统，留下 home”：
     * 被砍掉的插件、驱动会真的从设备上消失，而 {@code home} 下的容器、Wine prefix、
     * 用户主目录软链接原样保留。
     * </p>
     *
     * @param rootfsDir rootfs 根目录，调用前需确认其存在
     */
    private static void purgeRootfs(@NonNull Path rootfsDir) throws IOException {
        Path keep = rootfsDir.resolve(USER_DATA_DIR_NAME).toAbsolutePath().normalize();
        try {
            FileUtils.listPaths(rootfsDir, child -> {
                if (child.toAbsolutePath().normalize().equals(keep))
                    return;
                try {
                    // 不跟随软链接：软链接本身作为文件删除，不会误删其指向的目标。
                    if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
                        FileUtils.deleteDirectories(child);
                    else
                        Files.deleteIfExists(child);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /**
     * 丢弃容器派生缓存（{@code rootfs/home/containers/&lt;name&gt;/.cache}）。
     * <p>
     * 换了 rootfs 就意味着插件、驱动、着色器都可能变，而这些缓存会在下次运行时自动重建；
     * 留着旧的反而可能指向已经不存在的插件或驱动。用户配置（{@code profile.json}、
     * Wine prefix 本体）不在缓存目录内，不受影响。
     * </p>
     */
    private static void clearContainerCaches() {
        Path containersDir = Rootfs.INSTANCE.getContainersDir();
        if (!Files.isDirectory(containersDir))
            return;
        try {
            FileUtils.listPaths(containersDir, containerDir ->
                    deleteQuietly(containerDir.resolve(CACHE_DIR_NAME)));
        } catch (IOException e) {
            Log.w(TAG, "Failed to clear container caches.", e);
        }
    }

    private static void deleteQuietly(@NonNull Path path) {
        try {
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                FileUtils.deleteDirectories(path);
            else
                Files.deleteIfExists(path);
        } catch (IOException e) {
            Log.w(TAG, "Failed to delete " + path, e);
        }
    }
}
