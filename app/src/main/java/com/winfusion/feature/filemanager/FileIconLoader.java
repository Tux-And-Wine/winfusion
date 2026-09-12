package com.winfusion.feature.filemanager;

import android.graphics.Bitmap;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.env.DrivePaths;
import com.winfusion.core.image.ico.IconDecoder;
import com.winfusion.core.image.ico.exception.BadIconFormatException;
import com.winfusion.core.mslink.ShellLink;
import com.winfusion.core.mslink.ShellLinkParser;
import com.winfusion.core.mslink.ShellLinkPathResolver;
import com.winfusion.core.mslink.exception.ShellLinkException;
import com.winfusion.core.pe.IconParser;
import com.winfusion.core.pe.exception.BadPEFormatException;
import com.winfusion.core.pe.exception.IconNotFoundException;
import com.winfusion.feature.manager.Container;
import com.winfusion.utils.BitmapUtils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 文件管理器的文件图标加载器。
 * <p>
 * 从 exe / dll / ico / lnk 中提取图标并缓存；提取失败时由调用方回退到默认图标。
 * 采用 LRU 缓存避免 RecyclerView 滚动时反复解析。
 * </p>
 */
public final class FileIconLoader {

    private static final int CACHE_SIZE = 128;
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(CACHE_SIZE);

    private FileIconLoader() {
    }

    /**
     * 同步加载指定文件的图标。
     * <p>必须在后台线程调用。</p>
     *
     * @param file      文件条目
     * @param container 容器对象（解析 lnk 目标用）
     * @return 图标；无法提取时返回 null
     */
    @Nullable
    public static Bitmap load(@NonNull FileInfoModel file, @NonNull Container container) {
        String key = file.getPath().toString();
        Bitmap cached = CACHE.get(key);
        if (cached != null)
            return cached;

        Bitmap bitmap = loadInternal(file, container);
        if (bitmap != null)
            CACHE.put(key, bitmap);
        return bitmap;
    }

    @Nullable
    private static Bitmap loadInternal(@NonNull FileInfoModel file, @NonNull Container container) {
        String extension = extensionOf(file.getName());
        return switch (extension) {
            case "exe", "dll" -> loadFromPE(file.getPath());
            case "ico" -> loadFromIco(file.getPath());
            case "lnk" -> loadFromLnk(file.getPath(), container);
            default -> null;
        };
    }

    @Nullable
    private static Bitmap loadFromPE(@NonNull Path path) {
        try {
            ByteBuffer buffer = IconParser.parseMainIconFromPE(path);
            return decodeIcon(buffer);
        } catch (IconNotFoundException | BadPEFormatException e) {
            return null;
        }
    }

    @Nullable
    private static Bitmap loadFromIco(@NonNull Path path) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            return decodeIcon(ByteBuffer.wrap(bytes));
        } catch (IOException e) {
            return null;
        }
    }

    @Nullable
    private static Bitmap loadFromLnk(@NonNull Path path, @NonNull Container container) {
        ShellLink link;
        try {
            link = ShellLinkParser.parse(path.toFile(), null);
        } catch (IOException | ShellLinkException e) {
            return null;
        }

        String target = ShellLinkPathResolver.resolveIconLocation(link);
        if (target == null || target.isEmpty())
            target = ShellLinkPathResolver.resolveTargetPath(link);
        if (target == null || target.isEmpty())
            return null;

        // 图标位置可能形如 "C:\app\app.exe,-101" 或 "C:\app\icon.ico,0"，剥离索引
        target = stripIconIndex(target);

        Path targetPath = DrivePaths.toUnixPath(container, target);
        if (targetPath == null || !Files.isRegularFile(targetPath))
            return null;

        String extension = extensionOf(targetPath.getFileName().toString());
        if (extension.equals("ico"))
            return loadFromIco(targetPath);
        if (extension.equals("exe") || extension.equals("dll"))
            return loadFromPE(targetPath);
        return null;
    }

    /**
     * 剥离图标位置尾部的 {@code ,<索引>}，同时去掉可能存在的引号。
     */
    @NonNull
    private static String stripIconIndex(@NonNull String target) {
        String value = target.trim();
        if (value.startsWith("\"") && value.endsWith("\""))
            value = value.substring(1, value.length() - 1);

        int comma = value.lastIndexOf(',');
        if (comma < 0)
            return value;

        String suffix = value.substring(comma + 1).trim();
        if (suffix.startsWith("-"))
            suffix = suffix.substring(1);
        if (suffix.isEmpty())
            return value.substring(0, comma).trim();

        for (int i = 0; i < suffix.length(); i++) {
            if (!Character.isDigit(suffix.charAt(i)))
                return value;
        }
        return value.substring(0, comma).trim();
    }

    @Nullable
    private static Bitmap decodeIcon(@NonNull ByteBuffer buffer) {
        try {
            List<Bitmap> bitmaps = IconDecoder.parseBitmapsFromIcon(buffer);
            return BitmapUtils.getBestBitmap(bitmaps);
        } catch (BadIconFormatException e) {
            return null;
        }
    }

    /**
     * 取文件扩展名（小写，不含点）；无扩展名时返回空串。
     */
    @NonNull
    private static String extensionOf(@NonNull String name) {
        int index = name.lastIndexOf('.');
        if (index < 0 || index == name.length() - 1)
            return "";
        return name.substring(index + 1).toLowerCase(Locale.ENGLISH);
    }
}
