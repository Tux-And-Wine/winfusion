package com.winfusion.core.mslink.section.block;

import androidx.annotation.Nullable;

/**
 * TrackerDataBlock (signature 0xA0000003) — distributed link tracking data.
 */
public class TrackerDataBlock extends BaseExtraDataBlock {

    public static final int SIGNATURE = 0xA0000003;
    public static final int SIZE = 0x00000060;

    private int length;
    private int version;
    private String machineId;
    private byte[] droid;
    private byte[] droidBirth;

    @Override
    public int getBlockSignature() {
        return SIGNATURE;
    }

    @Override
    public int getBlockSize() {
        return SIZE;
    }

    public int getLength() {
        return length;
    }

    public void setLength(int length) {
        this.length = length;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    @Nullable
    public String getMachineId() {
        return machineId;
    }

    public void setMachineId(@Nullable String machineId) {
        this.machineId = machineId;
    }

    @Nullable
    public byte[] getDroid() {
        return droid;
    }

    public void setDroid(@Nullable byte[] droid) {
        this.droid = droid;
    }

    @Nullable
    public byte[] getDroidBirth() {
        return droidBirth;
    }

    public void setDroidBirth(@Nullable byte[] droidBirth) {
        this.droidBirth = droidBirth;
    }
}
