package com.winfusion.core.mslink;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Windows 快捷方式（.lnk）文件生成器。
 *
 * <p>目标路径只通过 Unicode 的 RelativePath 字符串写入（不写 IDList 与 LinkInfo）。
 * Wine 加载 .lnk 时 {@code ShellLink_UpdatePath} 找不到「.lnk 所在目录 + 相对路径」
 * 对应的文件，会直接把 RelativePath 当作目标路径，因此写入的 DOS 路径可原样解析。
 * 相比 ANSI 的 IDList 方案，全 Unicode 写法不依赖 Windows ANSI 代码页（CP_ACP），
 * 含中文的路径在任何容器区域设置下都能正确解析。</p>
 */
public final class ShellLinkCreator {

    private static final int SW_SHOWNORMAL = 1;
    private static final int FILE_ATTRIBUTE_ARCHIVE = 0x20;

    private static final int HAS_RELATIVE_PATH = 1 << 3;
    private static final int HAS_ARGUMENTS = 1 << 5;
    private static final int HAS_ICON_LOCATION = 1 << 6;
    private static final int IS_UNICODE = 1 << 7;

    private static final byte[] LINK_CLSID =
            convertClsid("00021401-0000-0000-c000-000000000046");

    private ShellLinkCreator() {
    }

    /**
     * 生成一个指向指定目标的快捷方式文件。
     *
     * @param outputFile   输出的 .lnk 文件路径（必须尚不存在）
     * @param targetPath   目标 DOS 路径，例如 {@code C:\Games\game.exe}
     * @param arguments    启动参数；为 null 或空时不写入
     * @param iconLocation 图标所在的 DOS 路径；为 null 时不写入，由 Wine 回退到目标图标
     * @param iconIndex    图标索引
     * @throws IOException 如果路径不合法或写入失败
     */
    public static void create(@NonNull Path outputFile, @NonNull String targetPath,
                              @Nullable String arguments, @Nullable String iconLocation,
                              int iconIndex) throws IOException {

        String normalized = targetPath.replace('/', '\\').trim();
        if (normalized.isEmpty())
            throw new IOException("Target path is empty.");

        int linkFlags = HAS_RELATIVE_PATH | IS_UNICODE;
        boolean hasArguments = arguments != null && !arguments.isEmpty();
        boolean hasIconLocation = iconLocation != null && !iconLocation.isEmpty();
        if (hasArguments)
            linkFlags |= HAS_ARGUMENTS;
        if (hasIconLocation)
            linkFlags |= HAS_ICON_LOCATION;

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeInt(output, 0x0000004c);
        output.write(LINK_CLSID);
        writeInt(output, linkFlags);
        writeInt(output, FILE_ATTRIBUTE_ARCHIVE);
        output.write(new byte[24]);
        writeInt(output, 0);
        writeInt(output, iconIndex);
        writeInt(output, SW_SHOWNORMAL);
        output.write(new byte[12]);

        writeStringData(output, normalized);
        if (hasArguments)
            writeStringData(output, arguments);
        if (hasIconLocation)
            writeStringData(output, iconLocation);
        writeInt(output, 0);

        Files.write(outputFile, output.toByteArray(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    /**
     * 追加一个 StringData 字符串，格式与 Wine 的 {@code Stream_WriteString} 一致：
     * 先写 UTF-16 码元数量（含结尾空字符），再写 UTF-16LE 字符串本体（含结尾空字符）。
     */
    private static void writeStringData(@NonNull ByteArrayOutputStream output,
                                        @NonNull String value) {
        byte[] bytes = (value + '\0').getBytes(StandardCharsets.UTF_16LE);
        writeShort(output, bytes.length / 2);
        output.write(bytes, 0, bytes.length);
    }

    private static void writeShort(@NonNull ByteArrayOutputStream output, int value) {
        output.write(value & 0xFF);
        output.write((value >> 8) & 0xFF);
    }

    private static void writeInt(@NonNull ByteArrayOutputStream output, int value) {
        output.write(value & 0xFF);
        output.write((value >> 8) & 0xFF);
        output.write((value >> 16) & 0xFF);
        output.write((value >> 24) & 0xFF);
    }

    /**
     * 把形如 {@code 00021401-0000-0000-c000-000000000046} 的 GUID 字符串
     * 转换为小端序的 16 字节 CLSID。
     */
    @NonNull
    private static byte[] convertClsid(@NonNull String clsid) {
        return new byte[]{
                twoCharsToByte(clsid, 6), twoCharsToByte(clsid, 4),
                twoCharsToByte(clsid, 2), twoCharsToByte(clsid, 0),
                twoCharsToByte(clsid, 11), twoCharsToByte(clsid, 9),
                twoCharsToByte(clsid, 16), twoCharsToByte(clsid, 14),
                twoCharsToByte(clsid, 19), twoCharsToByte(clsid, 21),
                twoCharsToByte(clsid, 24), twoCharsToByte(clsid, 26),
                twoCharsToByte(clsid, 28), twoCharsToByte(clsid, 30),
                twoCharsToByte(clsid, 32), twoCharsToByte(clsid, 34)
        };
    }

    private static byte twoCharsToByte(@NonNull String value, int index) {
        return (byte) ((hexDigit(value.charAt(index)) << 4)
                | hexDigit(value.charAt(index + 1)));
    }

    private static int hexDigit(char chr) {
        int digit = Character.digit(chr, 16);
        if (digit < 0)
            throw new IllegalArgumentException("Invalid hex char: " + chr);
        return digit;
    }
}
