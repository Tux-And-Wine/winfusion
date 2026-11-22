package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.mslink.ShellLinkCreator;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Container;
import com.winfusion.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 把内置的菜单描述铺成容器前缀里的开始菜单条目。
 *
 * <p>
 * 描述文件按应用语言二选一（{@link Constants#STARTMENU_ZH_ASSET} 与
 * {@link Constants#STARTMENU_EN_ASSET}）。节点有 {@code children} 就建一级目录，
 * 叶子节点写一个 {@code .lnk}，都落在 {@link Container#getStartMenuDir()}（即
 * {@code Start Menu} 根下，不套 {@code Programs}）。
 * 快捷方式由 {@link ShellLinkCreator} 生成：目标路径走 Unicode 的相对路径字段，
 * 含中文的路径在任何容器区域设置下都能解析。
 * </p>
 *
 * <p>
 * 上一轮生效的描述原文记在 {@link Container#getStartMenuStatePath()}。下次启动时
 * 先按它删掉那一轮建出来的条目、再铺这一轮的：删除只针对记录过的路径，用户在
 * 开始菜单里自己放的快捷方式不受影响。描述没变时走另一条路——不删不重建，
 * 只把缺失的 {@code .lnk} 补回来。
 * </p>
 */
public final class WineStartMenuInstaller {

    private static final String TAG = "WineStartMenu";
    private static final String LINK_SUFFIX = ".lnk";
    /** 早期版本把条目铺在这层子目录下，启动时顺手清掉（迁移用，条目布局稳定后可删）。 */
    private static final String LEGACY_PROGRAMS_DIR = "Programs";
    /** Windows 文件名里不能出现的字符，描述里写进来会被剔掉。 */
    private static final Pattern ILLEGAL_NAME_CHARS = Pattern.compile("[/\\\\:*?\"<>|\\r\\n]");

    private WineStartMenuInstaller() {
    }

    /**
     * 对齐容器前缀里的开始菜单条目。
     *
     * @param context   上下文对象
     * @param container 容器
     * @throws IOException 描述文件读取失败，或写条目失败
     */
    public static void install(@NonNull Context context, @NonNull Container container)
            throws IOException {

        String description = FileUtils.readTextFromAssets(context, resolveAssetPath());
        List<Entry> entries = parse(description);
        Path startMenuDir = container.getStartMenuDir();
        Path statePath = container.getStartMenuStatePath();

        /* 旧布局迁移：早期版本铺在 Start Menu\Programs 下，现在直接铺在 Start Menu 根下。
         * 按当前描述把旧位置再删一遍，老容器里不会同一批条目留两份；空了连目录一并收掉。
         * 放在快路径之前，描述没变的老容器也会走到这里。 */
        removeLegacyEntries(entries, startMenuDir);

        String previous = readState(statePath);
        if (description.equals(previous)) {
            /* 描述没变：条目理应都已经在了，只补缺失的那些（上一轮中途失败，
             * 或者用户在资源管理器里删过）。不重建整棵树，省掉一轮删除加写入。 */
            write(entries, startMenuDir, true);
            return;
        }

        if (previous != null) {
            try {
                remove(parse(previous), startMenuDir);
            } catch (IOException e) {
                // 旧描述坏了就不知道上一轮建过什么，清不掉的那部分只能留着，记一笔继续。
                Log.w(TAG, "Stale start menu state is unreadable, old entries are kept.", e);
            }
        }

        int written = write(entries, startMenuDir, false);
        Files.write(statePath, description.getBytes(StandardCharsets.UTF_8));
        Log.i(TAG, "Start menu entries written: " + written);
    }

    /**
     * 按应用语言选描述文件。
     * <p>
     * 不用容器区域：菜单名是给人看的，跟着应用界面语言走才一致。
     * </p>
     */
    @NonNull
    private static String resolveAssetPath() {
        return Locale.getDefault().getLanguage().equals("zh")
                ? Constants.STARTMENU_ZH_ASSET
                : Constants.STARTMENU_EN_ASSET;
    }

    @Nullable
    private static String readState(@NonNull Path statePath) {
        try {
            return Files.isRegularFile(statePath)
                    ? new String(Files.readAllBytes(statePath), StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            Log.w(TAG, "Start menu state is unreadable, regenerating entries.", e);
            return null;
        }
    }

    @NonNull
    private static List<Entry> parse(@NonNull String description) throws IOException {
        try {
            return parseEntries(new JSONArray(description));
        } catch (JSONException e) {
            throw new IOException("Unparsable start menu description.", e);
        }
    }

    @NonNull
    private static List<Entry> parseEntries(@NonNull JSONArray array) throws JSONException {
        List<Entry> entries = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.getJSONObject(i);
            String name = sanitizeName(item.optString("name", ""));
            if (name.isEmpty()) {
                Log.w(TAG, "Skipping a start menu item without a usable name.");
                continue;
            }

            JSONArray children = item.optJSONArray("children");
            if (children != null && children.length() > 0) {
                entries.add(Entry.directory(name, parseEntries(children)));
                continue;
            }

            String path = item.optString("path", "").trim();
            if (path.isEmpty()) {
                Log.w(TAG, "Skipping a start menu item without a target: " + name);
                continue;
            }
            entries.add(Entry.link(name, path,
                    emptyToNull(item.optString("args", "")),
                    emptyToNull(item.optString("icon", "")),
                    item.optInt("iconIndex", 0)));
        }
        return entries;
    }

    /**
     * 按描述铺条目。
     *
     * @param onlyMissing true 表示只写缺失的 {@code .lnk}，已存在的不动
     * @return 实际写入的条目数
     */
    private static int write(@NonNull List<Entry> entries, @NonNull Path dir, boolean onlyMissing)
            throws IOException {
        Files.createDirectories(dir);

        int written = 0;
        for (Entry entry : entries) {
            if (entry.isDirectory()) {
                written += write(entry.children, dir.resolve(entry.name), onlyMissing);
                continue;
            }

            Path link = dir.resolve(entry.name + LINK_SUFFIX);
            if (Files.isRegularFile(link)) {
                if (onlyMissing)
                    continue;
                // ShellLinkCreator 用 CREATE_NEW 写文件，已存在的必须先删掉。
                Files.delete(link);
            }
            ShellLinkCreator.create(link, entry.path, entry.args, entry.icon, entry.iconIndex);
            written++;
        }
        return written;
    }

    /**
     * 按旧描述删掉上一轮铺出来的条目，顺带收掉因此变空的目录。
     * <p>
     * 只删描述里记过的路径：目录非空（用户自己往里放了东西）就整个留着。
     * </p>
     */
    private static void remove(@NonNull List<Entry> entries, @NonNull Path dir) throws IOException {
        if (!Files.isDirectory(dir))
            return;

        for (Entry entry : entries) {
            if (entry.isDirectory()) {
                Path childDir = dir.resolve(entry.name);
                remove(entry.children, childDir);
                if (Files.isDirectory(childDir) && FileUtils.isDirectoryEmpty(childDir))
                    Files.delete(childDir);
                continue;
            }

            Path link = dir.resolve(entry.name + LINK_SUFFIX);
            if (Files.isRegularFile(link))
                Files.delete(link);
        }
    }

    /**
     * 清掉旧布局（{@code Start Menu\Programs}）下的条目。
     * <p>
     * 这是迁移用的：早期版本把条目铺在那层子目录里，现在直接铺在 {@code Start Menu}
     * 根下。按当前描述在旧位置再删一遍，老容器里不会同一批条目留两份；删空之后把
     * {@code Programs} 目录也收掉。失败只记日志——留着旧条目不影响新菜单能用。
     * </p>
     */
    private static void removeLegacyEntries(@NonNull List<Entry> entries,
                                            @NonNull Path startMenuDir) {
        Path legacyDir = startMenuDir.resolve(LEGACY_PROGRAMS_DIR);
        if (!Files.isDirectory(legacyDir))
            return;

        try {
            remove(entries, legacyDir);
            if (FileUtils.isDirectoryEmpty(legacyDir))
                Files.delete(legacyDir);
        } catch (IOException e) {
            Log.w(TAG, "Failed to clean the legacy Programs folder.", e);
        }
    }

    @NonNull
    private static String sanitizeName(@NonNull String rawName) {
        return ILLEGAL_NAME_CHARS.matcher(rawName).replaceAll("").trim();
    }

    @Nullable
    private static String emptyToNull(@NonNull String value) {
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 描述里的一个节点：带子项的目录，或一个快捷方式。 */
    private static final class Entry {

        @NonNull
        private final String name;
        @NonNull
        private final String path;
        @Nullable
        private final String args;
        @Nullable
        private final String icon;
        private final int iconIndex;
        @NonNull
        private final List<Entry> children;

        private Entry(@NonNull String name, @NonNull String path, @Nullable String args,
                      @Nullable String icon, int iconIndex, @NonNull List<Entry> children) {
            this.name = name;
            this.path = path;
            this.args = args;
            this.icon = icon;
            this.iconIndex = iconIndex;
            this.children = children;
        }

        @NonNull
        static Entry directory(@NonNull String name, @NonNull List<Entry> children) {
            return new Entry(name, "", null, null, 0, children);
        }

        @NonNull
        static Entry link(@NonNull String name, @NonNull String path, @Nullable String args,
                          @Nullable String icon, int iconIndex) {
            return new Entry(name, path, args, icon, iconIndex, new ArrayList<>(0));
        }

        boolean isDirectory() {
            return !children.isEmpty();
        }
    }
}
