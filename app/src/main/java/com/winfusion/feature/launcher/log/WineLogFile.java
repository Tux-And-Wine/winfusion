package com.winfusion.feature.launcher.log;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;

/**
 * 容器日志文件工具类。
 * <p>
 * 日志写入 {@code /sdcard/Download/WinFusion/} 目录：
 * <ul>
 *     <li>{@code wine_logs.txt} - 容器运行时的实时日志</li>
 *     <li>{@code output_logs.txt} - 从日志弹窗导出的完整日志</li>
 * </ul>
 * Android 10+ 通过 MediaStore 写入（含 IS_PENDING 可见性处理），失败时回退直写；
 * Android 9 及以下直接写文件。
 * </p>
 */
public final class WineLogFile {

    private static final String TAG = "WineLogFile";

    public static final String DIRECTORY_NAME = "WinFusion";
    public static final String LOG_FILE_NAME = "wine_logs.txt";
    public static final String OUTPUT_FILE_NAME = "output_logs.txt";
    public static final String WINEBOOT_LOG_FILE_NAME = "wineboot_log.txt";

    private WineLogFile() {
    }

    /**
     * 以覆盖写入方式打开日志文件的输出流。
     * 文件不存在时自动创建。
     *
     * @param context  上下文
     * @param fileName 文件名
     * @return 输出流
     * @throws IOException 如果打开失败
     */
    @NonNull
    public static OutputStream openTruncated(@NonNull Context context, @NonNull String fileName)
            throws IOException {
        // 优先使用适合当前系统的写路径，失败时回退到另一种，尽量保证文件能被创建
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return openMediaStore(context, fileName);
            } catch (IOException | RuntimeException first) {
                try {
                    return openDirect(fileName);
                } catch (IOException | RuntimeException second) {
                    first.addSuppressed(second);
                    throw new IOException("Failed to open log file via MediaStore and direct: "
                            + fileName, first);
                }
            }
        }
        try {
            return openDirect(fileName);
        } catch (IOException | RuntimeException first) {
            try {
                return openMediaStore(context, fileName);
            } catch (IOException | RuntimeException second) {
                first.addSuppressed(second);
                throw new IOException("Failed to open log file via direct and MediaStore: "
                        + fileName, first);
            }
        }
    }

    @SuppressWarnings("deprecation")
    @NonNull
    private static OutputStream openDirect(@NonNull String fileName) throws IOException {
        Path directory = Paths.get(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        .getAbsolutePath(), DIRECTORY_NAME);
        Files.createDirectories(directory);
        return Files.newOutputStream(directory.resolve(fileName),
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    @SuppressWarnings("NewApi")
    @NonNull
    private static OutputStream openMediaStore(@NonNull Context context, @NonNull String fileName)
            throws IOException {
        // 不设置 IS_PENDING：否则运行期间文件会显示为 .pending-xxx 临时名，
        // 直接以正式文件名写入（每次启动覆盖），保证实时可见可读。
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = findOrCreate(resolver, collection, fileName);
        OutputStream output = resolver.openOutputStream(uri, "wt");
        if (output == null)
            throw new IOException("Failed to open log file: " + fileName);
        return output;
    }

    @NonNull
    private static Uri findOrCreate(@NonNull ContentResolver resolver, @NonNull Uri collection,
                                    @NonNull String fileName) throws IOException {
        try (Cursor cursor = resolver.query(collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{fileName}, null)) {
            if (cursor != null && cursor.moveToFirst())
                return ContentUris.withAppendedId(collection, cursor.getLong(0));
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + DIRECTORY_NAME);
        Uri uri = resolver.insert(collection, values);
        if (uri == null)
            throw new IOException("Failed to create log file: " + fileName);
        return uri;
    }
}
