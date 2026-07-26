package com.winfusion.core.mslink.section.block;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * EnvironmentVariableDataBlock (signature 0xA0000001).
 * <p>
 * Contains ANSI (MAX_PATH) and Unicode (MAX_PATH) environment strings that can
 * expand to the link target path when StringData/LinkInfo paths are incomplete.
 */
public class EnvironmentVariableDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000001;
    public static final int SIZE = 0x00000314;
    public static final int ANSI_SIZE = 260;
    public static final int UNICODE_SIZE = 520;

    private String targetAnsi;
    private String targetUnicode;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    @Nullable
    public String getTargetAnsi() {
        return targetAnsi;
    }

    @Nullable
    public String getTargetUnicode() {
        return targetUnicode;
    }

    public void setTargetAnsi(@Nullable String targetAnsi) {
        this.targetAnsi = targetAnsi;
    }

    public void setTargetUnicode(@Nullable String targetUnicode) {
        this.targetUnicode = targetUnicode;
    }

    /**
     * Preferred target string (Unicode if present, otherwise ANSI).
     */
    @Nullable
    public String getTarget() {
        if (targetUnicode != null && !targetUnicode.isEmpty())
            return targetUnicode;
        return targetAnsi;
    }
}
