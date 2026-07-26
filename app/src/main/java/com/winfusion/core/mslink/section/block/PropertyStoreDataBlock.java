package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * PropertyStoreDataBlock (signature 0xA0000009) — serialized property store.
 * Size is variable (minimum 0x0C including header).
 */
public class PropertyStoreDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000009;
    public static final int MIN_SIZE = 0x0000000C;

    private int blockSize = MIN_SIZE;
    private byte[] propertyStore;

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
    public byte[] getPropertyStore() {
        return propertyStore;
    }

    public void setPropertyStore(@Nullable byte[] propertyStore) {
        this.propertyStore = propertyStore;
    }
}
