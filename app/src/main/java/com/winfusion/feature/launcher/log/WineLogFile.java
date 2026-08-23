package com.winfusion.feature.launcher.log;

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
 *     <li>{@code logs.txt} - 容器运行时的实时日志</li>
 *     <li>{@code output_logs.txt} - 从日志弹窗导出的完整日志</li>
 * </ul>
 * Android 10+ 通过 MediaStore 写入，Android 9 及以下直接写文件。
 * </p>
 */
public final class WineLogFile {

    public static final String DIRECTORY_NAME = "WinFusion";
    public static final String LOG_FILE_NAME = "logs.txt";
    public static final String OUTPUT_FILE_NAME = "output_logs.txt";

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
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
                return openDirect(fileName);
            return openMediaStore(context, fileName);
        } catch (SecurityException e) {
            throw new IOException("Permission denied to open log file: " + fileName, e);
        }
    }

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

    @NonNull
    private static OutputStream openMediaStore(@NonNull Context context, @NonNull String fileName)
            throws IOException {
        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = findOrCreate(context, collection, fileName);
        OutputStream output = context.getContentResolver().openOutputStream(uri, "wt");
        if (output == null)
            throw new IOException("Failed to open log file: " + fileName);
        return output;
    }

    @NonNull
    private static Uri findOrCreate(@NonNull Context context, @NonNull Uri collection,
                                    @NonNull String fileName) throws IOException {
        try (Cursor cursor = context.getContentResolver().query(collection,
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
        Uri uri = context.getContentResolver().insert(collection, values);
        if (uri == null)
            throw new IOException("Failed to create log file: " + fileName);
        return uri;
    }
}
