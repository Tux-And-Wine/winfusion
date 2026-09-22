package com.winfusion.feature.gst;

import static android.content.Context.MODE_PRIVATE;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.feature.launcher.Constants;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * GStreamer 插件文件管理：扫描插件目录、记录用户的禁用选择、把选择同步到文件系统。
 * <p>
 * <b>禁用方式</b>：把 {@code libgstX.so} 重命名为 {@code libgstX.so.disabled}。
 * 插件目录的文件名后缀一旦不是 {@code .so}，gst 的注册表扫描就不会把它当作插件，
 * 且注册表里的旧条目会在下一次扫描时被清理（libgstreamer 的
 * {@code gst_registry_remove_cache_plugins()} 会剔除本次扫描未在磁盘上看到的
 * 缓存插件）。因此容器里的 {@code winegstreamer} 也会在下次启动时自动感知，
 * 不需要额外删除容器的注册表缓存。
 * </p>
 * <p>
 * <b>为什么要「每次启动同步」</b>：插件目录位于 rootfs 内，而 rootfs 重装
 * （{@code RootfsInstaller}）会把 {@code home} 之外的内容整体换掉，重命名也会
 * 随之丢失。所以禁用选择记在 {@code SharedPreferences} 里，由
 * {@link com.winfusion.feature.launcher.configure.GstPluginsConfigure} 在
 * 每次容器启动时做一次幂等同步。
 * </p>
 */
public final class GstPluginManager {

    private static final String TAG = "GstPluginManager";

    /** 插件文件后缀。 */
    public static final String SO_SUFFIX = ".so";

    /** 禁用后的文件后缀。 */
    public static final String DISABLED_SUFFIX = ".so.disabled";

    /** 禁用后缀中被替换掉的那一段，用于还原规范文件名。 */
    private static final String DISABLED_TAIL = ".disabled";

    private static final String LIB_PREFIX = "libgst";

    private static final String LINE_SEPARATOR = "\n";

    /** 持久化与文件改名共用一把锁：启动同步线程与界面线程可能并发调用。 */
    private static final Object FILE_LOCK = new Object();

    private GstPluginManager() {
    }

    /**
     * 插件目录的一次快照。
     *
     * @param files        插件文件列表（按插件名排序，不可变）
     * @param disabledNames 用户记录的禁用集合（规范文件名，不可变）
     * @param available    插件目录是否存在（rootfs 是否已安装）
     */
    public record Snapshot(@NonNull List<GstPluginFile> files,
                           @NonNull Set<String> disabledNames,
                           boolean available) {
    }

    /**
     * 一次同步的结果。
     *
     * @param available     插件目录是否存在
     * @param disabledCount 本次被重命名为 {@code .disabled} 的数量
     * @param enabledCount  本次被恢复成 {@code .so} 的数量
     * @param failedCount   重命名失败的数量
     */
    public record SyncResult(boolean available, int disabledCount, int enabledCount,
                             int failedCount) {

        public boolean changed() {
            return disabledCount > 0 || enabledCount > 0;
        }

        public boolean hasFailure() {
            return failedCount > 0;
        }
    }

