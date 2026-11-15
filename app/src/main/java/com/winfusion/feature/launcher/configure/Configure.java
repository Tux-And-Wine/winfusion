package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.winfusion.core.compression.CompressCallback;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

import java.util.function.Consumer;

public abstract class Configure {

    private CompressCallback progressCallback;
    private Consumer<String> warningSink;

    public abstract void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException;

    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        return 0;
    }

    public void setProgressCallback(@Nullable CompressCallback progressCallback) {
        this.progressCallback = progressCallback;
    }

    @Nullable
    protected CompressCallback getProgressCallback() {
        return progressCallback;
    }

    /**
     * 设置「不影响启动的问题」的上报出口。
     *
     * <p>由 {@code Launcher} 接到 {@code Callback#onWarning}，最终以一条土司呈现。</p>
     *
     * @param warningSink 上报出口，可为 null（此时只写日志）
     */
    public void setWarningSink(@Nullable Consumer<String> warningSink) {
        this.warningSink = warningSink;
    }

    /**
     * 上报一条不影响容器启动的问题（没声音、壁纸没画上、某个可选组件缺失之类）。
     *
     * <p>
     * 与抛 {@link LauncherException} 的区别是「要不要挡住用户进容器」：只有缺了它容器根本
     * 跑不起来的东西才抛异常。这类问题写一行日志、给用户一条土司就够——弹一个必须点确认、
     * 点完还直接退出的对话框，等于让壁纸这种纯观感的问题把整个容器锁在门外。
     * </p>
     *
     * @param message 给用户看的一句话
     */
    protected void warn(@NonNull String message) {
        Log.w("Configure", message);
        if (warningSink != null)
            warningSink.accept(message);
    }

    /**
     * 这一步失败时要不要挡住整个启动。
     *
     * <p>
     * 只有「缺了它容器根本起不来」的步骤才返回 true（rootfs、模拟器、wine 前缀、图形驱动）。
     * 音频、壁纸、函数库覆盖、DirectX 封装这些失败只让容器里的某块功能不对，容器本身照样
     * 能进——这种情况走 {@link #warn(String)}，给一条土司继续往下走，而不是弹一个点完就
     * 退出的对话框把用户锁在门外。
     * </p>
     *
     * @return true 表示失败即启动失败
     */
    public boolean isStartupCritical() {
        return true;
    }

    @StringRes
    public abstract int stageResId();
}
