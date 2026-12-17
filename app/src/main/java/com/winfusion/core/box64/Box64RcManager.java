package com.winfusion.core.box64;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.UriUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 自定义 Box64 配置文件（box64rc）管理器。
 *
 * <p>所有文件保存在应用私有的 {@code files/box64_rcfiles.json} 中，每项为
 * {@code {"name": "...", "content": "..."}}，{@code content} 保留导入时的原始文本。
 * 文件名是容器设置里引用的唯一标识，创建或导入后不再改名；{@code builtin} 是内置选项的
 * 保留名，不落盘。</p>
 */
public final class Box64RcManager {

    /** 内置选项的设置值：不写自定义文件，保持 Box64 自带行为。 */
    public static final String BUILTIN = "builtin";

    private static final String TAG = "Box64RcManager";
    private static final String STORE_FILE = "box64_rcfiles.json";
    private static final String NAME = "name";
    private static final String CONTENT = "content";
    private static final String DEFAULT_NAME = "box64rc";
    private static final String EXPORT_SUFFIX = ".box64rc";
    /** 单份配置文件的大小上限；box64rc 是几十行的文本，超过这个数多半是选错了文件。 */
    private static final int MAX_IMPORT_BYTES = 1024 * 1024;

    private Box64RcManager() {
    }

    /**
     * 一份自定义配置文件。
     *
     * @param name    文件名称
     * @param content box64rc 原始文本
     */
    public record Entry(@NonNull String name, @NonNull String content) {
    }

    /**
     * 是否是内置选项的保留名。
     *
     * @param name 待检查的名称
     */
    public static boolean isReservedName(@Nullable String name) {
        return name != null && BUILTIN.equalsIgnoreCase(name.trim());
    }

