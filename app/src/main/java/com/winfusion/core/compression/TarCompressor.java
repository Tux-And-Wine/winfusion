package com.winfusion.core.compression;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.compression.exception.TarEntryNotFoundException;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.StreamUtils;

import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;
import org.tukaani.xz.LZMA2Options;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public final class TarCompressor {

    private static final String X0755 = "rwxr-xr-x";

    /** 构建系统打出来的 rootfs 包内前缀形如 {@code data/data/<pkg>/files/rootfs/}。 */
    private static final String DATA_DATA_SEGMENT = "data/data/";

    private static final String FILES_ROOTFS_SEGMENT = "files/rootfs/";

    /**
     * 一次解压的结果统计：导入 tar 之后靠它把「到底解了什么」显示出来，
     * 而不是只给一句「完成」。
     */
    public static final class ExtractStats {

        public long entries;
        public long files;
        public long dirs;
        public long links;
        public long bytes;

        /** 被剥掉的套娃前缀；空串表示包内路径本来就是相对 rootfs 的。 */
        @NonNull
        public String strippedPrefix = "";

        /** 包里第一条条目名（未处理的原始名字），用来判断包是从哪一层打的。 */
        @NonNull
        public String firstEntry = "";

        /** 解压产物的顶层名字，最多保留 12 个。 */
        @NonNull
        public final Set<String> topLevels = new LinkedHashSet<>();

        private void add(@NonNull TarArchiveEntry entry, @NonNull String relativePath) {
            if (entries == 0)
                firstEntry = entry.getName();
            entries++;
            if (entry.isSymbolicLink()) {
                links++;
            } else if (entry.isDirectory()) {
                dirs++;
            } else {
                files++;
                if (entry.getSize() > 0)
                    bytes += entry.getSize();
            }
            if (topLevels.size() < 12 && !relativePath.isEmpty()) {
                int slash = relativePath.indexOf('/');
                topLevels.add(slash < 0 ? relativePath : relativePath.substring(0, slash));
            }
        }
    }

    private TarCompressor() {

    }

    public static void compress(@NonNull final ArchiveType type, final int level,
                                @Nullable final CompressCallback callback,
                                @Nullable final String basePath,
                                @NonNull final Path dest, @NonNull final Path... source)
            throws IOException, CompressorException {

        long totalSize = 0;
        ProgressRecorder recorder;

        for (Path f : source)
            totalSize += FileUtils.calculateFileSize(f);

        recorder = new ProgressRecorder(null, dest.toAbsolutePath().toString(), totalSize,
                0, callback);

        try (OutputStream cos = internalGetCompressorOutputStream(
                type, level, dest);
             TarArchiveOutputStream tos = new TarArchiveOutputStream(cos)) {
            tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);

            for (Path path : source) {
                String selfBasePath = path.getParent() == null ? "" :
                        path.getParent().toAbsolutePath().toString();
                internalAddFilesToTar(tos, path, recorder, basePath == null ? selfBasePath : basePath);
            }
        }
    }

    public static void extract(@NonNull ArchiveType type, @NonNull Uri source, @NonNull Path dest,
                               @Nullable CompressCallback callback, @NonNull Context context)
            throws IOException, CompressorException {

        ProgressRecorder recorder = new ProgressRecorder(
                source.getPath(), dest.toAbsolutePath().toString(), -1, 0, callback);

        try (InputStream in = context.getContentResolver().openInputStream(source)) {
            if (in == null)
                throw new FileNotFoundException("Failed to read uri: " + source);
            extract(type, in, dest, recorder, null, 0);
        }
    }

    /**
     * 解压并返回统计结果。给「导入 tar 覆盖 rootfs」这类要告诉用户解了什么的场景用：
     * 只看一个进度条无法判断包对不对、前缀有没有套娃。
     */
    @NonNull
    public static ExtractStats extractWithStats(@NonNull ArchiveType type, @NonNull Uri source,
                                                @NonNull Path dest,
                                                @Nullable CompressCallback callback,
                                                @NonNull Context context)
            throws IOException, CompressorException {

        ProgressRecorder recorder = new ProgressRecorder(
                source.getPath(), dest.toAbsolutePath().toString(), -1, 0, callback);
        ExtractStats stats = new ExtractStats();
        try (InputStream in = context.getContentResolver().openInputStream(source)) {
            if (in == null)
                throw new FileNotFoundException("Failed to read uri: " + source);
            extract(type, in, dest, recorder, stats, 0);
        }
        return stats;
    }

    public static void extract(@NonNull ArchiveType type, @NonNull Path source, @NonNull Path dest,
                               @Nullable CompressCallback callback)
            throws IOException, CompressorException {

        ProgressRecorder recorder = new ProgressRecorder(
                source.toAbsolutePath().toString(),
                dest.toAbsolutePath().toString(),
                FileUtils.calculateFileSize(source), 0, callback
        );

        try (InputStream in = internalGetBufferedFileInputStream(source)) {
            extract(type, in, dest, recorder, null, 0);
        }
    }

    public static void extract(@NonNull ArchiveType type, @NonNull InputStream inputStream,
                               @NonNull Path dest, @Nullable CompressCallback callback)
            throws IOException, CompressorException {

        extract(type, inputStream, dest, -1, callback);
    }

    public static void extract(@NonNull ArchiveType type, @NonNull InputStream inputStream,
                               @NonNull Path dest, long totalSize,
                               @Nullable CompressCallback callback)
            throws IOException, CompressorException {

        ProgressRecorder recorder = new ProgressRecorder(
                "null", dest.toAbsolutePath().toString(), totalSize, 0, callback);

        extract(type, inputStream, dest, recorder, null, 0);
    }

    /**
     * 解压，并去掉条目路径开头的 {@code stripComponents} 级目录。
     * <p>
     * 给「包内多套了一层根目录」的场景用：rootfs-extra 的条目是
     * {@code rootfs/share/fonts/...}，剥掉一级 {@code rootfs/}、解到
     * {@code <rootfs>/usr} 之后正好落在 {@code usr/share/fonts}（图标同理）。
     * </p>
     */
    public static void extract(@NonNull ArchiveType type, @NonNull InputStream inputStream,
                               @NonNull Path dest, long totalSize, int stripComponents,
                               @Nullable CompressCallback callback)
            throws IOException, CompressorException {

        ProgressRecorder recorder = new ProgressRecorder(
                "null", dest.toAbsolutePath().toString(), totalSize, 0, callback);

        extract(type, inputStream, dest, recorder, null, stripComponents);
    }

    @NonNull
    public static InputStream extractFile(@NonNull ArchiveType type, @NonNull Path source,
                                          @NonNull Path target)
            throws IOException, TarEntryNotFoundException {

        try (InputStream in = internalGetBufferedFileInputStream(source)) {
            return extractFile(type, in, target);
        }
    }

    @NonNull
    public static InputStream extractFile(@NonNull ArchiveType type, @NonNull Uri source,
                                          @NonNull Path target, @NonNull Context context)
            throws IOException, CompressorException {

        try (InputStream in = context.getContentResolver().openInputStream(source)) {
            if (in == null)
                throw new FileNotFoundException("Failed to read uri: " + source);
            return extractFile(type, in, target);
        }
    }

    private static void extract(@NonNull ArchiveType type, @NonNull InputStream source,
                                @NonNull Path dest, @NonNull ProgressRecorder recorder,
                                @Nullable ExtractStats stats, int stripComponents)
            throws IOException {

        Files.createDirectories(dest);

        recorder.post();
        try (InputStream progressStream = new ProgressInputStream(source, recorder);
             ArchiveInputStream<TarArchiveEntry> ais = new TarArchiveInputStream(
                     internalGetCompressorInputStream(type, progressStream))) {

            TarArchiveEntry entry;
            while ((entry = ais.getNextEntry()) != null) {
                if (!ais.canReadEntryData(entry))
                    continue;

                String name = normalizeEntryName(entry.getName(), stats, stripComponents);

                /*
                 * 目录条目一律不落地。
                 *
                 * 构建系统的包是 `cd ${destDir} && tar -cf ... .`，所以除了
                 * `./data/data/<pkg>/files/rootfs/...` 这些真正的条目，还会带上
                 * `./`、`./data`、`./data/data`…`./data/data/<pkg>` 这些**祖先目录**。
                 * 祖先里没有 `files/rootfs/` 可剥，按名字解出来就在 rootfs 里造出一个
                 * 假的 data 目录；而真正的文件都另有父目录。
                 *
                 * 需要的目录由下面每个文件/链接的父目录按需创建（createDirectories），
                 * 所以只有"包里存在但一个文件都没有"的空目录会丢——对"覆盖导入 rootfs"
                 * 这一用途没有影响。
                 */
                if (entry.isDirectory() || name.isEmpty()) {
                    /* 只记账，不落地（见上）。firstEntry 仍留给第一个真正的文件，
                     * 报告里那一行才看得出包是从哪一层打的。 */
                    if (stats != null) {
                        stats.entries++;
                        stats.dirs++;
                    }
                    continue;
                }

                Path path = resolveEntryPath(dest, name);
                if (path == null)
                    continue;

                if (stats != null)
                    stats.add(entry, dest.relativize(path).toString());

                recorder.dest = path.toAbsolutePath().toString();

                if (entry.isSymbolicLink()) {
                    // 覆盖导入（例如把重新编译的包 tar 解到已有 rootfs 上）时，
                    // 同名链接/文件还在原地，不先删掉会抛 FileAlreadyExistsException。
                    Path parent = path.getParent();
                    if (parent != null)
                        Files.createDirectories(parent);
                    Files.deleteIfExists(path);
                    Path target = Paths.get(entry.getLinkName());
                    Files.createSymbolicLink(path, target);
                } else {
                    Path parent = path.getParent();
                    if (parent != null)
                        Files.createDirectories(parent);
                    // 目标若是旧链接，直接写会顺着链接写到它的指向处，先断开。
                    if (Files.isSymbolicLink(path))
                        Files.delete(path);
                    try (OutputStream os = internalGetBufferedFileOutputStream(path)) {
                        StreamUtils.copyStream(ais, os);
                    }
                    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(X0755));
                }
            }
        }
        recorder.complete();
    }

    /**
     * 把已归一化的条目名解析成 dest 下的绝对路径；越界（{@code ../} 之类）时返回 null 跳过。
     * <p>
     * 导入的 tar 来自文件选择器，不能假定内容一定规矩：放任越界条目会把文件写到
     * rootfs 之外（应用私有目录的其他位置甚至外部存储）。
     * </p>
     */
    @Nullable
    private static Path resolveEntryPath(@NonNull Path dest, @NonNull String normalizedName) {
        Path resolved = dest.resolve(normalizedName).normalize();
        return resolved.startsWith(dest.normalize()) ? resolved : null;
    }

    /**
     * 去掉 {@code ./}、构建系统打出来的套娃前缀，以及调用方要求剥掉的若干级目录。
     * <p>
     * bionic-rootfs 的 package() 是 {@code cd ${destDir} && tar -cf ... .}，而 ${prefix} 里含
     * 绝对路径 {@code /data/data/<pkg>/files/rootfs/usr}，所以包内条目形如
     * {@code ./data/data/com.winfusion/files/rootfs/usr/lib/...}。原样解到 rootfs 根会得到
     * {@code files/rootfs/data/data/...}：导入「成功」，实际一个文件都没覆盖。
     * </p>
     * <p>
     * {@code stripComponents} 用来处理包内多套的那层根目录（见
     * {@link #extract(ArchiveType, InputStream, Path, long, int, CompressCallback)}）。
     * 剥完什么都不剩的条目返回空串，调用方按目录条目跳过。
     * </p>
     */
    @NonNull
    private static String normalizeEntryName(@NonNull String entryName,
                                             @Nullable ExtractStats stats, int stripComponents) {
        String name = entryName.startsWith("./") ? entryName.substring(2) : entryName;
        int idx = name.indexOf(FILES_ROOTFS_SEGMENT);
        if (idx > 0 && name.startsWith(DATA_DATA_SEGMENT)) {
            if (stats != null && stats.strippedPrefix.isEmpty()) {
                stats.strippedPrefix = name.substring(0, idx + FILES_ROOTFS_SEGMENT.length());
            }
            name = name.substring(idx + FILES_ROOTFS_SEGMENT.length());
        }
        for (int i = 0; i < stripComponents; i++) {
            int slash = name.indexOf('/');
            if (slash < 0)
                return "";
            name = name.substring(slash + 1);
        }
        return name;
    }

    @NonNull
    public static InputStream extractFile(@NonNull ArchiveType type, @NonNull InputStream source,
                                          @NonNull Path target)
            throws IOException, TarEntryNotFoundException {

        try (ArchiveInputStream<TarArchiveEntry> ais = new TarArchiveInputStream(
                internalGetCompressorInputStream(type, source))) {

            TarArchiveEntry entry;
            while ((entry = ais.getNextEntry()) != null) {
                if (!ais.canReadEntryData(entry))
                    continue;

                if (!entry.isFile())
                    continue;

                if (!Objects.equals(Paths.get(entry.getName()).normalize(), target.normalize()))
                    continue;

                ByteArrayOutputStream os = new ByteArrayOutputStream();
                StreamUtils.copyStream(ais, os);
                os.close();

                return new ByteArrayInputStream(os.toByteArray());
            }

            throw new TarEntryNotFoundException(target.toString());
        }
    }

    private static void internalAddFilesToTar(@NonNull TarArchiveOutputStream tos, @NonNull Path path,
                                              @NonNull ProgressRecorder recorder,
                                              @NonNull String basePath)
            throws IOException, CompressorException {

        if (Files.isSymbolicLink(path))
            internalAddSymbolLinkToTar(tos, path, recorder, basePath);
        else if (Files.isDirectory(path))
            internalAddDirToTar(tos, path, recorder, basePath);
        else if (Files.isRegularFile(path))
            internalAddFileToTar(tos, path, recorder, basePath);
        else
            throw new CompressorException("Unsupported file: " + path.toAbsolutePath().toString());
    }

    private static void internalAddFileToTar(@NonNull TarArchiveOutputStream tos, @NonNull Path path,
                                             @NonNull ProgressRecorder recorder,
                                             @NonNull String basePath) throws IOException {

        recorder.source = path.toAbsolutePath().toString();
        recorder.post();

        String entryName = internalGetEntryName(basePath, path);
        tos.putArchiveEntry(tos.createArchiveEntry(path, entryName));

        try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(path))) {

            StreamUtils.copyStream(in, tos);
        }

        tos.closeArchiveEntry();

        recorder.currentRead += FileUtils.calculateFileSize(path);
        recorder.post();
    }

    private static void internalAddDirToTar(@NonNull TarArchiveOutputStream tos, @NonNull Path path,
                                            @NonNull ProgressRecorder recorder,
                                            @NonNull String basePath)
            throws IOException, CompressorException {

        recorder.source = path.toAbsolutePath().toString();
        recorder.post();

        String newBasePath = internalGetEntryName(basePath, path);
        String entryName = newBasePath + "/";

        tos.putArchiveEntry(tos.createArchiveEntry(path, entryName));
        tos.closeArchiveEntry();

        try (DirectoryStream<Path> paths = Files.newDirectoryStream(path)) {
            for (Path p : paths)
                internalAddFilesToTar(tos, p, recorder, newBasePath);
        }
    }

    private static void internalAddSymbolLinkToTar(@NonNull TarArchiveOutputStream tos,
                                                   @NonNull Path path,
                                                   @NonNull ProgressRecorder recorder,
                                                   @NonNull String basePath) throws IOException {

        recorder.source = path.toAbsolutePath().toString();
        recorder.post();

        String entryName = internalGetEntryName(basePath, path);
        TarArchiveEntry entry = new TarArchiveEntry(entryName, TarConstants.LF_SYMLINK);
        entry.setLinkName(Files.readSymbolicLink(path).toString());
        tos.putArchiveEntry(entry);
        tos.closeArchiveEntry();
    }

    @NonNull
    private static String internalGetEntryName(@NonNull String basePath, @NonNull Path path) {
        return Paths.get(basePath, path.getFileName().toString()).toAbsolutePath().toString();
    }

    @NonNull
    private static OutputStream internalGetCompressorOutputStream(@NonNull ArchiveType type, int level,
                                                                  @NonNull Path dest)
            throws IOException {

        if (type == ArchiveType.TAR) {
            return internalGetBufferedFileOutputStream(dest);
        } else if (type == ArchiveType.TAR_XZ) {
            /* 旧的 (OutputStream, int) 构造器在 commons-compress 1.28 已废弃，
             * 它做的就是 new LZMA2Options(level)，这里按 builder 的写法照做。 */
            return XZCompressorOutputStream.builder()
                    .setOutputStream(internalGetBufferedFileOutputStream(dest))
                    .setLzma2Options(new LZMA2Options(level))
                    .get();
        } else if (type == ArchiveType.TAR_ZST) {
            return ZstdCompressorOutputStream.builder()
                    .setOutputStream(internalGetBufferedFileOutputStream(dest))
                    .setLevel(level)
                    .get();
        } else if (type == ArchiveType.TAR_GZ) {
            GzipParameters param = new GzipParameters();
            param.setCompressionLevel(level);
            return new GzipCompressorOutputStream(internalGetBufferedFileOutputStream(dest), param);
        } else {
            throw new IllegalArgumentException("Unsupported compress output type: " + type.name());
        }
    }

    @NonNull
    private static InputStream internalGetCompressorInputStream(@NonNull ArchiveType type,
                                                                @NonNull InputStream source)
            throws IOException {

        if (type == ArchiveType.TAR)
            return source;
        else if (type == ArchiveType.TAR_XZ)
            return new XZCompressorInputStream(source);
        else if (type == ArchiveType.TAR_ZST)
            return new ZstdCompressorInputStream(source);
        else if (type == ArchiveType.TAR_GZ)
            return new GzipCompressorInputStream(source);
        else
            throw new IllegalArgumentException("Unsupported compress input type: " + type.name());
    }

    private static OutputStream internalGetBufferedFileOutputStream(@NonNull Path path)
            throws IOException {

        return new BufferedOutputStream(Files.newOutputStream(path));
    }

    private static InputStream internalGetBufferedFileInputStream(@NonNull Path path)
            throws IOException {

        return new BufferedInputStream(Files.newInputStream(path));
    }

    private static class ProgressInputStream extends FilterInputStream {

        private static final long UPDATE_INTERVAL_BYTES = 256 * 1024;
        private final ProgressRecorder recorder;
        private long lastPosted;

        ProgressInputStream(@NonNull InputStream source, @NonNull ProgressRecorder recorder) {
            super(source);
            this.recorder = recorder;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1)
                recordRead(1);
            return value;
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0)
                recordRead(read);
            return read;
        }

        private void recordRead(long read) {
            recorder.currentRead += read;
            if (recorder.currentRead - lastPosted >= UPDATE_INTERVAL_BYTES) {
                lastPosted = recorder.currentRead;
                recorder.post();
            }
        }
    }

    private static class ProgressRecorder {

        public long totalSize;
        public long currentRead;
        public String source;
        public String dest;
        public CompressCallback callback;

        public ProgressRecorder(@Nullable String source, @Nullable String dest,
                                long totalSize, long currentRead,
                                @Nullable CompressCallback callback) {

            this.source = source;
            this.dest = dest;
            this.totalSize = totalSize;
            this.currentRead = currentRead;
            this.callback = callback;
        }

        public void post() {
            if (callback != null)
                callback.onProgress(source, dest, totalSize, currentRead);
        }

        public void complete() {
            if (totalSize >= 0)
                currentRead = totalSize;
            post();
        }
    }
}
