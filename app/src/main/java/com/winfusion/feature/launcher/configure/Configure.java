package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.winfusion.core.compression.CompressCallback;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

public abstract class Configure {

    private CompressCallback progressCallback;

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

    @StringRes
    public abstract int stageResId();
}
