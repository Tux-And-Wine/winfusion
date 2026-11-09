package com.winfusion.core.adrenotools;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.winfusion.application.WinfusionApplication;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * 模拟器格式的 adrenotools 驱动包：zip 根目录 {@code meta.json} + 一个驱动 .so。
 * <p>
 * 这类包不通过 ICD json 暴露驱动，而是由 wrapper 内部的 adrenotools 直接 dlopen，
 * 所以只需要两样东西：驱动目录与驱动文件名。{@code meta.json} 的 {@code libraryName}
 * 就是驱动 so 的实际文件名，安装后原样落盘，启动时由
 * {@code LaunchPlan} 展开成 {@code ADRENOTOOLS_DRIVER_PATH} /
 * {@code ADRENOTOOLS_DRIVER_NAME} / {@code ADRENOTOOLS_HOOKS_PATH} 三项。
 * <p>
 * 安装目录在应用私有目录下（{@code files/contents/adrenotools/<id>/}），与容器共用同一个
 * uid，wine 进程能直接打开；不放进 rootfs，卸载或换驱动都不影响 rootfs 内容。
 */
public final class AdrenoToolsDriver {

    private static final String TAG = "AdrenoToolsDriver";

    /** 包内清单文件名，模拟器驱动包（KIMCHI 等）的约定。 */
    public static final String META_FILE = "meta.json";

    /** 内容根目录名，与 {@code feature.manager.Constants.Contents} 一致。 */
    private static final String CONTENTS_DIR = "contents";

    /** 驱动目录名，位于 contents 下，与 wfp / soundfont 同级。 */
    private static final String ROOT_DIR = "adrenotools";

    /** 更早的版本把驱动直接放在 files 根下，首次访问时搬到新位置。 */
    private static final String LEGACY_ROOT_DIR = "adrenotools-drivers";

    private static final AtomicBoolean MIGRATED = new AtomicBoolean(false);

    private AdrenoToolsDriver() {
    }

    /**
     * 驱动包清单。字段名与 meta.json 对齐，未声明的字段为 null。
     */
    public static final class Meta {

        @NonNull
        public final String id;

        @NonNull
        public final String name;

        /** 驱动 so 的实际文件名，即 ADRENOTOOLS_DRIVER_NAME。 */
        @NonNull
        public final String libraryName;

        @Nullable
        public final String vendor;

        @Nullable
        public final String driverVersion;

        private Meta(@NonNull String id, @NonNull String name, @NonNull String libraryName,
                     @Nullable String vendor, @Nullable String driverVersion) {
            this.id = id;
            this.name = name;
            this.libraryName = libraryName;
            this.vendor = vendor;
            this.driverVersion = driverVersion;
        }
    }

    @NonNull
    public static Path getRootDir() {
        Path filesDir = WinfusionApplication.getInstance().getFilesDir().toPath();
        migrateLegacyDir(filesDir);
        return filesDir.resolve(CONTENTS_DIR).resolve(ROOT_DIR);
    }

