package com.winfusion.feature.setting;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.value.ConfigElement;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 全局调试设置配置。
 * <p>
 * 存储于应用私有目录的 {@code debug.json}，对所有容器生效。
 * 调试设置包括：Wine 调试频道、Box64 日志级别、是否将日志写入文件、wineboot 日志。
 * </p>
 */
public class DebugSettingsConfig {

    private static final String TAG = "DebugSettingsConfig";
    private static final String FILE_NAME = "debug.json";

    private static volatile DebugSettingsConfig instance;

    private final Config config;
    private final Path path;

    private DebugSettingsConfig() {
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
            Log.e(TAG, "Failed to load debug settings, fallback to empty.", e);
            config.getGlobal().loadEmpty();
        }
    }

    /**
     * 获取全局调试设置单例。
     *
     * @return 全局调试设置
     */
    @NonNull
    public static DebugSettingsConfig getInstance() {
        if (instance == null) {
            synchronized (DebugSettingsConfig.class) {
                if (instance == null)
                    instance = new DebugSettingsConfig();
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
            Log.e(TAG, "Failed to save debug settings.", e);
        }
    }

    /**
     * 获取已选中的 Wine 调试频道。
     * <p>
     * 值缺失、为空，或只存着 {@link MultiSelectModel#VALUE_DEFAULT}（设置页里表示
     * “不注入”的那个选项）时都返回空列表——三者含义相同：本项没有指定任何频道。
     * </p>
     *
     * @return 频道列表，可能为空
     */
    @NonNull
    public List<String> getWineDebugChannels() {
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugWineChannels.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugWineChannels.key());
        String value = element == null ? "" : element.getAsString();
        List<String> channels = new ArrayList<>();
        for (String channel : value.split(",")) {
            String trimmed = channel.trim();
            // “不注入”占位值不是 Wine 频道名，不能原样拼进 WINEDEBUG
            if (!trimmed.isBlank() && !MultiSelectModel.VALUE_DEFAULT.equals(trimmed))
                channels.add(trimmed);
        }
        return channels;
    }

    /**
     * 获取用于启动注入的 {@code WINEDEBUG} 值。
     * <p>
     * 没有选中任何频道时返回 {@code null}，表示<b>不注入</b>：让 Wine 用它自己的默认值
     * （err / warn / fixme 级别的消息照常输出）。绝不能注入 {@code -all} —— 那会把所有
     * 调试输出（含 err / fixme）一并静音，日志弹窗与日志文件就永远是空的，看起来就像
     * 「日志功能坏了」。要彻底关闭输出请自行在容器环境变量里加 {@code WINEDEBUG=-all}。
     * </p>
     *
     * @return WINEDEBUG 值；未选择频道时返回 null
     */
    @Nullable
    public String getWineDebugValue() {
        List<String> channels = getWineDebugChannels();
        return channels.isEmpty() ? null : String.join(",", channels);
    }

    /**
     * 获取 Box64 日志级别（0-3）。
     *
     * @return Box64 日志级别
     */
    public int getBox64LogLevel() {
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugBox64Log.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugBox64Log.key());
        if (element == null)
            return 0;
        int level;
        try {
            level = element.getAsInt();
        } catch (IllegalStateException e) {
            level = Integer.parseInt(element.getAsString());
        }
        return Math.max(0, Math.min(3, level));
    }

    /**
     * 是否将容器日志写入文件。
     *
     * @return 写入返回 true
     */
    public boolean isWriteLogToFile() {
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugWriteLogFile.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugWriteLogFile.key());
        return element != null && element.getAsBool();
    }

    /**
     * 是否将 wine 前缀配置阶段（wineboot）的日志写入文件。
     *
     * @return 写入返回 true
     */
    public boolean isWriteWinebootLog() {
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugWinebootLog.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugWinebootLog.key());
        return element != null && element.getAsBool();
    }

    /**
     * 重置为单例，供测试使用。
     */
    public static synchronized void resetInstance() {
        instance = null;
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
