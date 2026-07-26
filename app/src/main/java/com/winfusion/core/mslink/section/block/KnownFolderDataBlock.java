package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * KnownFolderDataBlock (signature 0xA000000B).
 */
public class KnownFolderDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA000000B;
    public static final int SIZE = 0x0000001C;

    private byte[] knownFolderId;
    private int offset;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    @Nullable
    public byte[] getKnownFolderId() {
        return knownFolderId;
    }

    public void setKnownFolderId(@Nullable byte[] knownFolderId) {
        this.knownFolderId = knownFolderId;
    }

    public int getOffset() {
        return offset;
    }

    public void setOffset(int offset) {
        this.offset = offset;
    }
}
