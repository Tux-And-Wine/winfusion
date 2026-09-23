package com.winfusion.core.soundfont;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 读出 SF2（SoundFont 2）文件里的预置列表（bank / program / 名称）。
 * <p>
 * 用途：调试页要在「不启动合成器」的前提下把 soundfont 里的乐器列出来给用户选。
 * 走的是文件本身而不是 fluidsynth 的 {@code inst}/{@code fonts} 命令——后两者的输出
 * 是写进合成器 stdout 的文本，拿回来还得解析，而合成器没起来时还问不了。
 * </p>
 * <p>
 * 只读 {@code LIST/pdta/phdr} 一块，流式跳过其余内容，不会把上白 MB 的 soundfont
 * 读进内存。解析全程防御式：任何结构异常都退化成空列表（调用方按「没有乐器可选」处理），
 * 不抛异常给界面。
 * </p>
 * <p>
 * {@code phdr} 记录布局（SF2 规范 {@code preset header}）：名称 20 字节（NUL 结尾），
 * 其后依次是 {@code wPreset}(2) / {@code wBank}(2) / {@code wPresetBagNdx}(2) +
 * 三个 DWORD，共 38 字节；整块的最后一条是固定的终止记录（名为 {@code EOP}），不算预置。
 * 值得注意的是 {@code wPreset} 在 {@code wBank} 之前——顺序反了会得到一堆编号错位的乐器。
 * </p>
 */
public final class SoundFontPresets {

    private static final String TAG = "SoundfontPresets";

    /** {@code phdr} 每条记录固定 38 字节。 */
    private static final int PHDR_ENTRY_SIZE = 38;
    /** {@code phdr} 记录里预置名占 20 字节。 */
    private static final int PHDR_NAME_SIZE = 20;
    /** 一个 soundfont 最多认这么多条预置，免得损坏文件把界面拖死。 */
    private static final int MAX_PRESETS = 1024;

    private static final int FOURCC_RIFF = 0x52494646; // 'RIFF'
    private static final int FOURCC_sfbk = 0x7366626B; // 'sfbk'
    private static final int FOURCC_LIST = 0x4C495354; // 'LIST'
    private static final int FOURCC_pdta = 0x70647461; // 'pdta'
    private static final int FOURCC_phdr = 0x70686472; // 'phdr'

    /** 解码预置名时的兜底字符集名：中文 soundfont 常见 GBK。 */
    private static final String FALLBACK_CHARSET = "GBK";

    private SoundFontPresets() {
    }

    /**
     * 一条预置，也就是界面上的「一个乐器」。
     *
     * @param bank    bank 号，128 表示鼓组
     * @param program 音色号，0 ~ 127
     * @param name    预置名（来自文件，已去掉尾部空白）
     */
    public record Preset(int bank, int program, @NonNull String name) {

        /** 界面上展示的名字，例如 {@code 000:000 Acoustic Grand Piano}。 */
        @NonNull
        public String displayName() {
            return String.format(Locale.ROOT, "%03d:%03d %s", bank, program, name);
        }
    }

