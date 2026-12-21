package com.winfusion.feature.manager;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.desktop.Desktop;
import com.winfusion.core.desktop.DesktopParser;
import com.winfusion.core.desktop.exception.BadDesktopFormatException;
import com.winfusion.core.mslink.ShellLinkCreator;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.JsonConfig;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 快照管理类，用于提供快照的管理功能，是静态单例的。
 */
public final class ShortcutManager {

    private static final String LNK_SUFFIX = ".lnk";
    private static final String DESKTOP_SUFFIX = ".desktop";
    private static final String SHORTCUT_BASENAME = "shortcut";
    private static final String TAG = "ShortcutManager";
    private static ShortcutManager INSTANCE;

    /**
     * 快捷方式集合变化的监听者。回调在主线程发生。
     */
    public interface Listener {
        void onShortcutsChanged();
    }

    private final HashMap<String, Shortcut> shortcutMap = new HashMap<>();
    private final HashMap<String, Set<String>> lnkMap = new HashMap<>();
    /**
     * 快捷方式集合变化的监听者。
     * <p>
     * 快捷方式页在 {@code ViewPager2} 里一直是 resumed 的，从属性页删完返回不会触发
     * {@code onResume}，页面靠这条通知自己刷新。
     * </p>
     */
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ShortcutManager() {

    }

    /**
     * 获取 {@link ShortcutManager} 的实例。
     *
     * @return 实例
     */
    public static ShortcutManager getInstance() {
        if (INSTANCE == null)
            INSTANCE = new ShortcutManager();
        return INSTANCE;
    }

    /**
     * 刷新缓存的快照对象。
     * 这个方法同时执行了 {@link ContainerManager#refreshContainers()} 用于刷新缓存的容器对象。
     */
    public void refreshShortcuts() {
        shortcutMap.clear();
        lnkMap.clear();
        ContainerManager.getInstance().refreshContainers();
        for (Container container : ContainerManager.getInstance().getContainers()) {
            refreshByProfiles(container);
            refreshByDesktops(container);
        }
    }

    /**
     * 获取 UUID 对应的快照对象。
     * 使用该方法前请至少执行一次 {@link #refreshShortcuts()} 来创建对象缓存。
     *
     * @param uuid 唯一标识符
     * @return 如果存在该唯一标识符，则返回对应的快照对象，否则返回 null
     */
    @Nullable
    public Shortcut getShortcutByUUID(@NonNull String uuid) {
        return shortcutMap.get(uuid);
    }

    /**
     * 获取全部的快照对象的集合。
     * 使用该方法前请至少执行一次 {@link #refreshShortcuts()} ()} 来创建对象缓存。
     *
     * @return 对象集合
     */
    @NonNull
    public Collection<Shortcut> getShortcuts() {
        return shortcutMap.values();
    }

    /**
     * 注册快捷方式集合变化的监听者。
     *
     * @param listener 监听者
     */
    public void addListener(@NonNull Listener listener) {
        listeners.addIfAbsent(listener);
    }

