package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * ShimDataBlock (signature 0xA0000008) — application compatibility layer name.
 * Minimum size is 0x88; actual size is variable (BlockSize field).
 */
public class ShimDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000008;
    public static final int MIN_SIZE = 0x00000088;

    private int blockSize = MIN_SIZE;
    private String layerName;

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
    public String getLayerName() {
        return layerName;
    }

    public void setLayerName(@Nullable String layerName) {
        this.layerName = layerName;
    }
}
