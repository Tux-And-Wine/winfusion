package com.winfusion.core.wallpaper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;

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
 *     按容器分辨率裁剪缩放并转成 24 位 BMP —— Wine 是直接铺满的，出图尺寸和桌面
 *     对不上就会被硬拉伸，所以这里按分辨率出图、多余部分居中裁掉；</li>
 *     <li>把壁纸和配色写入容器的 {@code user.reg}；</li>
 *     <li>用容器 home 下的 {@code .cache/wallpaper.bmp} 作为 Wine 读取的壁纸文件。</li>
 * </ul>
 * <p>
 * 主题参数以字符串形式保存在容器设置中，格式为
 * {@code THEME,BackgroundType,#RRGGBB,stamp}，其中 {@code stamp} 为用户壁纸的
 * 最后修改时间（0 表示使用内置默认壁纸），用于选择图片来源。
 * 每次启动都会重新生成 BMP 并写入注册表，不做缓存。
 * </p>
 * <p>
 * 配色之外还要管 {@code HKCU\Software\Microsoft\Windows\CurrentVersion\ThemeManager}：
 * wine 建前缀时默认 {@code ThemeActive=1} 并加载 {@code light.msstyles}，视觉样式会用它
 * 自己的颜色覆盖 {@code Control Panel\Colors}，深色配色调好了也看不见。所以只有
 * {@link Theme#LIGHT} 保留视觉样式，另外两档都把 {@code ThemeActive} 置 0，让控件退回
 * 经典绘制，直接使用 {@code Control Panel\Colors} 里的配色。
 * </p>
 */
public final class WineThemeManager {

    /**
     * 桌面配色主题。
     * <p>
     * {@link #LIGHT} / {@link #LIGHT_CLASSIC} / {@link #DARK} 依次对应
     * 「light.msstyles 浅色」「无主题浅色」「无主题深色」三档。{@code DARK} 是历史值，
     * 以前就代表深色，现在统一按「无主题深色」处理，老配置不用迁移。
     * </p>
     */
    public enum Theme { LIGHT, LIGHT_CLASSIC, DARK }

    public enum BackgroundType { IMAGE, COLOR }

    /** 默认主题：浅色 + 图片背景 + WinFusion 品牌色。 */
    public static final String DEFAULT_DESKTOP_THEME =
            Theme.LIGHT + "," + BackgroundType.IMAGE + ",#448AFF,0";

    /** 内置默认壁纸（drawable 资源中的 PNG）。 */
    private static final int DEFAULT_WALLPAPER_RES = R.drawable.wallpaper;
    private static final String USER_WALLPAPER_FILE_NAME = "wallpaper.png";
    private static final String WALLPAPER_BMP_NAME = "wallpaper.bmp";

    /**
     * 壁纸的像素上限（4K）。
     * <p>
     * BMP 是未压缩的，一张 4K 就是 24MB 文件，每次启动都要重写一遍、Wine 那边还要
     * 整张载入成位图；8K 直接翻到 100MB 文件、133MB 位图，纯属自找 OOM。所以超过
     * 4K 出图就按 4K 封顶，剩下的倍率交给 Wine 自己插值 —— 反正源图基本也提供不了
     * 更多细节。
     * </p>
     */
    private static final long MAX_WALLPAPER_PIXELS = 3840L * 2160L;

    /** 分辨率读不出来时按设置项的默认分辨率出图。 */
    private static final int FALLBACK_WALLPAPER_WIDTH = 1280;
    private static final int FALLBACK_WALLPAPER_HEIGHT = 720;

    private static final String DESKTOP_KEY = "Control Panel\\Desktop";
    private static final String COLORS_KEY = "Control Panel\\Colors";
    private static final String WALLPAPER_VALUE = "Wallpaper";
    private static final String BACKGROUND_VALUE = "Background";

    private static final String THEME_MANAGER_KEY =
            "Software\\Microsoft\\Windows\\CurrentVersion\\ThemeManager";
    private static final String THEME_ACTIVE_VALUE = "ThemeActive";
    private static final String THEME_DLL_VALUE = "DllName";
    private static final String THEME_COLOR_VALUE = "ColorName";
    private static final String THEME_SIZE_VALUE = "SizeName";

    /**
     * 前缀里 wine 自带的视觉样式路径（wine.inf 把它装在 {@code %windir%\resources\themes\light}）。
     * 启用的主题就必须指向它，不能沿用用户用 winecfg 换过的样式。
     */
    private static final String LIGHT_THEME_PATH =
            "C:\\windows\\resources\\themes\\light\\light.msstyles";
    private static final String LIGHT_THEME_COLOR = "Blue";
    private static final String LIGHT_THEME_SIZE = "NormalSize";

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
        return BitmapFactory.decodeResource(context.getResources(), DEFAULT_WALLPAPER_RES);
    }

    /**
     * 应用桌面主题：生成 BMP 壁纸（图片背景时）并写入注册表。
     * <p>
     * 每次启动都会重新生成壁纸并写入注册表，不做任何缓存，
     * 避免缓存把丢失的写入永久锁死。
     * </p>
     *
     * @param context    上下文，用于读取内置默认壁纸资源
     * @param container  目标容器
     * @param value      主题设置字符串
     * @param resolution 容器的桌面分辨率（{@code <width>x<height>}），壁纸按它出图
     * @throws IOException 读写壁纸或注册表失败
     */
    public static void apply(@NonNull Context context, @NonNull Container container,
                             @NonNull String value, @Nullable String resolution)
            throws IOException {
        ThemeInfo info = new ThemeInfo(value);

        Path cacheDir = container.getCacheDir();
        Files.createDirectories(cacheDir);
        Path wallpaperBmp = cacheDir.resolve(WALLPAPER_BMP_NAME);
        Path userReg = container.getRegistryPath(WineRegExporter.RegType.User);

        String wallpaperPath = wallpaperBmp.toAbsolutePath().toString();

        if (info.backgroundType == BackgroundType.IMAGE)
            createWallpaperBmp(context, info, wallpaperBmp, resolution);

        if (Files.isRegularFile(userReg)) {
            try {
                applyRegistry(userReg, info, wallpaperPath);
            } catch (RegistryException e) {
                throw new IOException("Failed to apply desktop theme registry.", e);
            }
        }
    }

    /**
     * 生成壁纸 BMP：按容器分辨率裁剪缩放。
     *
     * <p>Wine 把 {@code Wallpaper} 指向的图按桌面尺寸直接铺满，不做等比缩放 ——
     * 给一张 1280x720 的图、桌面开 1920x1080，就是横竖各拉 1.5 倍，线条发虚；
     * 桌面开 4:3 而图是 16:9 时还会整体变形。所以这里不再按固定高度出图，
     * 而是按实际分辨率出图：先等比放大到能盖满，再居中裁掉多出来的部分
     * （cover + 居中裁剪），既不变形也不留边。</p>
     */
    private static void createWallpaperBmp(@NonNull Context context, @NonNull ThemeInfo info,
                                           @NonNull Path wallpaperBmp,
                                           @Nullable String resolution) throws IOException {
        // 先只读尺寸（不分配像素）：出图分辨率要拿它算出这张图到底能提供多少细节
        int[] size = resolveWallpaperSize(resolution);
        int targetWidth = size[0];
        int targetHeight = size[1];

        Bitmap source = decodeWallpaperSource(context, info, targetWidth, targetHeight);
        if (source == null)
            throw new IOException("Failed to decode wallpaper source image.");

        Bitmap output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888);
        try {
            float scale = Math.max((float) targetWidth / source.getWidth(),
                    (float) targetHeight / source.getHeight());
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate((targetWidth - source.getWidth() * scale) / 2f,
                    (targetHeight - source.getHeight() * scale) / 2f);

            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            new Canvas(output).drawBitmap(source, matrix, paint);
        } finally {
            source.recycle();
        }

        boolean ok = BMPEncoder.encode(output, wallpaperBmp.toFile());
        output.recycle();
        if (!ok)
            throw new IOException("Failed to encode wallpaper BMP.");
    }

    /**
     * 解码当前生效的壁纸源图，并按目标尺寸二次采样。
     *
     * <p>用户选的图可能是手机拍的几千万像素，直接整张解出来光位图就要几十 MB，
     * 而最终只会用到目标分辨率那么大 —— 先读尺寸算 {@code inSampleSize}，
     * 让解码结果刚好还能盖满目标尺寸即可。</p>
     */
    @Nullable
    private static Bitmap decodeWallpaperSource(@NonNull Context context,
                                                @NonNull ThemeInfo info,
                                                int targetWidth, int targetHeight) {
        if (info.stamp > 0) {
            File userWallpaper = getUserWallpaperFile(context);
            if (userWallpaper.isFile()) {
                Bitmap bitmap = decodeFileSampled(userWallpaper, targetWidth, targetHeight);
                if (bitmap != null)
                    return bitmap;
            }
        }
        return decodeResourceSampled(context, DEFAULT_WALLPAPER_RES, targetWidth, targetHeight);
    }

    @Nullable
    private static Bitmap decodeFileSampled(@NonNull File file,
                                            int targetWidth, int targetHeight) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
            return null;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight,
                targetWidth, targetHeight);
        return BitmapFactory.decodeFile(file.getPath(), options);
    }

    @Nullable
    private static Bitmap decodeResourceSampled(@NonNull Context context, int resId,
                                                int targetWidth, int targetHeight) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeResource(context.getResources(), resId, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
            return null;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight,
                targetWidth, targetHeight);
        return BitmapFactory.decodeResource(context.getResources(), resId, options);
    }

    /**
     * 求解码时能用的最大 2 的幂采样率：解码结果仍要能盖满目标尺寸。
     */
    private static int calculateInSampleSize(int sourceWidth, int sourceHeight,
                                             int targetWidth, int targetHeight) {
        int sampleSize = 1;
        while (sourceWidth / (sampleSize * 2) >= targetWidth
                && sourceHeight / (sampleSize * 2) >= targetHeight) {
            sampleSize *= 2;
        }
        return sampleSize;
    }

    /**
     * 算出壁纸 BMP 的出图尺寸。
     *
     * <p><b>必须正好等于桌面分辨率。</b>Wine 画壁纸时是按原尺寸居中贴上去的，不做任何
     * 缩放：图比桌面小，四周就会留出一圈 {@code Control Panel\Colors\Background} 的底色；
     * 图比桌面大就被裁掉。所以这里只按分辨率出图，超预算才收口。</p>
     *
     * <p>上限 {@link #MAX_WALLPAPER_PIXELS} 只用来兜住手填的极端值（8K 桌面 BMP 是
     * 100MB 文件、133MB 位图，Wine 那边也载不动）。2K / 2.5K / 4K 都在预算内，出图
     * 与桌面 1:1，不会有边框。</p>
     */
    @NonNull
    private static int[] resolveWallpaperSize(@Nullable String resolution) {
        int width = FALLBACK_WALLPAPER_WIDTH;
        int height = FALLBACK_WALLPAPER_HEIGHT;

        if (resolution != null) {
            String[] parts = resolution.trim().split("x");
            if (parts.length == 2) {
                try {
                    int parsedWidth = Integer.parseInt(parts[0].trim());
                    int parsedHeight = Integer.parseInt(parts[1].trim());
                    if (parsedWidth > 0 && parsedHeight > 0) {
                        width = parsedWidth;
                        height = parsedHeight;
                    }
                } catch (NumberFormatException ignored) {
                    // 配置被手改坏了就按默认分辨率出图，不该因为壁纸中断启动
                }
            }
        }

        long pixels = (long) width * height;
        if (pixels > MAX_WALLPAPER_PIXELS) {
            double factor = Math.sqrt((double) MAX_WALLPAPER_PIXELS / pixels);
            width = Math.max(1, (int) Math.round(width * factor));
            height = Math.max(1, (int) Math.round(height * factor));
        }
        return new int[]{width, height};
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

        changed |= applyThemeManager(registry, info);

        if (changed)
            new WineRegExporter(registry).export(userReg, WineRegExporter.RegType.User);
    }

    /**
     * 写入视觉样式开关。
     * <p>
     * {@link Theme#LIGHT} 启用 light.msstyles；其余两档只把 {@code ThemeActive} 置 0，
     * 让 wine 退回经典控件绘制，{@code Control Panel\Colors} 里的配色才会生效。
     * 非浅色档不动 {@code DllName}，切回浅色主题时还能直接复用。
     * </p>
     */
    private static boolean applyThemeManager(@NonNull Registry registry,
                                             @NonNull ThemeInfo info)
            throws RegistryException {
        RegistryKey themeManagerKey = RegistryKeys.getHkeyCurrentUser().resolve(THEME_MANAGER_KEY);
        RegistryItemContext context = registry.getItemContext(themeManagerKey);
        if (context == null)
            context = registry.createItem(themeManagerKey);

        boolean themed = info.theme == Theme.LIGHT;
        boolean changed = setStringValue(context, THEME_ACTIVE_VALUE, themed ? "1" : "0");
        if (themed) {
            changed |= setStringValue(context, THEME_DLL_VALUE, LIGHT_THEME_PATH);
            changed |= setStringValue(context, THEME_COLOR_VALUE, LIGHT_THEME_COLOR);
            changed |= setStringValue(context, THEME_SIZE_VALUE, LIGHT_THEME_SIZE);
        }
        return changed;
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

        if (info.theme != Theme.DARK) {
            colors.put("ActiveBorder", "245 245 245");
            colors.put("ActiveTitle", "96 125 139");
            colors.put("AppWorkSpace", "128 128 128");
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
            colors.put("AppWorkSpace", "25 25 25");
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
