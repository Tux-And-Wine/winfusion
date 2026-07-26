package com.winfusion.core.mslink.section.block;

/**
 * SpecialFolderDataBlock (signature 0xA0000005).
 */
public class SpecialFolderDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000005;
    public static final int SIZE = 0x00000010;

    private int specialFolderId;
    private int offset;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    public int getSpecialFolderId() {
        return specialFolderId;
    }

    public void setSpecialFolderId(int specialFolderId) {
        this.specialFolderId = specialFolderId;
    }

    public int getOffset() {
        return offset;
    }

    public void setOffset(int offset) {
        this.offset = offset;
    }
}
