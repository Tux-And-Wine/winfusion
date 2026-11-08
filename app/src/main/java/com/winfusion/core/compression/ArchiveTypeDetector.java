package com.winfusion.core.compression;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.apache.commons.compress.compressors.CompressorStreamFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.file.Path;

public final class ArchiveTypeDetector {

    /** tar 头里 ustar 魔数的位置：{@code char magic[6]} 在 512 字节块的第 257 字节。 */
    private static final int TAR_MAGIC_OFFSET = 257;
    private static final int TAR_MAGIC_LENGTH = 5;
    private static final byte[] TAR_MAGIC = {'u', 's', 't', 'a', 'r'};
    private static final int TAR_HEADER_PROBE = TAR_MAGIC_OFFSET + TAR_MAGIC_LENGTH;

    private ArchiveTypeDetector() {

    }

    @Nullable
    public static ArchiveType detect(@NonNull Context context, @NonNull Uri source) {
        try (InputStream stream = context.getContentResolver().openInputStream(source)) {
            if (stream == null)
                return null;

            return detect(stream);
        } catch (IOException e) {
            return null;
        }
    }

    @Nullable
    public static ArchiveType detect(@NonNull Path source) {
        try (InputStream stream = new FileInputStream(source.toFile())) {
            return detect(stream);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 按内容判断归档类型，认不出来时返回 null。
     * <p>
     * 顺序很重要：先按 tar 魔数判未压缩 tar，再用压缩流探测。构建系统产出的
     * {@code pkgs/<包名>-<版本>-<架构>.tar} 是未压缩 tar，没有压缩头可探，
     * 而 {@code CompressorStreamFactory.detect()} 在非压缩数据上只会抛异常。
     * </p>
     * <p>
     * 头部是先从流里读出来再拼回去的，不用 mark/reset：{@code detect()} 内部自己也会
     * mark/reset，外面再叠一层标记容易被它冲掉。
     * </p>
     */
    @Nullable
    public static ArchiveType detect(@NonNull InputStream inputStream) {
        try {
            byte[] head = new byte[TAR_HEADER_PROBE];
            int read = readFully(inputStream, head);

            if (read == head.length && isPlainTar(head))
                return ArchiveType.TAR;

            InputStream joined = new SequenceInputStream(
                    new ByteArrayInputStream(head, 0, read), inputStream);
            try (BufferedInputStream in = new BufferedInputStream(joined)) {
                String flat = CompressorStreamFactory.detect(in);
                return switch (flat) {
                    case CompressorStreamFactory.XZ -> ArchiveType.TAR_XZ;
                    case CompressorStreamFactory.ZSTANDARD -> ArchiveType.TAR_ZST;
                    case CompressorStreamFactory.GZIP -> ArchiveType.TAR_GZ;
                    default -> null;
                };
            }
        } catch (IOException e) {
            // CompressorException 继承链上是 IOException（CompressException），
            // 认不出来时一律当作类型未知。
            return null;
        }
    }

    private static int readFully(@NonNull InputStream in, @NonNull byte[] buffer) throws IOException {
        int read = 0;
        while (read < buffer.length) {
            int n = in.read(buffer, read, buffer.length - read);
            if (n < 0)
                break;
            read += n;
        }
        return read;
    }

    private static boolean isPlainTar(@NonNull byte[] header) {
        for (int i = 0; i < TAR_MAGIC_LENGTH; i++) {
            if (header[TAR_MAGIC_OFFSET + i] != TAR_MAGIC[i])
                return false;
        }
        return true;
    }
}
