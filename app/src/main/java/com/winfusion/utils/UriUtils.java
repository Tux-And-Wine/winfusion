package com.winfusion.utils;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;

/**
 * Uri 操作相关的工具类。
 */
public final class UriUtils {

    private UriUtils() {

    }

    /**
     * 复制 Uri 对应的文件到目的地位置。
     *
     * @param context     上下文对象
     * @param uri         Uri对象
     * @param destination 目的地位置
     * @throws IOException 如果打开 uri 时失败，或者复制过程中遇到读写错误
     */
    public static void copyFileFromUri(@NonNull Context context, @NonNull Uri uri,
                                       @NonNull Path destination) throws IOException {

        try (InputStream inputStream = context.getContentResolver().openInputStream(uri);
             OutputStream outputStream = new FileOutputStream(destination.toFile())) {

            if (inputStream == null)
                throw new FileNotFoundException("Failed to open uri: " + uri);

            byte[] buffer = new byte[4096];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1)
                outputStream.write(buffer, 0, bytesRead);

            outputStream.flush();
        }
    }

    /**
     * 获取 Uri 对象对应的文件名称。
     *
     * @param context 上下文对象
     * @param uri     Uri 对象
     * @return 如果 Uri 对象有 unix 路径，则返回文件名称，否则返回 null
     */
    @Nullable
    public static String getFileNameFromUri(@NonNull Context context, @NonNull Uri uri) {
        String fileName = getFileNameFromContentUri(context, uri);
        if (fileName == null)
            fileName = getFileNameFromFileUri(uri);
        return fileName;
    }

    @Nullable
    private static String getFileNameFromContentUri(@NonNull Context context, @NonNull Uri uri) {
        String fileName = null;
        Cursor cursor = context.getContentResolver().query(uri, null, null, null, null);
        if (cursor != null) {
            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (nameIndex != -1 && cursor.moveToFirst())
                fileName = cursor.getString(nameIndex);
            cursor.close();
        }
        return fileName;
    }

    @Nullable
    private static String getFileNameFromFileUri(@NonNull Uri uri) {
        String path = uri.getPath();
        if (path != null)
            return path.substring(path.lastIndexOf("/") + 1);
        return null;
    }

    /**
     * 将系统文件选择器返回的 Uri 解析为真实文件系统路径。
     * <p>
     * 支持 {@code file://}、外部存储（含 SD 卡）、下载、媒体等常见 Uri。
     * 对于无法解析为真实路径的 Uri（如云盘内容），返回 null，此时应提示用户手动输入。
     * </p>
     *
     * @param context 上下文对象
     * @param uri     Uri 对象
     * @return 真实路径，无法解析时返回 null
     */
    @SuppressWarnings("deprecation")
    @Nullable
    public static String getRealPathFromUri(@NonNull Context context, @NonNull Uri uri) {
        try {
            return resolveRealPath(context, uri);
        } catch (RuntimeException e) {
            /* Uri 的形态由系统文档提供方决定，穷举不了；而这条路跑在
             * ActivityResult 回调里，异常抛出去就是整页闪退。
             * 解不出来就按「无法解析」处理，让用户手动输入。 */
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    @Nullable
    private static String resolveRealPath(@NonNull Context context, @NonNull Uri uri) {
        String scheme = uri.getScheme();
        if (ContentResolver.SCHEME_FILE.equals(scheme))
            return uri.getPath();
        if (!ContentResolver.SCHEME_CONTENT.equals(scheme))
            return null;

        if (isExternalStorageDocument(uri)) {
            String docId = getDocumentId(uri);
            if (docId == null)
                return null;
            String[] split = docId.split(":", 2);
            String type = split.length > 0 ? split[0] : "";
            if ("primary".equalsIgnoreCase(type)) {
                String path = Environment.getExternalStorageDirectory().getAbsolutePath();
                if (split.length > 1 && !split[1].isEmpty())
                    path += File.separator + split[1];
                return path;
            }
            // 非主存储（SD 卡等）根目录
            if (split.length < 2 || split[1].isEmpty())
                return null;
            return File.separator + type + File.separator + split[1];
        }

        if (isDownloadsDocument(uri)) {
            String id = getDocumentId(uri);
            if (id != null) {
                try {
                    Uri contentUri = ContentUris.withAppendedId(
                            Uri.parse("content://downloads/public_downloads"), Long.parseLong(id));
                    String path = getDataColumn(context, contentUri, null, null);
                    if (path != null)
                        return path;
                } catch (NumberFormatException ignored) {
                }
            }
            return null;
        }

        if (isMediaDocument(uri)) {
            String docId = getDocumentId(uri);
            if (docId == null)
                return null;
            String[] split = docId.split(":", 2);
            String type = split.length > 0 ? split[0] : "";
            Uri contentUri = null;
            if ("image".equals(type))
                contentUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            else if ("video".equals(type))
                contentUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            else if ("audio".equals(type))
                contentUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            if (contentUri != null && split.length > 1) {
                String selection = MediaStore.MediaColumns._ID + "=?";
                String[] selectionArgs = {split[1]};
                return getDataColumn(context, contentUri, selection, selectionArgs);
            }
            return null;
        }

        return getDataColumn(context, uri, null, null);
    }

    /**
     * 查询 content Uri 对应的 {@code _data} 路径。
     *
     * @param context       上下文对象
     * @param uri           content Uri
     * @param selection     查询条件，可为 null
     * @param selectionArgs 查询参数，可为 null
     * @return 路径，查询不到时返回 null
     */
    @Nullable
    private static String getDataColumn(@NonNull Context context, @NonNull Uri uri,
                                        @Nullable String selection, @Nullable String[] selectionArgs) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{MediaStore.MediaColumns.DATA}, selection, selectionArgs, null);
            if (cursor != null && cursor.moveToFirst()) {
                int columnIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA);
                return cursor.getString(columnIndex);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null)
                cursor.close();
        }
        return null;
    }

    /**
     * 取文档 Uri 的文档 ID（形如 {@code primary:Download/1}）。
     * <p>
     * {@code ACTION_OPEN_DOCUMENT_TREE} 选目录返回的是「目录树」Uri
     * （形如 {@code content://com.android.externalstorage.documents/tree/primary%3ADownload}），
     * 它的文档 ID 只能用 {@link DocumentsContract#getTreeDocumentId(Uri)} 取；
     * 对这类 Uri 调 {@link DocumentsContract#getDocumentId(Uri)} 会直接抛
     * {@code IllegalArgumentException}（"Invalid URI: ..."）。
     * 两种形态都要认，取不到就返回 null，由调用方走「手动输入」。
     * </p>
     *
     * @param uri 文档 Uri 或目录树 Uri
     * @return 文档 ID；不是文档类 Uri 时返回 null
     */
    @Nullable
    private static String getDocumentId(@NonNull Uri uri) {
        try {
            if (DocumentsContract.isTreeUri(uri))
                return DocumentsContract.getTreeDocumentId(uri);
            return DocumentsContract.getDocumentId(uri);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isExternalStorageDocument(@NonNull Uri uri) {
        return "com.android.externalstorage.documents".equals(uri.getAuthority());
    }

    private static boolean isDownloadsDocument(@NonNull Uri uri) {
        return "com.android.providers.downloads.documents".equals(uri.getAuthority());
    }

    private static boolean isMediaDocument(@NonNull Uri uri) {
        return "com.android.providers.media.documents".equals(uri.getAuthority());
    }
}
