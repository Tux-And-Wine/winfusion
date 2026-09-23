package com.winfusion.core.elf;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * ELF 文件的机器架构（{@code e_machine}）探测。
 * <p>
 * 只读文件头的前 20 字节，走纯 Java —— {@link ElfFile} 那套 JNI/patchelf 并不暴露
 * {@code e_machine}，而「这个 wine 二进制到底是 aarch64 还是 x86_64」是启动分派的唯一
 * 依据（aarch64 → 原生跑 + FEX 转译 PE，x86_64 → 交给 box64），必须能在 Java 侧直接判。
 * </p>
 * <p>
 * 判据是 {@code e_ident} 魔数与 {@code e_machine}：{@code 0xB7}(183) 为 AArch64，
 * {@code 0x3E}(62) 为 x86_64，其余归入 {@link #OTHER}。多字节字段的字节序按
 * {@code EI_DATA} 取。
 * </p>
 */
public enum ElfArch {

    /**
     * AArch64（{@code EM_AARCH64} = 183）。
     */
    AARCH64,

    /**
     * x86_64（{@code EM_X86_64} = 62）。
     */
    X86_64,

    /**
     * 是 ELF，但机器码不是上面两种（或该机器码不在认识范围内）。
     */
    OTHER;

    /**
     * AArch64 的 {@code e_machine} 取值。
     */
    private static final int EM_AARCH64 = 0xB7;

    /**
     * x86_64 的 {@code e_machine} 取值。
     */
    private static final int EM_X86_64 = 0x3E;

    private static final byte[] MAGIC = {0x7F, 'E', 'L', 'F'};

    /**
     * {@code e_ident} 的长度。
     */
    private static final int EI_NIDENT = 16;

    /**
     * {@code e_ident} 中 {@code EI_DATA} 的下标：1 为小端，2 为大端。
     */
    private static final int EI_DATA_INDEX = 5;

    /**
     * {@code e_machine} 的下标（{@code e_ident} 之后隔一个 {@code e_type}）。
     */
    private static final int E_MACHINE_INDEX = EI_NIDENT + 2;

    /**
     * 需要读到的头长度。
     */
    private static final int HEADER_SIZE = E_MACHINE_INDEX + 2;

    private static final byte ELFDATA2LSB = 1;
    private static final byte ELFDATA2MSB = 2;

    /**
     * 探测文件的 ELF 架构。
     *
     * @param file 目标文件
     * @return 架构；不是 ELF 文件、或读不出来时返回 {@code null}
     */
    @Nullable
    public static ElfArch detect(@NonNull Path file) {
        byte[] header = readHeader(file);
        if (header == null)
            return null;

        for (int i = 0; i < MAGIC.length; i++) {
            if (header[i] != MAGIC[i])
                return null;
        }

        int machine;
        byte data = header[EI_DATA_INDEX];
        if (data == ELFDATA2LSB) {
            machine = (header[E_MACHINE_INDEX] & 0xFF)
                    | ((header[E_MACHINE_INDEX + 1] & 0xFF) << 8);
        } else if (data == ELFDATA2MSB) {
            machine = ((header[E_MACHINE_INDEX] & 0xFF) << 8)
                    | (header[E_MACHINE_INDEX + 1] & 0xFF);
        } else {
            // 既不是小端也不是大端：文件损坏或不完整
            return null;
        }

        return switch (machine) {
            case EM_AARCH64 -> AARCH64;
            case EM_X86_64 -> X86_64;
            default -> OTHER;
        };
    }

    /**
     * 读出文件头的前 {@link #HEADER_SIZE} 字节。
     * <p>
     * 不用 {@code InputStream.readNBytes}：它要 API 33，本项目 minSdk 为 28。
     * </p>
     *
     * @param file 目标文件
     * @return 头字节；文件短于头长度或读取失败时返回 {@code null}
     */
    @Nullable
    private static byte[] readHeader(@NonNull Path file) {
        byte[] header = new byte[HEADER_SIZE];
        try (InputStream inStream = Files.newInputStream(file)) {
            int offset = 0;
            while (offset < HEADER_SIZE) {
                int read = inStream.read(header, offset, HEADER_SIZE - offset);
                if (read < 0)
                    return null;
                offset += read;
            }
        } catch (IOException e) {
            return null;
        }
        return header;
    }
}
