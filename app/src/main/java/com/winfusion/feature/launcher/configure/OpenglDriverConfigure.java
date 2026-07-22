package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Rootfs;

import java.nio.file.Path;
import java.util.Map;

public class OpenglDriverConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) {
        Map<String, String> env = profile.getEnv();
        Rootfs rootfs = profile.getRootfs();
        Path driDir = rootfs.getRootfsDir().resolve("usr/lib/dri");

        env.put("MESA_LOADER_DRIVER_OVERRIDE", "zink");
        env.put("GALLIUM_DRIVER", "zink");
        env.put("LIBGL_DRIVERS_PATH", driDir.toString());
        env.put("DRI_DRIVER_PATH", driDir.toString());
    }

    @Override
    public int stageResId() {
        return R.string.opengl;
    }
}
