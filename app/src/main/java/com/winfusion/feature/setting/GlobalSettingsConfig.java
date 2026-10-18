package com.winfusion.feature.setting;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.setting.value.ConfigElement;
import com.winfusion.feature.setting.value.ConfigPrimitive;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

/**
 * 全局「通用设置」配置。
 * <p>
 * 存储于应用私有目录的 {@code settings.json}，对所有容器生效。结构与 {@link DebugSettingsConfig}
 * （debug.json）同构：一份文件 + 一个 Global 源 + 键默认值兜底，区别只是这里装的是用户可见的
 * 通用项而不是调试项。以后同类的总设置都往这里加，别再往容器设置里塞。
 * </p>
 */
public class GlobalSettingsConfig {

    private static final String TAG = "GlobalSettingsConfig";
    private static final String FILE_NAME = "settings.json";

    private static volatile GlobalSettingsConfig instance;

    private final Config config;
    private final Path path;

    private GlobalSettingsConfig() {
        path = Rootfs.INSTANCE.getFilesDir().resolve(FILE_NAME);
        config = new JsonConfig();
        config.setDefault(new DefaultSource());
        try {
            if (Files.isRegularFile(path)) {
                config.getGlobal().load(path);
            } else {
                config.getGlobal().loadEmpty();
            }
        } catch (IOException | BadConfigFileFormatException e) {
            Log.e(TAG, "Failed to load general settings, fallback to empty.", e);
            config.getGlobal().loadEmpty();
        }
    }

    /**
     * 获取全局通用设置单例。
     *
     * @return 全局通用设置
     */
    @NonNull
    public static GlobalSettingsConfig getInstance() {
        if (instance == null) {
            synchronized (GlobalSettingsConfig.class) {
                if (instance == null)
                    instance = new GlobalSettingsConfig();
            }
        }
        return instance;
    }

    /**
     * 获取底层配置对象，供设置模型读写。
     *
     * @return 配置对象
     */
    @NonNull
    public Config getConfig() {
        return config;
    }

    /**
     * 保存配置到磁盘。
     */
    public void save() {
        try {
            config.getGlobal().save(path);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save general settings.", e);
        }
    }

    /**
     * 获取「容器里点开的链接」的处理方式。
     * <p>
     * 这条在容器运行期被链接回调路径读到，所以不能抛：配置文件里是个不认识的值时
     * （手改过、或从别的版本回退过来）按默认值处理，别让「点了个链接」变成「崩一下」。
     * </p>
     *
     * @return 处理方式
     */
    @NonNull
    public SettingOptions.OpenLinkAction getOpenLinkAction() {
        ConfigElement element = config.getGlobal().get(SettingKeys.GlobalOpenLink.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.GlobalOpenLink.key());
        String value = element == null ? "" : element.getAsString();
        try {
            return SettingOptions.OpenLinkAction.from(value);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Unknown open link action \"" + value + "\", using the default.", e);
            return SettingOptions.OpenLinkAction.DEFAULT;
        }
    }

    /**
     * 获取上一次启动过的容器 UUID。
     *
     * @return 容器 UUID；还没启动过任何容器时为空串
     */
    @NonNull
    public String getLastContainerUUID() {
        String value = getString(SettingKeys.GlobalLastContainerUUID);
        return value == null ? "" : value;
    }

    /**
     * 记录上一次启动过的容器。启动链路（{@code Profile}）每次拉起容器都会写一次。
     *
     * @param uuid 容器 UUID；传空串表示清掉记录（例如那个容器被删了）
     */
    public void setLastContainerUUID(@NonNull String uuid) {
        if (uuid.equals(getLastContainerUUID()))
            return;
        config.getGlobal().set(SettingKeys.GlobalLastContainerUUID.key(),
                new ConfigPrimitive(uuid));
        save();
    }

    /**
     * 获取容器列表的展示方式。
     * <p>
     * 与 {@link #getOpenLinkAction()} 一样做容错：配置文件里是个不认识的值（手改过、或从
     * 别的版本退回来）时按默认值处理，不让「打开容器页」变成「崩一下」。
     * </p>
     *
     * @return 展示方式
     */
    @NonNull
    public SettingOptions.ContainerLayout getContainerLayout() {
        String value = getString(SettingKeys.GlobalContainerLayout);
        try {
            return SettingOptions.ContainerLayout.from(value == null ? "" : value);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Unknown container layout \"" + value + "\", using the default.", e);
            return SettingOptions.ContainerLayout.Grid;
        }
    }

    /**
     * 记录容器列表的展示方式。
     *
     * @param layout 展示方式
     */
    public void setContainerLayout(@NonNull SettingOptions.ContainerLayout layout) {
        if (layout == getContainerLayout())
            return;
        config.getGlobal().set(SettingKeys.GlobalContainerLayout.key(),
                new ConfigPrimitive(layout.option()));
        save();
    }

    /**
     * 读一个字符串设置项：先查配置文件，查不到再查默认值。
     *
     * @param key 设置项键
     * @return 值；两处都没有这个键时返回 null
     */
    @Nullable
    private String getString(@NonNull SettingKeys key) {
        ConfigElement element = config.getGlobal().get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        return element == null ? null : element.getAsString();
    }

    private static class DefaultSource implements Config.Source {

        private final Map<String, ConfigElement> configMap = new TreeMap<>();

        DefaultSource() {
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

        @androidx.annotation.Nullable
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