    /**
     * 列出全部自定义配置文件，按创建/保存顺序排列。
     *
     * @param context 上下文
     * @return 配置文件列表
     */
    @NonNull
    public static synchronized List<Entry> list(@NonNull Context context) {
        Path path = storePath(context);
        if (!Files.isRegularFile(path))
            return new ArrayList<>();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonArray())
                return new ArrayList<>();
            List<Entry> entries = new ArrayList<>();
            for (JsonElement element : root.getAsJsonArray()) {
                if (!element.isJsonObject())
                    continue;
                JsonObject object = element.getAsJsonObject();
                if (!object.has(NAME) || !object.has(CONTENT))
                    continue;
                JsonElement nameElement = object.get(NAME);
                JsonElement contentElement = object.get(CONTENT);
                if (!nameElement.isJsonPrimitive() || !contentElement.isJsonPrimitive())
                    continue;
                String name = nameElement.getAsString().trim();
                if (name.isEmpty() || isReservedName(name))
                    continue;
                entries.add(new Entry(name, contentElement.getAsString()));
            }
            return entries;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to read config file store.", e);
            return new ArrayList<>();
        }
    }

    /**
     * 按名称查找自定义配置文件。
     *
     * @param context 上下文
     * @param name    文件名称
     * @return 找到的配置文件；不存在或为保留名时返回 null
     */
    @Nullable
    public static synchronized Entry find(@NonNull Context context, @NonNull String name) {
        if (name.isEmpty() || isReservedName(name))
            return null;
        for (Entry entry : list(context)) {
            if (entry.name().equals(name))
                return entry;
        }
        return null;
    }

    /**
     * 名称是否已被占用；内置选项的保留名也算占用。
     *
     * @param context 上下文
     * @param name    待检查的名称
     */
    public static synchronized boolean exists(@NonNull Context context, @NonNull String name) {
        return isReservedName(name) || find(context, name) != null;
    }

    /**
     * 新增或覆盖一份自定义配置文件。
     *
     * <p>保存前由调用方用 {@link Box64RunControlFileParser} 校验内容。</p>
     *
     * @param context 上下文
     * @param name    文件名称
     * @param content 文件内容
     * @throws IOException 写入失败
     */
    public static synchronized void save(@NonNull Context context, @NonNull String name,
                                         @NonNull String content) throws IOException {
        String trimmed = name.trim();
        if (trimmed.isEmpty())
            throw new IllegalArgumentException("Config file name is empty.");
        if (isReservedName(trimmed))
            throw new IllegalArgumentException("Config file name is reserved: " + trimmed);

        List<Entry> entries = new ArrayList<>(list(context));
        boolean replaced = false;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).name().equals(trimmed)) {
                entries.set(i, new Entry(trimmed, content));
                replaced = true;
                break;
            }
        }
        if (!replaced)
            entries.add(new Entry(trimmed, content));
        writeStore(context, entries);
    }

    /**
     * 删除一份自定义配置文件。
     *
     * @param context 上下文
     * @param name    文件名称
     * @throws IOException 写入失败
     */
    public static synchronized void delete(@NonNull Context context, @NonNull String name)
            throws IOException {
        List<Entry> entries = new ArrayList<>(list(context));
        if (entries.removeIf(entry -> entry.name().equals(name)))
            writeStore(context, entries);
    }

    /**
     * 从系统文件选择器返回的 Uri 读取并校验配置文件。
     *
     * <p>不写入列表，名称冲突由调用方处理。</p>
     *
     * @param context 上下文
     * @param uri     文件 Uri
     * @return 解析出的条目（名称来自文件名，已去掉常见扩展名）
     * @throws IOException                    读取失败
     * @throws Box64ProfileBadFormatException 文件格式无效
     */
    @NonNull
    public static Entry readFromUri(@NonNull Context context, @NonNull Uri uri)
            throws IOException, Box64ProfileBadFormatException {
        String content;
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
            if (inputStream == null)
                throw new IOException("Failed to open uri: " + uri);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                if (output.size() + read > MAX_IMPORT_BYTES)
                    throw new IOException("Config file is too large.");
                output.write(buffer, 0, read);
            }
            content = new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF')
            content = content.substring(1);
        Box64RunControlFile rcfile = Box64RunControlFileParser.parse(content);
        if (rcfile.getSections().isEmpty())
            throw new Box64ProfileBadFormatException("The config file is empty.");
        return new Entry(suggestName(context, uri), content);
    }

    /**
     * 根据 Uri 的文件名给出建议的配置文件名。
     *
     * @param context 上下文
     * @param uri     文件 Uri
     * @return 去掉常见扩展名后的名称；为空或与保留名冲突时退回 {@code box64rc}
     */
    @NonNull
    private static String suggestName(@NonNull Context context, @NonNull Uri uri) {
        String fileName = UriUtils.getFileNameFromUri(context, uri);
        String name = fileName == null ? "" : fileName.trim();
        if (name.toLowerCase(Locale.ENGLISH).endsWith(EXPORT_SUFFIX))
            name = name.substring(0, name.length() - EXPORT_SUFFIX.length());
        else if (name.toLowerCase(Locale.ENGLISH).endsWith(".ini"))
            name = name.substring(0, name.length() - ".ini".length());
        else if (name.toLowerCase(Locale.ENGLISH).endsWith(".txt"))
            name = name.substring(0, name.length() - ".txt".length());
        name = name.trim();
        if (name.isEmpty() || isReservedName(name))
            return DEFAULT_NAME;
        return name;
    }

    /**
     * 导出配置文件到 {@code Download/WinFusion/<名称>.box64rc}。
     *
     * @param context 上下文
     * @param entry   待导出的配置文件
     * @return 导出文件的 Uri
     * @throws IOException 写入失败
     */
    @NonNull
    public static Uri export(@NonNull Context context, @NonNull Entry entry) throws IOException {
        Path directory = FileUtils.getOrCreateWinFusionDir();
        String fileName = entry.name().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (fileName.isEmpty())
            fileName = DEFAULT_NAME;
        if (!fileName.toLowerCase(Locale.ENGLISH).endsWith(EXPORT_SUFFIX))
            fileName += EXPORT_SUFFIX;
        Path path = directory.resolve(fileName);
        Files.write(path, entry.content().getBytes(StandardCharsets.UTF_8));
        return Uri.fromFile(path.toFile());
    }

    @NonNull
    private static Path storePath(@NonNull Context context) {
        return Paths.get(context.getFilesDir().getAbsolutePath(), STORE_FILE);
    }

    private static void writeStore(@NonNull Context context, @NonNull List<Entry> entries)
            throws IOException {
        JsonArray array = new JsonArray();
        for (Entry entry : entries) {
            JsonObject object = new JsonObject();
            object.add(NAME, new JsonPrimitive(entry.name()));
            object.add(CONTENT, new JsonPrimitive(entry.content()));
            array.add(object);
        }
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(array);
        Path path = storePath(context);
        Files.createDirectories(path.getParent());
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(temp, json.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
