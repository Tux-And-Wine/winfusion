package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * DarwinDataBlock (signature 0xA0000006) — Windows Installer application path.
 */
public class DarwinDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000006;
    public static final int SIZE = 0x00000314;
    public static final int ANSI_SIZE = 260;
    public static final int UNICODE_SIZE = 520;

    private String darwinDataAnsi;
    private String darwinDataUnicode;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    @Nullable
    public String getDarwinDataAnsi() {
        return darwinDataAnsi;
    }

    public void setDarwinDataAnsi(@Nullable String darwinDataAnsi) {
        this.darwinDataAnsi = darwinDataAnsi;
    }

    @Nullable
    public String getDarwinDataUnicode() {
        return darwinDataUnicode;
    }

    public void setDarwinDataUnicode(@Nullable String darwinDataUnicode) {
        this.darwinDataUnicode = darwinDataUnicode;
    }

    @Nullable
    public String getDarwinData() {
        if (darwinDataUnicode != null && !darwinDataUnicode.isEmpty())
            return darwinDataUnicode;
        return darwinDataAnsi;
    }
}
