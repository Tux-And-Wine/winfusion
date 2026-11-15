package com.winfusion.feature.setting.model;

/**
 * 常量值类。
 */
public final class Constants {

    private Constants() {

    }

    public static final int FLAG_SHOW_ICON = 1;
    public static final int FLAG_SHOW_TITLE = 1 << 1;
    public static final int FLAG_SHOW_DESCRIPTION = 1 << 2;
    public static final int FLAG_SHOW_DETAILS = 1 << 3;
    public static final int FLAG_NON_RESETTABLE = 1 << 4;
    public static final int FLAG_NON_FOLLOWABLE = 1 << 5;
    /**
     * 在该项上方画一条分割线。
     * <p>
     * 供 {@code LabelModel} 当分节标题用：MD3 的分节是「一条通栏细线 + 一段标题」，
     * 线画在标题上方，用来把前后两组设置隔开。
     * </p>
     */
    public static final int FLAG_SHOW_DIVIDER = 1 << 6;
    public static final int INVALID_RES_ID = 0;
}
