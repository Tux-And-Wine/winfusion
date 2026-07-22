package com.winfusion.feature.launcher;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.feature.manager.ContentManager;

import java.io.IOException;

public final class Utils {

    private Utils() {

    }

    public static void installBuiltinWfp(@NonNull String name, @NonNull Context context,
                                         @Nullable CompressCallback callback)
            throws LauncherException {

        try {
            ContentManager.getInstance().installBuiltinWfp(name, context, callback);
        } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
            throw new LauncherException(e);
        }
    }
}