    /**
     * 移除快捷方式集合变化的监听者。页面在 {@code onStop} 里必须调，否则页面销毁后仍会被回调。
     *
     * @param listener 监听者
     */
    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    /**
     * 通知监听者快捷方式集合变了。
     */
    public void notifyShortcutsChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatchShortcutsChanged();
            return;
        }
        mainHandler.post(this::dispatchShortcutsChanged);
    }

    private void dispatchShortcutsChanged() {
        for (Listener listener : listeners)
            listener.onShortcutsChanged();
    }

    /**
     * 删除一个快照，包括它的 profile 、lnk、 Linux Desktop 文件以及图标缓存文件。
     * <p>
     * 桌面侧文件与 profile 是快捷方式在列表里的存在依据：任一删除失败都返回 false，
     * 不让调用方以为已经删掉；图标缓存只是缓存，删除失败只记日志。
     * </p>
     *
     * @param shortcut 快照对象
     * @return 删除成功返回 true；删除失败返回 false
     */
    public boolean deleteShortcut(@NonNull Shortcut shortcut) {
        SettingWrapper wrapper = new SettingWrapper(shortcut.getConfig());
        String lnkName = wrapper.getShortcutInfoLnkName();
        Path desktopDir = shortcut.getContainer().getDesktopDir();

        try {
            if (!lnkName.isEmpty()) {
                if (lnkName.endsWith(DESKTOP_SUFFIX))
                    Files.deleteIfExists(desktopDir.resolve(lnkName.substring(0,
                            lnkName.length() - DESKTOP_SUFFIX.length()) + LNK_SUFFIX));
                Files.deleteIfExists(desktopDir.resolve(lnkName));
            }
            Files.deleteIfExists(shortcut.getProfilePath());
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Failed to delete shortcut.", e);
            return false;
        }

        try {
            Files.deleteIfExists(shortcut.getIconLoader().getIconCacheFile());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to delete shortcut icon cache.", e);
        }

        shortcutMap.remove(shortcut.getUUID());
        Set<String> lnkSet = lnkMap.get(shortcut.getContainer().getUUID());
        if (lnkSet != null)
            lnkSet.remove(lnkName);
        notifyShortcutsChanged();
        return true;
    }

    /**
     * 从 App 侧创建一个快捷方式。
     * <p>
     * 同时写入三份文件：快照配置文件（App 列表的数据来源）、桌面 {@code .lnk}
     * （Wine 桌面显示与启动的入口）与 {@code .desktop}（与 Wine 自身的桌面集成
     * 保持一致，供 {@link #refreshByDesktops} 去重）。
     * </p>
     *
     * @param container  快捷方式所属的容器
     * @param displayName 快捷方式显示名称
     * @param dosPath    目标的 DOS 路径，例如 {@code C:\Games\game.exe}
     * @return 创建成功的快照对象
     * @throws IOException 如果写入文件失败
     */
    @NonNull
    public Shortcut createShortcut(@NonNull Container container, @NonNull String displayName,
                                   @NonNull String dosPath) throws IOException {

        Path desktopDir = container.getDesktopDir();
        Files.createDirectories(desktopDir);
        Files.createDirectories(container.getShortcutDir());

        String baseName = resolveAvailableBaseName(desktopDir, displayName);
        String lnkFileName = baseName + LNK_SUFFIX;
        String desktopFileName = baseName + DESKTOP_SUFFIX;
        String uuid = UUID.randomUUID().toString();

        Config config = new JsonConfig();
        config.getLocal().loadEmpty();
        SettingWrapper wrapper = new SettingWrapper(config);
        wrapper.setShortcutInfoName(displayName);
        wrapper.setShortcutInfoExecArgs("");
        wrapper.setShortcutInfoLnkName(desktopFileName);
        wrapper.setShortcutInfoTarget(dosPath);
        wrapper.setShortcutInfoCreatedTime(LocalDateTime.now().format(
                DateTimeFormatter.ofPattern(ContainerManager.DATA_FORMAT)));
        wrapper.setShortcutInfoUUID(uuid);

        Path profile = FileUtils.getNextAvailableChildPathWithIndex(container.getShortcutDir(),
                SHORTCUT_BASENAME, "json");
        try {
            ShellLinkCreator.create(desktopDir.resolve(lnkFileName), dosPath, null, null, 0);
            writeDesktopFile(desktopDir.resolve(desktopFileName), displayName, dosPath);
            config.getLocal().save(profile);
        } catch (IOException e) {
            // 任一步失败时清理已写入的文件，避免留下半成品
            try {
                FileUtils.deleteFileIfExist(desktopDir.resolve(lnkFileName));
                FileUtils.deleteFileIfExist(desktopDir.resolve(desktopFileName));
                FileUtils.deleteFileIfExist(profile);
            } catch (IOException cleanupError) {
                Log.e(TAG, "Failed to clean up partial shortcut files.", cleanupError);
            }
            throw e;
        }

        Shortcut shortcut = new Shortcut(container, uuid, profile);
        // 预热图标缓存，避免列表首次显示时逐条异步提取。
        // 图标只是锦上添花，失败不应影响已经创建成功的快捷方式。
        try {
            shortcut.getIconLoader().loadIcon();
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to preload shortcut icon.", e);
        }
        return shortcut;
    }

    /**
     * 生成不与现有文件冲突的桌面文件名（不含后缀）。
     * 重名时追加 {@code " (2)"}、{@code " (3)"} 等序号。
     */
    @NonNull
    private static String resolveAvailableBaseName(@NonNull Path desktopDir,
                                                   @NonNull String displayName) {
        String baseName = displayName;
        int index = 2;
        while (Files.exists(desktopDir.resolve(baseName + LNK_SUFFIX))
                || Files.exists(desktopDir.resolve(baseName + DESKTOP_SUFFIX))) {
            baseName = displayName + " (" + index + ")";
            index++;
            if (index > 1024)
                throw new IllegalStateException("Too many shortcuts with the same name.");
        }
        return baseName;
    }

    /**
     * 写入 .desktop 文件，转义规则与 winemenubuilder 的 escape() 保持一致：
     * 反斜杠转义为 4 个，双引号、美元符与反引号前缀两格反斜杠。
     */
    private static void writeDesktopFile(@NonNull Path outputFile, @NonNull String displayName,
                                         @NonNull String dosPath) throws IOException {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < dosPath.length(); i++) {
            char chr = dosPath.charAt(i);
            if (chr == '\\') {
                escaped.append("\\\\\\\\");
            } else if (chr == '"' || chr == '$' || chr == '`') {
                escaped.append("\\\\").append(chr);
            } else {
                escaped.append(chr);
            }
        }

        String content = "[Desktop Entry]\n" +
                "Name=" + displayName + "\n" +
                "Exec=wine \"" + escaped + "\"\n" +
                "Type=Application\n" +
                "StartupNotify=true\n";
        Files.write(outputFile, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 从容器的 shortcut 文件夹刷新快照对象。
     * 用于处理在 app 中创建的快捷方式。
     *
     * @param container 容器对象。
     */
    private void refreshByProfiles(@NonNull Container container) {
        HashSet<String> lnkSet = new HashSet<>();
        Path shortcutDir = container.getShortcutDir();
        try {
            FileUtils.listPaths(shortcutDir, path -> {
                if (!Files.isRegularFile(path))
                    return;
                Shortcut shortcut = buildShortcutByProfile(path, container);
                if (shortcut == null)
                    return;
                shortcutMap.put(shortcut.getUUID(), shortcut);
                lnkSet.add(new SettingWrapper(shortcut.getConfig()).getShortcutInfoLnkName());
            });
        } catch (IOException e) {
            Log.e(TAG, "Failed to refresh by profile.", e);
        }
        lnkMap.put(container.getUUID(), lnkSet);
    }

    /**
     * 从容器的 desktop 文件夹刷新快照对象。
     * 用于处理在 wine 中创建的快捷方式。
     *
     * @param container 容器对象
     */
    private void refreshByDesktops(@NonNull Container container) {
        Path desktopDir = container.getDesktopDir();
        if (!Files.isDirectory(desktopDir))
            return;
        try {
            FileUtils.listPaths(desktopDir, path -> {
                String lnkName = path.getFileName().toString();
                Set<String> lnkSet = lnkMap.get(container.getUUID());
                if (!Files.isRegularFile(path) || !lnkName.endsWith(".desktop") || lnkSet == null ||
                        lnkSet.contains(lnkName)) {
                    return;
                }
                Shortcut shortcut = buildShortcutByDesktopLnk(path, container);
                if (shortcut == null)
                    return;
                shortcutMap.put(shortcut.getUUID(), shortcut);
            });
        } catch (IOException e) {
            Log.e(TAG, "Failed to refresh by desktop.", e);
        }
    }

    /**
     * 从配置文件构建快照对象。
     *
     * @param profile   配置文件路径
     * @param container 快照所属的容器的对象
     * @return 如果成功则返回快照对象，否则返回 null
     */
    @Nullable
    private Shortcut buildShortcutByProfile(@NonNull Path profile, @NonNull Container container) {
        Config config = new JsonConfig();
        try {
            config.getLocal().load(profile);
        } catch (IOException | BadConfigFileFormatException e) {
            Log.e(TAG, "Failed to load config.", e);
            return null;
        }
        SettingWrapper wrapper = new SettingWrapper(config);
        try {
            return new Shortcut(container, wrapper.getShortcutInfoUUID(), profile);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to read uuid from config.", e);
            return null;
        }
    }

    /**
     * 从 desktop 文件构建快照对象，并创建 profile 配置文件。
     *
     * @param lnk       desktop 文件路径
     * @param container 快照所属的容器的对象
     * @return 如果成功则返回快照对象，否则返回 null
     */
    @Nullable
    private Shortcut buildShortcutByDesktopLnk(@NonNull Path lnk, @NonNull Container container) {
        Desktop desktop;
        try {
            desktop = DesktopParser.parse(lnk);
        } catch (IOException | BadDesktopFormatException e) {
            Log.e(TAG, "Failed to parse desktop file.", e);
            return null;
        }

        String target = DesktopParser.getWineTargetFromExec(desktop.getExec());
        if (target == null) {
            Log.e(TAG, "Invalid target in desktop: " + lnk);
            return null;
        }

        Config config = new JsonConfig();
        config.getLocal().loadEmpty();
        SettingWrapper wrapper = new SettingWrapper(config);
        String uuid = UUID.randomUUID().toString();

        wrapper.setShortcutInfoName(desktop.getName());
        // TODO: 解析额外的执行参数
        wrapper.setShortcutInfoExecArgs("");
        wrapper.setShortcutInfoLnkName(lnk.getFileName().toString());
        wrapper.setShortcutInfoTarget(target);
        wrapper.setShortcutInfoCreatedTime(LocalDateTime.now().format(
                DateTimeFormatter.ofPattern(ContainerManager.DATA_FORMAT)));
        wrapper.setShortcutInfoUUID(uuid);

        Path profile = FileUtils.getNextAvailableChildPathWithIndex(container.getShortcutDir(),
                SHORTCUT_BASENAME, "json");
        try {
            config.getLocal().save(profile);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save profile.", e);
            return null;
        }

        return new Shortcut(container, uuid, profile);
    }
}
