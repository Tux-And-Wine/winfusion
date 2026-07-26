package com.winfusion.core.mslink.section.block;

import androidx.annotation.NonNull;

/**
 * Fallback ExtraData block for unknown signatures or incomplete payloads.
 */
public class RawBlock extends BaseExtraDataBlock {

    private final int blockSize;
    private final int blockSignature;
    private final byte[] bytes;

    public RawBlock(int blockSize, int blockSignature, @NonNull byte[] bytes) {
        this.blockSize = blockSize;
        this.blockSignature = blockSignature;
        this.bytes = bytes;
    }

    /**
     * Legacy constructor: entire remaining ExtraData blob without per-block header.
     */
    public RawBlock(@NonNull byte[] bytes) {
        this(bytes.length + 8, 0, bytes);
    }

    @NonNull
    public byte[] getBytes() {
        return bytes;
    }

    @Override
    public int getBlockSignature() {
        return blockSignature;
    }

    @Override
    public int getBlockSize() {
        return blockSize;
    }
}
