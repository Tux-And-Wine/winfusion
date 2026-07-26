package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * IconEnvironmentDataBlock (signature 0xA0000007).
 * Same layout as EnvironmentVariableDataBlock but for the icon location path.
 */
public class IconEnvironmentDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000007;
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

    @Nullable
    public String getTarget() {
        if (targetUnicode != null && !targetUnicode.isEmpty())
            return targetUnicode;
        return targetAnsi;
    }
}
