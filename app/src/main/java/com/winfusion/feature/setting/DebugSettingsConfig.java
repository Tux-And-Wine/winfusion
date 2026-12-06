package com.winfusion.feature.setting;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.exception.BadConfigFileFormatException;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.key.SettingOptions;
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
 * 调试设置包括：日志总开关、Wine 调试频道、Box64 日志级别、DXVK 日志等级、
 * 是否将日志写入文件、wineboot 日志。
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
     * 日志总开关。
     * <p>
     * 下面所有读取器都先过这一关：关掉之后 {@link #getWineDebugValue()} 直接给出
     * {@code -all}（静音）、{@link #getBox64LogLevel()} 为 0、{@link #getDxvkLogLevel()}
     * 为 {@code none}、两个写文件开关都为 false。这样"关掉日志"只有一个落点，
     * 不用逐个调用方去判断。
     * </p>
     *
     * @return 开启返回 true
     */
    public boolean isLogEnabled() {
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugLogEnabled.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugLogEnabled.key());
        // 缺省视作开启：这一项是后加的，老配置里没有它，不能让老用户突然没有任何日志
        return element == null || element.getAsBool();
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
     * （err / warn / fixme 级别的消息照常输出）。绝不能因为"没选频道"就注入 {@code -all}
     * —— 那会把所有调试输出（含 err / fixme）一并静音，日志弹窗与日志文件就永远是空的，
     * 看起来就像「日志功能坏了」。真要静音是用户在总开关上明确关掉（见 {@link #isLogEnabled()}），
     * 或者自己在容器环境变量里加 {@code WINEDEBUG=-all}。
     * </p>
     *
     * @return WINEDEBUG 值；未选择频道时返回 null
     */
    @Nullable
    public String getWineDebugValue() {
        // 总开关关掉：明确静音，而不是"不注入"——后者会让 Wine 继续吐 err/fixme
        if (!isLogEnabled())
            return "-all";
        List<String> channels = getWineDebugChannels();
        return channels.isEmpty() ? null : String.join(",", channels);
    }

    /**
     * 获取 Box64 日志级别（0-3）。
     *
     * @return Box64 日志级别
     */
    public int getBox64LogLevel() {
        if (!isLogEnabled())
            return 0;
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
     * 获取用于启动注入的 {@code DXVK_LOG_LEVEL} 值。
     * <p>
     * 认不出来的值一律按 {@code none} 处理：这个字符串最终交给 DXVK，写错一个字母
     * 它就会退回自己的默认等级 info，然后悄悄往游戏目录里写 dxvk.log。
     * </p>
     *
     * @return DXVK 日志等级，必定是 DXVK 认的五个取值之一
     */
    @NonNull
    public String getDxvkLogLevel() {
        if (!isLogEnabled())
            return SettingOptions.DxvkLogLevel.None.option();
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugDxvkLog.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugDxvkLog.key());
        String value = element == null ? "" : element.getAsString();
        return SettingOptions.DxvkLogLevel.from(value).option();
    }

    /**
     * 获取用于启动注入的 {@code WF_WSI_LOG_LEVEL} 值。
     * <p>
     * 只有 Vulkan Wrapper 那条路读它（rootfs 的 libvulkan_wrapper.so 里的 winfusion
     * wayland 后端），所以 LaunchPlan 里只在选了 Wrapper 时才注入。认不出来的值按
     * none 处理，见 {@link SettingOptions.WsiLogLevel#from(String)}。
     * </p>
     *
     * @return WSI 日志等级，必定是 none / error / info / trace 之一
     */
    @NonNull
    public String getWsiLogLevel() {
        if (!isLogEnabled())
            return SettingOptions.WsiLogLevel.None.option();
        ConfigElement element = config.getGlobal().get(SettingKeys.DebugWsiLog.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.DebugWsiLog.key());
        String value = element == null ? "" : element.getAsString();
        return SettingOptions.WsiLogLevel.from(value).option();
    }

    /**
     * 是否将容器日志写入文件。
     *
     * @return 写入返回 true
     */
    public boolean isWriteLogToFile() {
        if (!isLogEnabled())
            return false;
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
        if (!isLogEnabled())
            return false;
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