    /**
     * 读出一个 soundfont 文件里的全部预置。
     *
     * @param file soundfont 文件
     * @return 预置列表；文件不存在、不是 SF2 或结构损坏时返回空列表
     */
    @NonNull
    public static List<Preset> read(@NonNull Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return read(in);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to read presets from " + file + ": " + e);
            return Collections.emptyList();
        }
    }

    // ------------------------------------------------------------------ 解析

    @NonNull
    private static List<Preset> read(@NonNull InputStream in) throws IOException {
        if (readFourcc(in) != FOURCC_RIFF)
            return Collections.emptyList();
        if (readSizeLE(in) < 0)
            return Collections.emptyList();
        if (readFourcc(in) != FOURCC_sfbk)
            return Collections.emptyList();

        // 顶层是 INFO / sdta / pdta 三个 LIST，只有 pdta 里有 phdr
        while (true) {
            int id = readFourcc(in);
            if (id < 0)
                return Collections.emptyList();
            long size = readSizeLE(in);
            if (size < 0)
                return Collections.emptyList();

            if (id != FOURCC_LIST) {
                skipFully(in, size);
            } else {
                // LIST 的长度包含了 4 字节的 list type
                int type = readFourcc(in);
                if (type < 0)
                    return Collections.emptyList();
                long body = size - 4;
                if (type == FOURCC_pdta) {
                    List<Preset> presets = readPdta(in, body);
                    if (!presets.isEmpty())
                        return presets;
                } else {
                    skipFully(in, body);
                }
            }
            // RIFF 的每个块都按偶数字节对齐
            if ((size & 1) != 0 && in.read() < 0)
                return Collections.emptyList();
        }
    }

    /**
     * 在 {@code pdta} 里找 {@code phdr}，读完对应的字节数以保证流位置正确。
     */
    @NonNull
    private static List<Preset> readPdta(@NonNull InputStream in, long bodySize) throws IOException {
        long remaining = bodySize;
        while (remaining >= 8) {
            int id = readFourcc(in);
            long size = readSizeLE(in);
            remaining -= 8;
            if (id < 0 || size < 0 || size > remaining)
                return Collections.emptyList();

            if (id == FOURCC_phdr)
                return parsePresetHeaders(in, size);

            skipFully(in, size);
            remaining -= size;
            if ((size & 1) != 0 && remaining > 0) {
                if (in.read() < 0)
                    return Collections.emptyList();
                remaining--;
            }
        }
        return Collections.emptyList();
    }

    /**
     * 读 {@code phdr} 块。无论解析结果如何都会精确吃掉 {@code chunkSize} 字节。
     */
    @NonNull
    private static List<Preset> parsePresetHeaders(@NonNull InputStream in, long chunkSize)
            throws IOException {
        long entries = Math.min(chunkSize / PHDR_ENTRY_SIZE, MAX_PRESETS + 1L);
        byte[] record = new byte[PHDR_ENTRY_SIZE];
        ArrayList<Preset> presets = new ArrayList<>();
        long consumed = 0;

        for (long i = 0; i < entries; i++) {
            readFully(in, record);
            consumed += PHDR_ENTRY_SIZE;
            if (presets.size() >= MAX_PRESETS)
                continue;
            Preset preset = parseRecord(record);
            if (preset != null)
                presets.add(preset);
        }
        skipFully(in, chunkSize - consumed);
        return presets;
    }

    /**
     * 解析一条 {@code phdr} 记录。
     *
     * @return 终止记录（{@code EOP}）、名字为空或编号越界时返回 null
     */
    @Nullable
    private static Preset parseRecord(@NonNull byte[] record) {
        int length = 0;
        while (length < PHDR_NAME_SIZE && record[length] != 0)
            length++;
        String name = decodeName(record, length);
        if (name.isEmpty() || name.equals("EOP"))
            return null;

        // 注意顺序：wPreset 在前、wBank 在后
        int program = u16le(record, PHDR_NAME_SIZE);
        int bank = u16le(record, PHDR_NAME_SIZE + 2);
        if (program > 127 || bank > 16383)
            return null;
        return new Preset(bank, program, name);
    }

    /**
     * 把名字字节解成字符串。
     * <p>
     * 先按 UTF-8 解（现代文件的常态）；出现替换字符说明不是 UTF-8，再试 GBK
     * （中文 soundfont 常见），都不行就退回 ISO-8859-1 —— 它是单字节到单字符的
     * 无损映射，至少不会丢信息或变成一串问号。
     * </p>
     */
    @NonNull
    private static String decodeName(@NonNull byte[] record, int length) {
        String utf8 = new String(record, 0, length, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') < 0)
            return utf8.trim();
        try {
            return new String(record, 0, length, Charset.forName(FALLBACK_CHARSET)).trim();
        } catch (RuntimeException e) {
            return new String(record, 0, length, StandardCharsets.ISO_8859_1).trim();
        }
    }

    /**
     * 小端 16 位无符号数。
     */
    private static int u16le(@NonNull byte[] buffer, int offset) {
        return (buffer[offset] & 0xFF) | ((buffer[offset + 1] & 0xFF) << 8);
    }

    // ------------------------------------------------------------------ 流工具

    /**
     * 读 4 字节大端 fourcc。
     *
     * @return fourcc；文件不足 4 字节或已到末尾时返回 -1
     */
    private static int readFourcc(@NonNull InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0)
            return -1;
        int b1 = in.read();
        int b2 = in.read();
        int b3 = in.read();
        if (b1 < 0 || b2 < 0 || b3 < 0)
            return -1;
        return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
    }

    /**
     * 读 4 字节小端长度（RIFF 的长度字段是无符号的）。
     *
     * @return 长度；不足 4 字节时返回 -1
     */
    private static long readSizeLE(@NonNull InputStream in) throws IOException {
        long value = 0;
        for (int i = 0; i < 4; i++) {
            int b = in.read();
            if (b < 0)
                return -1;
            value |= (long) (b & 0xFF) << (8 * i);
        }
        return value;
    }

    private static void readFully(@NonNull InputStream in, @NonNull byte[] buffer)
            throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = in.read(buffer, offset, buffer.length - offset);
            if (read < 0)
                throw new EOFException();
            offset += read;
        }
    }

    private static void skipFully(@NonNull InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0)
                    throw new EOFException();
                skipped = 1;
            }
            remaining -= skipped;
        }
    }
}
