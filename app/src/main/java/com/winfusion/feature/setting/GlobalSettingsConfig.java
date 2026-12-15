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

    /** 光标尺寸默认值（像素）。容器环境变量没设时也用这个。 */
    public static final int DEFAULT_CURSOR_SIZE = 32;

    /**
     * 光标主题默认值。rootfs-extra 自带这套主题（usr/share/icons 下），
     * 用户没选、容器环境变量也没设时用它，而不是退回合成器的内置箭头。
     */
    public static final String DEFAULT_CURSOR_THEME = "Notwaita-White";

    /** 鼠标灵敏度默认值（百分比）。等于它就是"用户没动过"。 */
    public static final int DEFAULT_POINTER_SPEED = 100;

    /** 虚拟按键总透明度的默认值（百分比）。 */
    public static final int DEFAULT_OVERLAY_OPACITY = 50;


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
     * 应用界面的深浅色模式。
     * <p>
     * 和 {@link #isDynamicColorEnabled()} 一样要在 {@code Application#onCreate()} 里读，
     * 那时界面还没起来，所以配置里是不认识的值时按「跟随系统」处理，不抛。
     * </p>
     *
     * @return 深浅色模式
     */
    @NonNull
    public SettingOptions.DarkMode getDarkMode() {
        ConfigElement element = config.getGlobal().get(SettingKeys.GlobalDarkMode.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.GlobalDarkMode.key());
        return SettingOptions.DarkMode.from(element == null ? null : element.getAsString());
    }

    /**
     * 是否跟随系统壁纸取色。
     * <p>
     * 在 {@code Application#onCreate()} 里就要读，那时还没有任何界面可用，所以这里必须
     * 自己兜默认值、不能抛：配置里是个不认识的值时按「开」处理。
     * </p>
     *
     * @return true 表示应用动态取色
     */
    public boolean isDynamicColorEnabled() {
        ConfigElement element = config.getGlobal().get(SettingKeys.GlobalDynamicColor.key());
        if (element == null)
            element = config.getDefault().get(SettingKeys.GlobalDynamicColor.key());
        return element == null || element.getAsBool();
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
     * 用户在 app 里选过的光标主题名（{@code /usr/share/icons} 下的一级目录名）。
     *
     * @return 主题名；空串表示没选过，启动时沿用容器环境变量 {@code XCURSOR_THEME}
     */
    @NonNull
    public String getCursorTheme() {
        String value = getString(SettingKeys.GlobalCursorTheme);
        return value == null ? "" : value;
    }

    /**
     * 记录光标主题。导入主题之后由设置页写入。
     *
     * @param theme 主题名；空串表示回到「跟随容器环境变量」
     */
    public void setCursorTheme(@NonNull String theme) {
        if (theme.equals(getCursorTheme()))
            return;
        config.getGlobal().set(SettingKeys.GlobalCursorTheme.key(),
                new ConfigPrimitive(theme));
        save();
    }

    /**
     * 光标基准尺寸（像素）。
     *
     * @return 尺寸；配置里是个坏值时按 {@link #DEFAULT_CURSOR_SIZE} 处理
     */
    public int getCursorSize() {
        return getInt(SettingKeys.GlobalCursorSize, DEFAULT_CURSOR_SIZE);
    }

    /**
     * 鼠标灵敏度（百分比，100 = 不缩放）。
     *
     * @return 灵敏度；配置里是个坏值时按 {@link #DEFAULT_POINTER_SPEED} 处理
     */
    public int getPointerSpeed() {
        return getInt(SettingKeys.GlobalPointerSpeed, DEFAULT_POINTER_SPEED);
    }

    /**
     * 触摸屏上的鼠标控件是否按屏幕像素换算位移。
     *
     * <p>打开时手指在屏幕上的位移与指针在屏幕上的位移等量（物理鼠标的手感）；
     * 关闭时手指位移直接作为容器输出像素的位移，与旧版本一致。</p>
     *
     * @return true 表示按屏幕像素换算；配置里是坏值时按「关」处理
     */
    public boolean isPointerScreenPixelsEnabled() {
        return getBool(SettingKeys.GlobalPointerScreenPixels, false);
    }

    /**
     * 虚拟按键的总透明度（百分比），0~100。
     *
     * <p>全局一份，所有方案共用；各控件自己的透明度是相对它的倍率。</p>
     *
     * @return 百分比；配置里是坏值时按 {@link #DEFAULT_OVERLAY_OPACITY} 处理
     */
    public int getOverlayOpacity() {
        return getInt(SettingKeys.GlobalOverlayOpacity, DEFAULT_OVERLAY_OPACITY);
    }

    /**
     * 设定总透明度并落盘。
     *
     * @param opacity 百分比，会被夹到 0~100
     */
    public void setOverlayOpacity(int opacity) {
        int clamped = Math.clamp(opacity, 0, 100);
        config.getGlobal().set(SettingKeys.GlobalOverlayOpacity.key(),
                new ConfigPrimitive(clamped));
        try {
            config.getGlobal().save(path);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save overlay opacity.", e);
        }
    }


    /**
     * 是否自动弹出输入法（容器里的光标落进输入框时）。
     *
     * @return true 表示自动弹；配置里是坏值时按「关」处理
     */
    public boolean isAutoImeEnabled() {
        return getBool(SettingKeys.GlobalAutoIme, false);
    }

    /**
     * 是否与安卓共享容器里的文本剪贴板。
     *
     * <p>决定合成器要不要发布 zwlr_data_control_manager_v1，必须在建合成器之前定好。</p>
     *
     * <p>这里的兜底值要与 {@link SettingKeys#GlobalClipboardShare} 的默认值一致（都是关），
     * 否则「没配过」与「配成关」会走出两种结果。</p>
     *
     * @return true 表示共享；读不到时按「关」处理
     */
    public boolean isClipboardShareEnabled() {
        return getBool(SettingKeys.GlobalClipboardShare, false);
    }

    /**
     * 读一个布尔设置项：先查配置文件，再查默认值，类型不对就当没配过走兜底。
     *
     * <p>与 {@link #getInt} 同一个理由——这些值在启动流程里被读，抛出去就是容器进不去。</p>
     */
    private boolean getBool(@NonNull SettingKeys key, boolean defaultValue) {
        ConfigElement element = config.getGlobal().get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        if (!(element instanceof ConfigPrimitive primitive) || !primitive.isBool())
            return defaultValue;
        return primitive.getAsBool();
    }

    /**
     * 读一个整数设置项。
     *
     * @param key          设置项键
     * @param defaultValue 读不到或解析不了时用的值
     * @return 值
     */
    private int getInt(@NonNull SettingKeys key, int defaultValue) {
        ConfigElement element = config.getGlobal().get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        if (!(element instanceof ConfigPrimitive primitive))
            return defaultValue;

        /* 按类型取，不要借 getString() 再解析。滑块的 IntegerElementCreator 存进
         * 去的是 int，而 ConfigPrimitive.getAsString() 对非字符串直接抛
         * IllegalStateException("Not a string: 16") —— 上一版光标大小就是这么把
         * 容器拦在门外的：getCursorSize() 在启动流程里被调用，异常冒到
         * onLaunchFailed，弹窗里就是那句 "Not a string: 16"。
         * 字符串那支留着兼容早先写进去的老值。 */
        if (primitive.isInt())
            return primitive.getAsInt();
        if (primitive.isFloat())
            return (int) primitive.getAsFloat();
        if (primitive.isString()) {
            String value = primitive.getAsString().trim();
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                Log.w(TAG, "Bad integer for " + key.key() + ": \"" + value + "\"", e);
            }
        }
        return defaultValue;
    }

    /**
     * 读一个字符串设置项：先查配置文件，查不到再查默认值。
     * <p>
     * 只有真正存成字符串的键才返回非 null；类型不符（比如老配置里把开关存成了
     * 布尔）一律当「没配过」，由调用方兜底。不抛异常是硬要求：这些方法都在启动
     * 流程里被调用，抛出去就是整台容器进不去。
     * </p>
     *
     * @param key 设置项键
     * @return 值；两处都没有这个键、或者类型不是字符串时返回 null
     */
    @Nullable
    private String getString(@NonNull SettingKeys key) {
        ConfigElement element = config.getGlobal().get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        if (!(element instanceof ConfigPrimitive primitive) || !primitive.isString())
            return null;
        return primitive.getAsString();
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
