package com.winfusion.core.mslink.section.block;

/**
 * ConsoleDataBlock (signature 0xA0000002) — console properties for shell links.
 * Fields are stored as raw payload after size/signature for consumers that need them.
 */
public class ConsoleDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000002;
    public static final int SIZE = 0x000000CC;

    private byte[] data;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    public byte[] getData() {
        return data;
    }

    public void setData(byte[] data) {
        this.data = data;
    }
}
