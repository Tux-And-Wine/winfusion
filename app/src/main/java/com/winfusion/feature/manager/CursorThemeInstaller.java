package com.winfusion.feature.manager;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;

import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.ArchiveTypeDetector;
import com.winfusion.core.compression.TarCompressor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 把一套 Xcursor 光标主题（KDE / XFCE 主题站上下载的包）装进 rootfs。
 * <p>
 * 认 zip、tar、tar.gz、tar.xz、tar.zst —— 按文件内容判，不看扩展名。主题站上这几种
 * 都有（Plasma Store 多是 tar.xz，pling 上的多是 tar.gz 或 zip），用户不会去关心。
 * </p>
 * <p>
 * 目标目录是 {@code <rootfs>/usr/share/icons/<主题名>}：合成器的
 * {@code XCURSOR_PATH} 由 rootfs 反推出来正好包含这个目录（见
 * {@code weston-config.c}），所以装好之后 {@code XCURSOR_THEME=<主题名>} 就能读到。
 * </p>
 * <p>
 * 只认「带 cursors 目录」的布局，两种都接受：
 * </p>
 * <ul>
 *     <li>{@code <主题名>/cursors/*}（主题站下载的包基本都是这个形状）</li>
 *     <li>{@code cursors/*} 直接在根（用户自己重新打包过的）</li>
 * </ul>
 */
public final class CursorThemeInstaller {

    /** 装好之后的结果。 */
    public static final class Result {

        /** 主题名，也就是 {@code /usr/share/icons} 下的目录名。 */
        public final String themeName;

        /** 解出来的条目数（文件 + 目录 + 链接）。 */
        public final int entries;

        Result(@NonNull String themeName, int entries) {
            this.themeName = themeName;
            this.entries = entries;
        }
    }

    private CursorThemeInstaller() {
    }

    /**
     * 解压并安装一个光标主题包。
     *
     * @param context 用来打开 {@code uri} 的 Context（用 application context 更安全）
     * @param uri     用户选中的压缩包（zip / tar / tar.gz / tar.xz / tar.zst）
     * @return 安装结果
     * @throws IOException 读不了包、包里没有 cursors 目录、或者写盘失败
     */
    @NonNull
    public static Result install(@NonNull Context context, @NonNull Uri uri) throws IOException {
        Path iconsDir = Rootfs.INSTANCE.getRootfsDir().resolve("usr/share/icons");
        Files.createDirectories(iconsDir);

        /* 先解到临时目录：包可能是坏的、也可能根本不是光标主题，
         * 直接往 icons 里写会留下半个主题。 */
        Path staging = Files.createTempDirectory(iconsDir, ".import-");
        int entries;
        try {
            entries = extract(context, uri, staging);

            Path themeRoot = findThemeRoot(staging);
            if (themeRoot == null)
                throw new IOException("压缩包内没有 cursors 目录，不是有效的 Xcursor 主题包");

            String themeName = themeRoot.getFileName().toString();
            if (themeRoot.equals(staging))
                themeName = themeNameFromUri(uri);

            Path target = iconsDir.resolve(themeName);
            /* 同名主题重复导入＝覆盖：先删旧的，再整体搬过去。
             * 不合并是因为两套主题的同名文件混在一起最难查。 */
            deleteRecursively(target);
            Files.move(themeRoot, target);

            return new Result(themeName, entries);
        } finally {
            deleteRecursively(staging);
        }
    }

    /**
     * 列出已经装进 rootfs 的主题。
     * <p>
     * 判据与 {@link #install} 一致：一级目录下有 {@code cursors} 才算一套主题。只扫一层，
     * 图标目录里还有 hicolor 这类非光标主题的目录，认它们没有意义。
     * </p>
     *
     * @return 主题名，按字母序
     */
    @NonNull
    public static List<String> listThemes() {
        Path iconsDir = Rootfs.INSTANCE.getRootfsDir().resolve("usr/share/icons");
        List<String> themes = new ArrayList<>();
        if (!Files.isDirectory(iconsDir))
            return themes;

        try (Stream<Path> children = Files.list(iconsDir)) {
            children.filter(Files::isDirectory)
                    .filter(dir -> Files.isDirectory(dir.resolve("cursors")))
                    /* 导入的中间目录（.import-XXXX）是点开头的，不该出现在列表里；
                     * 正常情况它活不到这一步，但中断过一次就可能留下来。 */
                    .map(dir -> dir.getFileName().toString())
                    .filter(name -> !name.startsWith("."))
                    .forEach(themes::add);
        } catch (IOException e) {
            /* 列不出来就当没有主题：这只是填一个选择列表，不值得把设置页弄崩 */
            return themes;
        }

        themes.sort(Comparator.naturalOrder());
        return themes;
    }

    /**
     * 删掉一套已经装好的主题。
     *
     * @param themeName 主题名（{@link #listThemes()} 里的一项）
     * @throws IOException 名字不合法、主题不存在、或者删不干净
     */
    public static void deleteTheme(@NonNull String themeName) throws IOException {
        if (themeName.isEmpty() || themeName.contains("/") || themeName.contains(".."))
            throw new IOException("主题名称无效：" + themeName);

        Path iconsDir = Rootfs.INSTANCE.getRootfsDir().resolve("usr/share/icons");
        Path target = iconsDir.resolve(themeName);
        if (!Files.isDirectory(target.resolve("cursors")))
            throw new IOException("未找到该主题：" + themeName);

        deleteRecursively(target);
        if (Files.exists(target))
            throw new IOException("主题目录仍有残留：" + themeName);
    }

    /**
     * 解压到 {@code dest}，返回条目数。格式按内容判，认不出来就明确报错。
     */
    private static int extract(@NonNull Context context, @NonNull Uri uri,
                               @NonNull Path dest) throws IOException {
        /* 格式按内容判，不看扩展名：KDE / XFCE 主题站的包有 zip、tar.gz、tar.xz
         * 三种，改过扩展名、或者被文件管理器报成 octet-stream 的都很常见。
         * zip 自己解（要逐条校验路径），其余交给 TarCompressor —— 与「导入 tar 包」
         * 同一套实现，长路径、符号链接都处理过。 */
        ArchiveType type = ArchiveTypeDetector.detect(context, uri);

        if (type != null) {
            try {
                TarCompressor.ExtractStats stats =
                        TarCompressor.extractWithStats(type, uri, dest, null, context);
                if (stats.entries == 0)
                    throw new IOException("压缩包为空");
                return (int) Math.min(stats.entries, Integer.MAX_VALUE);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                /* CompressorException 在有些版本里不在 IOException 的继承链上，
                 * 统一收成 IOException，免得调用方要认识压缩库的异常类型。 */
                String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                throw new IOException("解压出错：" + reason, e);
            }
        }

        if (!looksLikeZip(context, uri))
            throw new IOException("无法识别压缩包格式，支持 zip、tar、tar.gz、tar.xz 与 tar.zst");

        return extractZip(context, uri, dest);
    }

    /** zip 包头：普通条目 {@code PK\3\4}，空归档 {@code PK\5\6}。 */
    private static boolean looksLikeZip(@NonNull Context context, @NonNull Uri uri)
            throws IOException {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null)
                throw new IOException("无法打开所选文件");

            byte[] magic = new byte[4];
            int read = 0;
            while (read < magic.length) {
                int n = in.read(magic, read, magic.length - read);
                if (n < 0)
                    return false;
                read += n;
            }
            if (magic[0] != 'P' || magic[1] != 'K')
                return false;
            return (magic[2] == 3 && magic[3] == 4) || (magic[2] == 5 && magic[3] == 6);
        }
    }

    /**
     * 解 zip，返回条目数。
     * <p>
     * 逐条校验路径：zip 里可以写 {@code ../..}，不挡就是一个能往任意位置写文件的洞。
     * tar 那条路走 {@link TarCompressor}，路径校验在它内部。
     * </p>
     */
    private static int extractZip(@NonNull Context context, @NonNull Uri uri,
                                  @NonNull Path dest) throws IOException {
        int entries = 0;

        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null)
                throw new IOException("无法打开所选文件");

            try (ZipInputStream zip = new ZipInputStream(raw)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name.isEmpty())
                        continue;

                    Path out = dest.resolve(name).normalize();
                    if (!out.startsWith(dest))
                        throw new IOException("压缩包包含非法路径：" + name);

                    if (entry.isDirectory()) {
                        Files.createDirectories(out);
                    } else {
                        Files.createDirectories(out.getParent());
                        try (OutputStream os = Files.newOutputStream(out)) {
                            /* 不用 InputStream.transferTo：那是 API 33 才有的，
                             * 这个工程的 minSdk 是 28。 */
                            byte[] buffer = new byte[8192];
                            int read;
                            while ((read = zip.read(buffer)) > 0)
                                os.write(buffer, 0, read);
                        }
                    }
                    entries++;
                }
            }
        }

        if (entries == 0)
            throw new IOException("压缩包为空");

        return entries;
    }

    /**
     * 找主题根目录：含 {@code cursors} 子目录的那一层。
     *
     * @return 主题根；找不到返回 null。直接解在根上时返回 {@code staging} 本身。
     */
    private static Path findThemeRoot(@NonNull Path staging) throws IOException {
        if (Files.isDirectory(staging.resolve("cursors")))
            return staging;

        try (Stream<Path> children = Files.list(staging)) {
            List<Path> candidates = new ArrayList<>();
            children.filter(Files::isDirectory).forEach(candidates::add);

            for (Path child : candidates) {
                if (Files.isDirectory(child.resolve("cursors")))
                    return child;
            }
        }
        return null;
    }

    /** 包里没有主题目录时用文件名当主题名（去掉扩展名与明显的括号后缀）。 */
    @NonNull
    private static String themeNameFromUri(@NonNull Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null)
            name = "imported";
        int slash = name.lastIndexOf('/');
        if (slash >= 0)
            name = name.substring(slash + 1);
        /* .tar.xz / .tar.gz / .tar.zst 是双扩展名，只砍最后一段会剩下 "...tar" */
        name = name.replaceFirst("(?i)\\.(tar\\.[a-z0-9]{2,4}|zip|tar|7z|rar)$", "");
        name = name.replaceAll("[\\\\/:*?\"<>|]", "-").trim();
        return name.isEmpty() ? "imported" : name;
    }

    /** 递归删除；不存在时直接返回。 */
    private static void deleteRecursively(@NonNull Path path) {
        if (!Files.exists(path))
            return;
        try (Stream<Path> walk = Files.walk(path)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    /* 删不掉就留着：下一次导入会再试一遍 */
                }
            });
        } catch (IOException ignored) {
            /* 同上 */
        }
    }
}
