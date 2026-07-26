package com.winfusion.core.mslink.section.block;

/**
 * ConsoleFEDataBlock (signature 0xA0000004) — console code page.
 */
public class ConsoleFEDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000004;
    public static final int SIZE = 0x0000000C;

    private int codePage;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    public int getCodePage() {
        return codePage;
    }

    public void setCodePage(int codePage) {
        this.codePage = codePage;
    }
}
