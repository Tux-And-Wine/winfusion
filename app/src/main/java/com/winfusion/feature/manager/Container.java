package com.winfusion.feature.manager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.JsonConfig;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.value.ConfigElement;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;

/**
 * 容器类，用于表示一个容器实例。
 */
public class Container {

    public static final String CONTAINER_DATA_DIR = "home";
    public static final String WINE_PREFIX_DIR = "prefix";
    public static final String SHORTCUT_DIR = "shortcuts";
    public static final String ICON_DIR = "icons";
    public static final String CACHE_DIR = ".cache";
    /**
     * 前缀里「所有用户」的开始菜单目录，相对前缀根。
     * <p>
     * 只铺这一处：用户自己的开始菜单在各用户的 {@code AppData} 下，生成的条目
     * 是给整个前缀共用的系统工具，不按用户区分。条目直接落在 {@code Start Menu}
     * 根下，不再套一层 {@code Programs}。
     * </p>
     */
    public static final String START_MENU_DIR =
            "drive_c/ProgramData/Microsoft/Windows/Start Menu";
    /**
     * 上一轮生成到开始菜单的条目快照，相对容器数据目录。
     * <p>
     * 存的是那一轮生效的描述原文；下一轮按它反推要删哪些条目，所以不能删掉——
     * 没有它就只能整目录清空，会把用户自己放的快捷方式一起干掉。
     * </p>
     */
    public static final String START_MENU_STATE_FILE = ".startmenu.json";
    public static final String PROFILE_JSON = "profile.json";
    public static final String REG_SYSTEM = "system.reg";
    public static final String REG_USER = "user.reg";
    public static final String REG_USER_DEF = "userdef.reg";
    static Config.Source defaultSource;

    private final String uuid;
    private final Path home;
    private final Path profile;
    private Config config;
    private ContainerIconLoader iconLoader;

    Container(@NonNull String uuid, @NonNull Path home) {
        this.uuid = uuid;
        this.home = home;
        profile = home.resolve(PROFILE_JSON);
    }

    /**
     * 获取容器的唯一标识符。
     *
     * @return 唯一标识符
     */
    @NonNull
    public String getUUID() {
        return uuid;
    }

    /**
     * 获取容器的数据目录。
     * <p>
     * 即 {@code rootfs/home/containers/tux<N>/home}（{@code ContainerManager.CONTAINER_BASENAME}
     * 是 {@code tux}，N 为容器序号）。
     * </p>
     *
     * @return 数据目录路径
     */
    @NonNull
    public Path getHomeDir() {
        return home;
    }

    /**
     * 获取容器的用户主目录。
     * <p>
     * 返回 {@code rootfs/home/tux}，这是一个符号链接，指向当前容器的
     * {@link #getHomeDir()} 目录。启动容器时由 {@link Rootfs#createUserHomeSymlink(Path)}
     * 创建或切换。
     * </p>
     *
     * @return 用户主目录路径（symlink）
     */
    @NonNull
    public Path getUserHomeDir() {
        return Rootfs.INSTANCE.getUserHomeDir();
    }

    /**
     * 获取容器的 Wine 前缀目录。
     *
     * @return Wine 前缀路径
     */
    @NonNull
    public Path getWinePrefixDir() {
        return home.resolve(WINE_PREFIX_DIR);
    }

    /**
     * 判断 Wine 前缀是否已初始化。
     * <p>
     * 容器的 prefix 目录在创建容器时就会预创建，因此不能只看目录是否存在，
     * 必须以 wineboot 的产物 {@code system.reg} 为准。
     * </p>
     *
     * @return 如果前缀已由 wineboot 初始化则返回 true，否则返回 false
     */
    public boolean isWinePrefixInitialized() {
        return Files.isRegularFile(getWinePrefixDir().resolve(REG_SYSTEM));
    }

    /**
     * 获取容器的快捷方式目录。
     *
     * @return 快捷方式目录路径
     */
    @NonNull
    public Path getShortcutDir() {
        return home.resolve(SHORTCUT_DIR);
    }

    /**
     * 获取容器的图标目录。
     *
     * @return 图标目录路径
     */
    @NonNull
    public Path getIconDir() {
        return home.resolve(ICON_DIR);
    }

    /**
     * 获取运行时缓存目录。
     * <p>
     * 即容器 home 下的 {@code .cache}，存放 Wine/Mesa 运行期产生的可重建文件
     * （如桌面壁纸 BMP、着色器缓存）。清空其内容即可释放空间，不影响用户配置。
     * </p>
     *
     * @return 缓存目录路径
     */
    @NonNull
    public Path getCacheDir() {
        return home.resolve(CACHE_DIR);
    }

    /**
     * 获取容器的图标加载器对象。
     * 如果图标加载器未创建则先创建，否则将直接返回缓存的加载器对象。
     *
     * @return 图标加载器对象
     */
    @NonNull
    public synchronized ContainerIconLoader getIconLoader() {
        if (iconLoader == null)
            iconLoader = new ContainerIconLoader(this);
        return iconLoader;
    }

