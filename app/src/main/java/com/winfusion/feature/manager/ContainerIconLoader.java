package com.winfusion.feature.manager;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.image.ico.IconDecoder;
import com.winfusion.core.image.ico.exception.BadIconFormatException;
import com.winfusion.core.pe.IconParser;
import com.winfusion.core.pe.exception.BadPEFormatException;
import com.winfusion.core.pe.exception.IconNotFoundException;
import com.winfusion.utils.BitmapUtils;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 容器的图标加载器类，用于管理以及按需加载容器的自定义图标。
 * <p>
 * 容器本身没有可提取图标的目标文件，因此图标来源只有两个：用户从图库选择的
 * 图片，以及用户指定的 exe/dll/ico 文件。图标统一缓存为
 * {@code icons/<uuid>.png}，删除该缓存即恢复默认图标。
 * </p>
 */
public final class ContainerIconLoader {

    private static final String ICON_SUFFIX = ".png";
    private static final String TAG = "ContainerIconLoader";

    private final Container container;
    private Bitmap bitmap;

    ContainerIconLoader(@NonNull Container container) {
        this.container = container;
    }

    /**
     * 获取图标的点阵图对象。
     * 优先返回已缓存的点阵图对象，如果没有缓存，则会尝试从缓存文件加载。
     *
     * @return 点阵图对象；没有自定义图标时返回 null
     */
    @Nullable
    public synchronized Bitmap getIcon() {
        return bitmap == null ? loadIcon() : bitmap;
    }

    /**
     * 从缓存文件加载并返回图标的点阵图对象。
     *
     * @return 点阵图对象；没有自定义图标时返回 null
     */
    @Nullable
    public synchronized Bitmap loadIcon() {
        bitmap = loadIconFromCache();
        return bitmap;
    }

    /**
     * 把图库中选择的图片设置为容器图标。
     *
     * @param uri     图片的 uri
     * @param context 上下文对象
     * @return 设置成功则返回 true，否则返回 false
     */
    public synchronized boolean setIcon(@NonNull Uri uri, @NonNull Context context) {
        Bitmap bitmap;
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
            if (inputStream == null)
                return false;
            bitmap = BitmapFactory.decodeStream(inputStream);
            if (bitmap == null)
                return false;
        } catch (IOException e) {
            Log.e(TAG, "Failed to read icon from uri.", e);
            return false;
        }

        if (!saveBitmapToCacheFile(bitmap))
            return false;

        this.bitmap = bitmap;
        return true;
    }

    /**
     * 从 exe / dll / ico 文件中提取图标并设置为容器图标。
     *
     * @param file 图标来源文件
     * @return 提取并设置成功则返回 true，否则返回 false
     */
    public synchronized boolean setIconFromFile(@NonNull Path file) {
        Bitmap icon = decodeIconFromFile(file);
        if (icon == null)
            return false;
        if (!saveBitmapToCacheFile(icon))
            return false;

        this.bitmap = icon;
        return true;
    }

    /**
     * 导出图标到 {@code /sdcard/downloads/winfusion/xxx.png} 文件。
     *
     * @return 如果缓存文件存在且导出成功，则返回目标文件路径，否则返回 null
     */
    @Nullable
    public Path exportIcon() {
        Path imagePath = getIconCacheFile();
        if (!Files.isRegularFile(imagePath))
            return null;

        Path targetPath = FileUtils.getStoragePath("icon", ICON_SUFFIX);
        try {
            Files.copy(imagePath, targetPath);
        } catch (IOException e) {
            return null;
        }

        return targetPath;
    }

    /**
     * 删除容器的自定义图标缓存，恢复默认图标。
     */
    public synchronized void deleteIcon() {
        Path imagePath = getIconCacheFile();
        bitmap = null;
        if (!Files.isRegularFile(imagePath))
            return;
        try {
            Files.delete(imagePath);
        } catch (IOException e) {
            Log.e(TAG, "Failed to delete cached icon file.", e);
        }
    }

    /**
     * 获取容器图标缓存文件的路径。
     *
     * @return 图标缓存文件的路径
     */
    @NonNull
    public Path getIconCacheFile() {
        return container.getIconDir().resolve(container.getUUID() + ICON_SUFFIX);
    }

    @Nullable
    private Bitmap loadIconFromCache() {
        Path imagePath = getIconCacheFile();
        if (!Files.isRegularFile(imagePath))
            return null;
        return BitmapFactory.decodeFile(imagePath.toString());
    }

    private boolean saveBitmapToCacheFile(@NonNull Bitmap bitmap) {
        try {
            FileUtils.checkDirectory(container.getIconDir());
        } catch (IOException e) {
            Log.e(TAG, "Failed to create icon dir.", e);
            return false;
        }
        try (OutputStream outputStream = Files.newOutputStream(getIconCacheFile())) {
            return bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream);
        } catch (IOException e) {
            Log.e(TAG, "Failed to save icon cache.", e);
            return false;
        }
    }

    /**
     * 根据扩展名从 ico 或 PE 文件中解码出最佳尺寸的图标。
     */
    @Nullable
    private static Bitmap decodeIconFromFile(@NonNull Path file) {
        if (!Files.isRegularFile(file))
            return null;

        String extension = extensionOf(file.getFileName().toString());
        if (extension.equals("ico"))
            return decodeIcon(readIconBuffer(file));
        if (extension.equals("exe") || extension.equals("dll"))
            return decodeIcon(parsePeIcon(file));
        return null;
    }

    @Nullable
    private static ByteBuffer readIconBuffer(@NonNull Path file) {
        try {
            return ByteBuffer.wrap(Files.readAllBytes(file));
        } catch (IOException e) {
            return null;
        }
    }

    @Nullable
    private static ByteBuffer parsePeIcon(@NonNull Path file) {
        try {
            return IconParser.parseMainIconFromPE(file);
        } catch (IconNotFoundException | BadPEFormatException e) {
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeIcon(@Nullable ByteBuffer buffer) {
        if (buffer == null)
            return null;
        try {
            List<Bitmap> bitmaps = IconDecoder.parseBitmapsFromIcon(buffer);
            return BitmapUtils.getBestBitmap(bitmaps);
        } catch (BadIconFormatException e) {
            return null;
        }
    }

    @NonNull
    private static String extensionOf(@NonNull String name) {
        int index = name.lastIndexOf('.');
        if (index < 0 || index == name.length() - 1)
            return "";
        return name.substring(index + 1).toLowerCase(Locale.ENGLISH);
    }
}