    /**
     * 把老位置的驱动搬进 contents。只跑一次，且只在老目录真的存在时动文件。
     * <p>
     * 新位置已有同名目录时保留新的、跳过老的：迁移只该补上「新位置还没有」的那些，
     * 不能拿旧内容覆盖用户之后又装过的同名驱动。
     * </p>
     */
    private static void migrateLegacyDir(@NonNull Path filesDir) {
        if (!MIGRATED.compareAndSet(false, true))
            return;

        Path legacy = filesDir.resolve(LEGACY_ROOT_DIR);
        if (!Files.isDirectory(legacy))
            return;

        Path target = filesDir.resolve(CONTENTS_DIR).resolve(ROOT_DIR);
        try {
            Files.createDirectories(target);
            try (DirectoryStream<Path> children = Files.newDirectoryStream(legacy)) {
                for (Path child : children) {
                    String name = child.getFileName().toString();
                    if (name.startsWith("."))
                        continue;
                    Path dest = target.resolve(name);
                    if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
                        continue;
                    Files.move(child, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            // 老的清空了就删掉；还有残留（搬不动、被占用）就留着，下次启动不再重试也无妨
            try (DirectoryStream<Path> rest = Files.newDirectoryStream(legacy)) {
                if (!rest.iterator().hasNext())
                    Files.deleteIfExists(legacy);
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to migrate legacy driver dir: " + e.getMessage());
        }
    }

    @NonNull
    public static Path getDriverDir(@NonNull String id) {
        return getRootDir().resolve(id);
    }

    /**
     * 读出已安装驱动的清单。
     *
     * @return 目录或 meta.json 不在、或声明的驱动文件缺失时返回 {@code null}
     */
    @Nullable
    public static Meta readMeta(@NonNull String id) {
        Path dir = getDriverDir(id);
        Path metaFile = dir.resolve(META_FILE);
        if (!Files.isRegularFile(metaFile))
            return null;
        try {
            // Files.readString 是 API 33 的接口，本项目 targetSdk 28 编不过，用 readAllBytes
            JsonObject json = JsonParser.parseString(new String(
                    Files.readAllBytes(metaFile), StandardCharsets.UTF_8)).getAsJsonObject();
            String libraryName = optString(json, "libraryName");
            if (libraryName == null || libraryName.isEmpty())
                return null;
            // 声明的驱动文件必须真的在，否则启动时 adrenotools 会 stat 失败并静默回落
            if (!Files.isRegularFile(dir.resolve(libraryName)))
                return null;
            String name = optString(json, "name");
            if (name == null || name.isEmpty())
                name = libraryName;
            return new Meta(id, name, libraryName,
                    optString(json, "vendor"), optString(json, "driverVersion"));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to read meta of " + id, e);
            return null;
        }
    }

    /**
     * 列出全部已安装驱动，按名字排序。
     */
    @NonNull
    public static List<Meta> list() {
        List<Meta> result = new ArrayList<>();
        Path root = getRootDir();
        if (!Files.isDirectory(root))
            return result;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
            for (Path child : children) {
                if (!Files.isDirectory(child))
                    continue;
                String id = child.getFileName().toString();
                if (id.startsWith("."))
                    continue;
                Meta meta = readMeta(id);
                if (meta != null)
                    result.add(meta);
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to list drivers.", e);
        }
        result.sort(Comparator.comparing((Meta meta) -> meta.name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /**
     * 按模拟器驱动包格式导入。
     * <p>
     * 包里没有 {@code meta.json} 时返回 {@code null}，调用方据此回落 WFP 流程，普通 WFP
     * zip 的导入路径不受影响。解压先落临时目录、校验通过才移到正式位置；移完仍读不出清单
     * 就删掉并报错，不留「列表里有、用不了」的半成品。
     */
    @Nullable
    public static Meta install(@NonNull Uri uri) throws IOException {
        InputStream raw = WinfusionApplication.getInstance().getContentResolver()
                .openInputStream(uri);
        if (raw == null)
            throw new IOException("Failed to open source file.");

        Path root = getRootDir();
        Files.createDirectories(root);
        Path temp = root.resolve(".install-" + System.nanoTime());
        Files.createDirectories(temp);
        try {
            String metaText = extractTo(raw, temp);

            // 打包时套一层目录很常见：根没有 meta.json 就往下两层里找，以它所在目录为内容根
            Path contentRoot = temp;
            if (metaText == null) {
                Path nested = findUnder(temp, META_FILE, 2);
                if (nested == null)
                    return null;
                contentRoot = nested.getParent();
                metaText = new String(Files.readAllBytes(nested), StandardCharsets.UTF_8);
            }

            JsonObject json;
            try {
                json = JsonParser.parseString(metaText).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("Invalid meta.json", e);
            }

            String libraryName = optString(json, "libraryName");
            if (libraryName == null || libraryName.isEmpty()
                    || !Files.isRegularFile(contentRoot.resolve(libraryName))) {
                // 清单字段与实际文件对不上的包不少（发行时改过名）：按包内唯一的 .so 兜底，
                // 并把实际文件名回写进 meta.json —— readMeta 与启动时的 adrenotools 都按它取文件。
                String actual = findSingleLibrary(contentRoot);
                if (actual == null)
                    throw new IOException("No Vulkan driver library in package");
                libraryName = actual;
                json.addProperty("libraryName", libraryName);
                Files.write(contentRoot.resolve(META_FILE),
                        json.toString().getBytes(StandardCharsets.UTF_8));
            }

            String name = optString(json, "name");
            if (name == null || name.isEmpty())
                name = libraryName;
            String id = slug(name);

            Path dest = getDriverDir(id);
            removeDir(dest);
            Files.move(contentRoot, dest, StandardCopyOption.REPLACE_EXISTING);

            Meta meta = readMeta(id);
            if (meta == null) {
                removeDir(dest);
                throw new IOException("Installed driver is unreadable");
            }
            return meta;
        } finally {
            removeDir(temp);
        }
    }

    /**
     * 把 zip 解到临时目录，顺带取回根目录 meta.json 的内容；没有就返回 null。
     */
    @Nullable
    private static String extractTo(@NonNull InputStream raw, @NonNull Path temp)
            throws IOException {
        String metaText = null;
        try (ZipInputStream zip = new ZipInputStream(raw)) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory())
                    continue;
                String name = entry.getName();
                if (name == null || name.isEmpty())
                    continue;
                // 有些打包工具会带 ./ 前缀，先去掉再判路径，否则会被当成子目录
                if (name.startsWith("./"))
                    name = name.substring(2);
                // 包来自文件选择器，不能假定内容规矩：绝对路径或 .. 段会把文件写到驱动目录之外
                if (name.startsWith("/") || name.contains(".."))
                    throw new IOException("Illegal entry: " + name);

                Path target = temp.resolve(name).normalize();
                if (!target.startsWith(temp))
                    throw new IOException("Illegal entry: " + name);

                Path parent = target.getParent();
                if (parent != null)
                    Files.createDirectories(parent);
                try (OutputStream out = Files.newOutputStream(target)) {
                    int read;
                    while ((read = zip.read(buffer)) != -1)
                        out.write(buffer, 0, read);
                }
                if (META_FILE.equals(name))
                    metaText = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
            }
        } catch (ZipException e) {
            // 不是 zip：交给调用方按别的格式处理（可能是 WFP 的 tar，也可能根本不是包）
            return null;
        } catch (RuntimeException e) {
            throw new IOException(e);
        }
        return metaText;
    }

    /**
     * 在 {@code dir} 下按广度优先找文件名为 {@code fileName} 的普通文件，最多往下 {@code depth} 层。
     */
    @Nullable
    private static Path findUnder(@NonNull Path dir, @NonNull String fileName, int depth)
            throws IOException {
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream)
                children.add(child);
        }
        for (Path child : children) {
            if (Files.isRegularFile(child) && child.getFileName().toString().equals(fileName))
                return child;
        }
        if (depth == 0)
            return null;
        for (Path child : children) {
            if (Files.isDirectory(child)) {
                Path found = findUnder(child, fileName, depth - 1);
                if (found != null)
                    return found;
            }
        }
        return null;
    }

    /**
     * 取包内唯一的驱动 .so 文件名：多个候选时优先名字里含 vulkan / adreno / turnip 的那个。
     */
    @Nullable
    private static String findSingleLibrary(@NonNull Path dir) throws IOException {
        String fallback = null;
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (!Files.isRegularFile(child) || !name.endsWith(".so"))
                    continue;
                count++;
                if (name.contains("vulkan") || name.contains("adreno") || name.contains("turnip"))
                    return name;
                fallback = name;
            }
        }
        return count == 1 ? fallback : null;
    }

    /**
     * 卸载驱动目录；目录不存在时什么都不做。
     */
    public static void uninstall(@NonNull String id) {
        removeDir(getDriverDir(id));
    }

    /**
     * 删除目录并吞掉异常：卸载、清理临时目录这些收尾动作失败不该盖掉真正的失败原因。
     */
    private static void removeDir(@NonNull Path path) {
        try {
            FileUtils.deletePath(path);
        } catch (IOException e) {
            Log.w(TAG, "Failed to delete " + path, e);
        }
    }

    @Nullable
    private static String optString(@NonNull JsonObject json, @NonNull String key) {
        if (!json.has(key) || json.get(key).isJsonNull())
            return null;
        try {
            return json.get(key).getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 由包名生成目录名：只留小写字母数字与连字符，包名重复导入时就地覆盖（换版本即更新）。
     */
    @NonNull
    private static String slug(@NonNull String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        slug = slug.replaceAll("^-+|-+$", "");
        if (slug.isEmpty())
            slug = "driver";
        return slug;
    }
}
