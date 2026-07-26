package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * VistaAndAboveIDListDataBlock (signature 0xA000000C).
 * Contains an alternate IDList; size is variable (minimum 0x0A).
 */
public class VistaAndAboveIDListDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA000000C;
    public static final int MIN_SIZE = 0x0000000A;

    private int blockSize = MIN_SIZE;
    private byte[] idList;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return blockSize;
    }

    public void setBlockSize(int blockSize) {
        this.blockSize = blockSize;
    }

    @Nullable
    public byte[] getIdList() {
        return idList;
    }

    public void setIdList(@Nullable byte[] idList) {
        this.idList = idList;
    }
}
