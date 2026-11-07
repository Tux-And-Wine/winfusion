package com.winfusion.core.wallpaper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.R;
import com.winfusion.core.image.bmp.BMPEncoder;
import com.winfusion.core.registry.Registry;
import com.winfusion.core.registry.RegistryItemContext;
import com.winfusion.core.registry.RegistryKey;
import com.winfusion.core.registry.RegistryKeys;
import com.winfusion.core.registry.data.DataType;
import com.winfusion.core.registry.data.RegistryData;
import com.winfusion.core.registry.data.StringData;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.registry.parser.WineRegParser;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.Rootfs;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Wine 桌面主题与壁纸管理器。
 * <p>
 * Wine 的桌面壁纸只能通过 {@code HKCU\Control Panel\Desktop\Wallpaper} 指定一个 BMP 文件，
 * 主题配色通过 {@code HKCU\Control Panel\Colors} 指定。本类负责：
 * </p>
 * <ul>
 *     <li>用户选择的图片（PNG/JPEG）与内置默认壁纸（drawable 里的 PNG）都在运行时
 *     缩放并转成 24 位 BMP；</li>
 *     <li>把壁纸和配色写入容器的 {@code user.reg}；</li>
 *     <li>用容器 home 下的 {@code .cache/wallpaper.bmp} 作为 Wine 读取的壁纸文件。</li>
 * </ul>
 * <p>
 * 主题参数以字符串形式保存在容器设置中，格式为
 * {@code THEME,BackgroundType,#RRGGBB,stamp}，其中 {@code stamp} 为用户壁纸的
 * 最后修改时间（0 表示使用内置默认壁纸），用于选择图片来源。
 * 每次启动都会重新生成 BMP 并写入注册表，不做缓存。
 * </p>
 */
public final class WineThemeManager {

    public enum Theme { LIGHT, DARK }

    public enum BackgroundType { IMAGE, COLOR }

    /** 默认主题：浅色 + 图片背景 + WinFusion 品牌色。 */
    public static final String DEFAULT_DESKTOP_THEME =
            Theme.LIGHT + "," + BackgroundType.IMAGE + ",#448AFF,0";

    /** 内置默认壁纸（drawable 资源中的 PNG）。 */
    private static final int DEFAULT_WALLPAPER_RES = R.drawable.wallpaper;
    private static final String USER_WALLPAPER_FILE_NAME = "wallpaper.png";
    private static final String WALLPAPER_BMP_NAME = "wallpaper.bmp";

    /** 生成的壁纸最大高度，避免大图占用过多内存。 */
    private static final int MAX_WALLPAPER_HEIGHT = 720;

    private static final String DESKTOP_KEY = "Control Panel\\Desktop";
    private static final String COLORS_KEY = "Control Panel\\Colors";
    private static final String WALLPAPER_VALUE = "Wallpaper";
    private static final String BACKGROUND_VALUE = "Background";

    private WineThemeManager() {
    }

    /**
     * 桌面主题信息。
     */
    public static class ThemeInfo {
        public final Theme theme;
        public final BackgroundType backgroundType;
        public final int backgroundColor;
        public final long stamp;

        public ThemeInfo(@NonNull String value) {
            String[] values = value.split(",");
            Theme parsedTheme = Theme.LIGHT;
            BackgroundType parsedType = BackgroundType.IMAGE;
            int parsedColor = Color.parseColor("#448AFF");
            long parsedStamp = 0;

            if (values.length >= 1) {
                try {
                    parsedTheme = Theme.valueOf(values[0].trim());
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (values.length >= 2) {
                try {
                    parsedType = BackgroundType.valueOf(values[1].trim());
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (values.length >= 3) {
                try {
                    parsedColor = Color.parseColor(values[2].trim());
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (values.length >= 4) {
                try {
                    parsedStamp = Long.parseLong(values[3].trim());
                } catch (NumberFormatException ignored) {
                }
            }

            theme = parsedTheme;
            backgroundType = parsedType;
            backgroundColor = parsedColor;
            stamp = parsedStamp;
        }

        public ThemeInfo(@NonNull Theme theme, @NonNull BackgroundType backgroundType,
                         int backgroundColor, long stamp) {
            this.theme = theme;
            this.backgroundType = backgroundType;
            this.backgroundColor = backgroundColor;
            this.stamp = stamp;
        }

        @NonNull
        public String serialize() {
            return theme + "," + backgroundType + ","
                    + String.format("#%06X", 0xFFFFFF & backgroundColor) + "," + stamp;
        }
    }

    /**
     * 获取用户自定义壁纸文件（PNG，全局共享）。
     */
    @NonNull
    public static File getUserWallpaperFile(@NonNull Context context) {
        return Rootfs.INSTANCE.getFilesDir().resolve(USER_WALLPAPER_FILE_NAME).toFile();
    }

    /**
     * 解码当前生效的壁纸（预览用）：用户选过图片就解码用户的那张，否则用内置默认壁纸。
     *
     * <p>与 {@link #applyTheme} 里的取法一致：用户壁纸文件存在且能解码就用它，
     * 失败回退内置 {@code R.drawable.wallpaper}。这里不解 BMP、不缩放 —— 只是给
     * 预览界面显示用的原图。</p>
     *
     * @param context 上下文，用于读内置壁纸资源
     * @return 壁纸位图；连内置资源都读不到时返回 {@code null}
     */
    @Nullable
    public static Bitmap decodeWallpaperForPreview(@NonNull Context context) {
        File userWallpaper = getUserWallpaperFile(context);
        if (userWallpaper.isFile()) {
            Bitmap bitmap = BitmapFactory.decodeFile(userWallpaper.getPath());
            if (bitmap != null)
                return bitmap;
        }
        return decodeDefaultWallpaper(context);
    }

    /**
     * 应用桌面主题：生成 BMP 壁纸（图片背景时）并写入注册表。
     * <p>
     * 每次启动都会重新生成壁纸并写入注册表，不做任何缓存，
     * 避免缓存把丢失的写入永久锁死。
     * </p>
     *
     * @param context   上下文，用于读取内置默认壁纸资源
     * @param container 目标容器
     * @param value     主题设置字符串
     * @throws IOException 读写壁纸或注册表失败
     */
    public static void apply(@NonNull Context context, @NonNull Container container,
                             @NonNull String value) throws IOException {
        ThemeInfo info = new ThemeInfo(value);

        Path cacheDir = container.getCacheDir();
        Files.createDirectories(cacheDir);
        Path wallpaperBmp = cacheDir.resolve(WALLPAPER_BMP_NAME);
        Path userReg = container.getRegistryPath(WineRegExporter.RegType.User);

        String wallpaperPath = wallpaperBmp.toAbsolutePath().toString();

        if (info.backgroundType == BackgroundType.IMAGE)
            createWallpaperBmp(context, info, wallpaperBmp);

        if (Files.isRegularFile(userReg)) {
            try {
                applyRegistry(userReg, info, wallpaperPath);
            } catch (RegistryException e) {
                throw new IOException("Failed to apply desktop theme registry.", e);
            }
        }
    }

    private static void createWallpaperBmp(@NonNull Context context, @NonNull ThemeInfo info,
                                           @NonNull Path wallpaperBmp) throws IOException {
        Bitmap bitmap = null;

        if (info.stamp > 0) {
            File userWallpaper = getUserWallpaperFile(context);
            if (userWallpaper.isFile())
                bitmap = BitmapFactory.decodeFile(userWallpaper.getPath());
        }
        if (bitmap == null)
            bitmap = decodeDefaultWallpaper(context);
        if (bitmap == null)
            throw new IOException("Failed to decode wallpaper source image.");

        Bitmap scaled = scaleToHeight(bitmap, MAX_WALLPAPER_HEIGHT);
        boolean ok = BMPEncoder.encode(scaled, wallpaperBmp.toFile());
        if (scaled != bitmap)
            scaled.recycle();
        bitmap.recycle();
        if (!ok)
            throw new IOException("Failed to encode wallpaper BMP.");
    }

    /**
     * 解码内置默认壁纸（drawable 资源中的 PNG）。
     */
    @Nullable
    private static Bitmap decodeDefaultWallpaper(@NonNull Context context) {
        return BitmapFactory.decodeResource(context.getResources(), DEFAULT_WALLPAPER_RES);
    }

    @NonNull
    private static Bitmap scaleToHeight(@NonNull Bitmap source, int maxHeight) {
        int width = source.getWidth();
        int height = source.getHeight();
        if (height <= maxHeight)
            return source;

        int targetWidth = Math.max(1, Math.round((float) width * maxHeight / height));
        return Bitmap.createScaledBitmap(source, targetWidth, maxHeight, true);
    }

    private static void applyRegistry(@NonNull Path userReg, @NonNull ThemeInfo info,
                                      @NonNull String wallpaperPath)
            throws IOException, RegistryException {
        Registry registry = new WineRegParser().parse(userReg, StandardCharsets.UTF_8);
        boolean changed = false;

        RegistryKey desktopKey = RegistryKeys.getHkeyCurrentUser().resolve(DESKTOP_KEY);
        RegistryItemContext desktopContext = registry.getItemContext(desktopKey);
        if (desktopContext == null)
            desktopContext = registry.createItem(desktopKey);

        if (info.backgroundType == BackgroundType.IMAGE) {
            changed |= setStringValue(desktopContext, WALLPAPER_VALUE, wallpaperPath);
        } else if (desktopContext.hasValue(WALLPAPER_VALUE)) {
            desktopContext.deleteValue(WALLPAPER_VALUE);
            changed = true;
        }

        RegistryKey colorsKey = RegistryKeys.getHkeyCurrentUser().resolve(COLORS_KEY);
        RegistryItemContext colorsContext = registry.getItemContext(colorsKey);
        if (colorsContext == null)
            colorsContext = registry.createItem(colorsKey);

        Map<String, String> colors = buildColors(info);
        for (Map.Entry<String, String> entry : colors.entrySet())
            changed |= setStringValue(colorsContext, entry.getKey(), entry.getValue());

        if (changed)
            new WineRegExporter(registry).export(userReg, WineRegExporter.RegType.User);
    }

    private static boolean setStringValue(@NonNull RegistryItemContext context,
                                          @NonNull String name, @NonNull String value) {
        String current = getStringValue(context, name);
        if (value.equals(current))
            return false;
        context.putValue(name, new StringData(value));
        return true;
    }

    @Nullable
    private static String getStringValue(@NonNull RegistryItemContext context,
                                         @NonNull String name) {
        RegistryData data = context.getValue(name);
        return data != null && data.isData(DataType.REG_SZ)
                ? data.getAsString().getString() : null;
    }

    @NonNull
    private static Map<String, String> buildColors(@NonNull ThemeInfo info) {
        Map<String, String> colors = new LinkedHashMap<>();
        String background = Color.red(info.backgroundColor) + " "
                + Color.green(info.backgroundColor) + " "
                + Color.blue(info.backgroundColor);

        if (info.theme == Theme.LIGHT) {
            colors.put("ActiveBorder", "245 245 245");
            colors.put("ActiveTitle", "96 125 139");
            colors.put(BACKGROUND_VALUE, background);
            colors.put("ButtonAlternateFace", "245 245 245");
            colors.put("ButtonDkShadow", "158 158 158");
            colors.put("ButtonFace", "245 245 245");
            colors.put("ButtonHilight", "224 224 224");
            colors.put("ButtonLight", "255 255 255");
            colors.put("ButtonShadow", "158 158 158");
            colors.put("ButtonText", "0 0 0");
            colors.put("GradientActiveTitle", "96 125 139");
            colors.put("GradientInactiveTitle", "117 117 117");
            colors.put("GrayText", "158 158 158");
            colors.put("Hilight", "2 136 209");
            colors.put("HilightText", "255 255 255");
            colors.put("HotTrackingColor", "2 136 209");
            colors.put("InactiveBorder", "255 255 255");
            colors.put("InactiveTitle", "117 117 117");
            colors.put("InactiveTitleText", "200 200 200");
            colors.put("InfoText", "0 0 0");
            colors.put("InfoWindow", "255 255 255");
            colors.put("Menu", "245 245 245");
            colors.put("MenuBar", "245 245 245");
            colors.put("MenuHilight", "2 136 209");
            colors.put("MenuText", "0 0 0");
            colors.put("Scrollbar", "245 245 245");
            colors.put("TitleText", "255 255 255");
            colors.put("Window", "245 245 245");
            colors.put("WindowFrame", "158 158 158");
            colors.put("WindowText", "0 0 0");
        } else {
            colors.put("ActiveBorder", "48 48 48");
            colors.put("ActiveTitle", "33 33 33");
            colors.put(BACKGROUND_VALUE, background);
            colors.put("ButtonAlternateFace", "33 33 33");
            colors.put("ButtonDkShadow", "0 0 0");
            colors.put("ButtonFace", "33 33 33");
            colors.put("ButtonHilight", "48 48 48");
            colors.put("ButtonLight", "48 48 48");
            colors.put("ButtonShadow", "0 0 0");
            colors.put("ButtonText", "255 255 255");
            colors.put("GradientActiveTitle", "33 33 33");
            colors.put("GradientInactiveTitle", "33 33 33");
            colors.put("GrayText", "117 117 117");
            colors.put("Hilight", "2 136 209");
            colors.put("HilightText", "255 255 255");
            colors.put("HotTrackingColor", "2 136 209");
            colors.put("InactiveBorder", "48 48 48");
            colors.put("InactiveTitle", "33 33 33");
            colors.put("InactiveTitleText", "117 117 117");
            colors.put("InfoText", "255 255 255");
            colors.put("InfoWindow", "255 255 255");
            colors.put("Menu", "33 33 33");
            colors.put("MenuBar", "48 48 48");
            colors.put("MenuHilight", "2 136 209");
            colors.put("MenuText", "255 255 255");
            colors.put("Scrollbar", "48 48 48");
            colors.put("TitleText", "255 255 255");
            colors.put("Window", "48 48 48");
            colors.put("WindowFrame", "0 0 0");
            colors.put("WindowText", "255 255 255");
        }
        return colors;
    }
}