    /**
     * 获取容器的配置文件路径。
     *
     * @return 配置文件路径
     */
    @NonNull
    public Path getProfilePath() {
        return profile;
    }

    /**
     * 获取 Wine 前缀里当前用户的目录，即 {@code %USERPROFILE%} 对应的 unix 路径。
     * <p>
     * 前缀由 wineboot 以 {@code USER=tux} 创建，所以目录名固定是 {@code drive_c/users/tux}；
     * {@link #getDesktopDir()} 与 box64rc 的落盘都按这一处约定取路径。
     * </p>
     *
     * @return 用户目录路径（{@code <前缀>/drive_c/users/tux}）
     */
    @NonNull
    public Path getWineUserProfileDir() {
        return getWinePrefixDir().resolve("drive_c/users")
                .resolve(Rootfs.INSTANCE.getUserName());
    }

    /**
     * 获取快照的 wine 前缀中的 desktop 文件夹路径。
     *
     * @return desktop 文件夹路径
     */
    @NonNull
    public Path getDesktopDir() {
        return getWineUserProfileDir().resolve("Desktop");
    }

    /**
     * 获取前缀里「所有用户」的开始菜单目录。
     * <p>
     * 即 {@code prefix/drive_c/ProgramData/Microsoft/Windows/Start Menu}，
     * 开始菜单条目都铺在这里。
     * </p>
     *
     * @return 开始菜单目录路径
     */
    @NonNull
    public Path getStartMenuDir() {
        return getWinePrefixDir().resolve(START_MENU_DIR);
    }

    /**
     * 获取开始菜单条目的状态文件路径。
     * <p>
     * 即容器数据目录下的 {@code .startmenu.json}，记录上一轮实际铺进前缀的描述。
     * </p>
     *
     * @return 状态文件路径
     */
    @NonNull
    public Path getStartMenuStatePath() {
        return home.resolve(START_MENU_STATE_FILE);
    }

    /**
     * 获取容器 Wine 的注册表文件路径。
     *
     * @param type 注册表类型
     * @return 注册表文件路径
     */
    @NonNull
    public Path getRegistryPath(@NonNull WineRegExporter.RegType type) {
        return getWinePrefixDir().resolve(switch (type) {
            case System -> REG_SYSTEM;
            case User -> REG_USER;
            case UserDef -> REG_USER_DEF;
        });
    }

    /**
     * 获取本地图标缓存目录。
     *
     * @param resolution 图标分辨率
     * @return 图标缓存目录
     */
    @NonNull
    public Path getLocalIconDir(int resolution) {
        return getUserHomeDir().resolve(".local/share/icons/hicolor")
                .resolve(resolution + "x" + resolution)
                .resolve("apps");
    }

    /**
     * 获取容器的配置。
     * 如果容器的配置未加载，则会先加载配置。
     *
     * @return 配置文件对象
     * @throws IllegalStateException 如果加载配置文件时遇到 {@link IOException} 或者 {@link BadConfigFileFormatException}
     */
    @NonNull
    public synchronized Config getConfig() {
        if (config == null) {
            config = new JsonConfig();
            // TODO: 加载Default配置
            try {
                config.getGlobal().load(home.resolve(PROFILE_JSON));
            } catch (IOException | BadConfigFileFormatException e) {
                throw new IllegalStateException("Failed to load config: " + uuid, e);
            }
            if (defaultSource == null)
                defaultSource = new DefaultSource();
            config.setDefault(defaultSource);
        }
        return config;
    }

    /**
     * 保存容器配置到文件。
     * 如果配置未打开，则不会保存。
     *
     * @throws IllegalStateException 如果保存配置文件时遇到 {@link IOException}
     */
    public synchronized void saveConfig() {
        if (config == null)
            return;
        try {
            config.getGlobal().save(home.resolve(PROFILE_JSON));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to save config: " + uuid, e);
        }
    }

    private static class DefaultSource implements Config.Source {

        private final HashMap<String, ConfigElement> configMap = new HashMap<>();

        public DefaultSource() {
            for (SettingKeys key : SettingKeys.values()) {
                ConfigElement element = key.getDefaultValue();
                if (element == null)
                    continue;
                configMap.put(key.key(), element);
            }
        }

        @Override
        public boolean isLoaded() {
            return true;
        }

        @Override
        public void loadEmpty() {
            throw new UnsupportedOperationException("Not support load empty.");
        }

        @Override
        public void load(@NonNull Path path) {
            throw new UnsupportedOperationException("Not support load.");
        }

        @Override
        public void save(@NonNull Path path) {
            throw new UnsupportedOperationException("Not support save.");
        }

        @Override
        public boolean has(@NonNull String key) {
            return configMap.containsKey(key);
        }

        @Nullable
        @Override
        public ConfigElement get(@NonNull String key) {
            return configMap.get(key);
        }

        @Override
        public void set(@NonNull String key, @NonNull ConfigElement element) {
            throw new UnsupportedOperationException("Not support set.");
        }

        @Override
        public void remove(@NonNull String key) {
            throw new UnsupportedOperationException("Not support remove.");
        }
    }
}