    /**
     * 扫描插件目录并读取当前的禁用选择。
     *
     * @return 快照；目录不存在时 {@code available} 为 false，文件列表为空
     */
    @NonNull
    public static Snapshot scan(@NonNull Context context) {
        Set<String> disabled = getDisabledNames(context);
        Path pluginDir = GstEnvironment.getPluginDir();
        ArrayList<GstPluginFile> files = new ArrayList<>();

        boolean available = Files.isDirectory(pluginDir);
        if (available) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(pluginDir)) {
                for (Path path : stream) {
                    String name = path.getFileName().toString();
                    boolean disabledOnDisk;
                    String canonicalName;
                    if (name.endsWith(DISABLED_SUFFIX)) {
                        disabledOnDisk = true;
                        canonicalName = name.substring(0, name.length() - DISABLED_TAIL.length());
                    } else if (name.endsWith(SO_SUFFIX)) {
                        disabledOnDisk = false;
                        canonicalName = name;
                    } else {
                        continue;
                    }
                    // 插件目录里还可能有 include/ 之类的目录，只认普通文件
                    if (!Files.isRegularFile(path))
                        continue;
                    files.add(new GstPluginFile(canonicalName, pluginNameOf(canonicalName),
                            disabledOnDisk, Collections.emptyList()));
                }
            } catch (IOException e) {
                Log.e(TAG, "Failed to list plugin files.", e);
            }
        }

        files.sort(Comparator.comparing(GstPluginFile::getPluginName,
                String.CASE_INSENSITIVE_ORDER));
        return new Snapshot(Collections.unmodifiableList(files),
                Collections.unmodifiableSet(disabled), available);
    }

    /**
     * 读取用户记录的禁用集合（规范文件名，如 {@code libgstvpx.so}）。
     */
    @NonNull
    public static Set<String> getDisabledNames(@NonNull Context context) {
        HashSet<String> names = new HashSet<>();
        String raw = preferences(context).getString(Constants.KEY_GST_DISABLED_PLUGINS, "");
        if (raw == null || raw.isEmpty())
            return names;
        for (String part : raw.split(LINE_SEPARATOR)) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty())
                names.add(trimmed);
        }
        return names;
    }

    /**
     * 记录单个插件的禁用选择（只写配置，不改文件；随后调用 {@link #sync} 落地）。
     *
     * @param fileName 规范文件名（{@code libgstX.so}）
     * @param disabled true 表示禁用
     */
    public static void updateDisabled(@NonNull Context context, @NonNull String fileName,
                                      boolean disabled) {
        synchronized (FILE_LOCK) {
            HashSet<String> names = new HashSet<>(getDisabledNames(context));
            if (disabled)
                names.add(fileName);
            else
                names.remove(fileName);
            persist(context, names);
        }
    }

    /**
     * 把记录下来的禁用选择同步到文件系统（幂等）。
     * <p>
     * 双向同步：记录为禁用而文件仍是 {@code .so} 的改名为 {@code .so.disabled}；
     * 记录为启用而文件仍是 {@code .so.disabled} 的改回 {@code .so}。
     * 逐个文件独立处理，单个失败不影响其余文件。
     * </p>
     */
    @NonNull
    public static SyncResult sync(@NonNull Context context) {
        synchronized (FILE_LOCK) {
            Path pluginDir = GstEnvironment.getPluginDir();
            if (!Files.isDirectory(pluginDir))
                return new SyncResult(false, 0, 0, 0);

            Set<String> disabled = getDisabledNames(context);
            // 先收集再改名：避免边遍历目录边改动目录内容
            ArrayList<Path[]> renames = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(pluginDir)) {
                for (Path path : stream) {
                    String name = path.getFileName().toString();
                    if (name.endsWith(DISABLED_SUFFIX)) {
                        String canonicalName = name.substring(0,
                                name.length() - DISABLED_TAIL.length());
                        if (!disabled.contains(canonicalName))
                            renames.add(new Path[]{path, path.resolveSibling(canonicalName)});
                    } else if (name.endsWith(SO_SUFFIX) && disabled.contains(name)) {
                        renames.add(new Path[]{path,
                                path.resolveSibling(name + DISABLED_TAIL)});
                    }
                }
            } catch (IOException e) {
                Log.e(TAG, "Failed to scan plugin files for sync.", e);
                return new SyncResult(true, 0, 0, 0);
            }

            int disabledCount = 0;
            int enabledCount = 0;
            int failedCount = 0;
            for (Path[] pair : renames) {
                try {
                    Files.move(pair[0], pair[1], StandardCopyOption.REPLACE_EXISTING);
                    if (pair[1].getFileName().toString().endsWith(DISABLED_SUFFIX))
                        disabledCount++;
                    else
                        enabledCount++;
                } catch (IOException | SecurityException e) {
                    failedCount++;
                    Log.e(TAG, "Failed to rename " + pair[0].getFileName(), e);
                }
            }

            if (disabledCount > 0 || enabledCount > 0 || failedCount > 0) {
                Log.i(TAG, "Plugin sync done: disabled=" + disabledCount
                        + " enabled=" + enabledCount + " failed=" + failedCount);
            }
            return new SyncResult(true, disabledCount, enabledCount, failedCount);
        }
    }

    /**
     * 由规范文件名推导插件名（{@code libgstvpx.so} → {@code vpx}）。
     */
    @NonNull
    public static String pluginNameOf(@NonNull String fileName) {
        String name = fileName;
        if (name.startsWith(LIB_PREFIX))
            name = name.substring(LIB_PREFIX.length());
        if (name.endsWith(SO_SUFFIX))
            name = name.substring(0, name.length() - SO_SUFFIX.length());
        return name;
    }

    private static void persist(@NonNull Context context, @NonNull Set<String> names) {
        ArrayList<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        preferences(context).edit()
                .putString(Constants.KEY_GST_DISABLED_PLUGINS, String.join(LINE_SEPARATOR, sorted))
                .apply();
    }

    @NonNull
    private static SharedPreferences preferences(@NonNull Context context) {
        return context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
    }
}
