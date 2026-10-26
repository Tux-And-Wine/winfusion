package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.ContentManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class Box64Configure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        if (profile.isArm64EC())
            return;
        setupBox64BinaryPath(profile);
        setupEnv(profile, context);
    }

    @Override
    public int stageResId() {
        return R.string.box64;
    }

    private void setupBox64BinaryPath(@NonNull Profile profile) throws LauncherException {
        String box64Version = profile.getSettingWrapper().getContainerBox64Version();
        if (box64Version.isEmpty())
            box64Version = BUILTIN_BOX64_VERSION;

        Path box64BinaryPath = BuiltinManager.getBox64Dir().resolve("box64");
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(
                box64Version, WfpType.Box64);
        if (wfpDir != null)
            box64BinaryPath = wfpDir.resolve("box64");
        if (!Files.isRegularFile(box64BinaryPath))
            throw new LauncherException("Box64 binary is not found: " + box64Version);

        profile.setBox64BinaryPath(box64BinaryPath);
    }

    private void setupEnv(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        Map<String, String> env = profile.getEnv();
        String sysLibDir = Build.SUPPORTED_ABIS[0].contains("64") ? "lib64" : "lib";
        /* rootfs 里的库全部在 usr/lib：wrapper 库（wayland / xkbcommon / pulse 等）都是
         * dlopen 的原生 aarch64 版本，没有 wrapper 的 x86-64 库也装在同一棵树里。 */
        env.put("BOX64_LD_LIBRARY_PATH", profile.getRootfs().getRootfsDir()
                .resolve("usr/lib").toString()
                + ":/system/" + sysLibDir
                + ":/vendor/" + sysLibDir);
        env.put("BOX64_PREFER_EMULATED", "1");

        String presetName = profile.getSettingWrapper().getContainerBox64Preset();
        Box64Preset preset = Box64PresetManager.findPreset(context, presetName);
        if (preset == null)
            return;
        for (EnvItem item : preset.getEnvItems())
            env.put(item.getKey(), item.getValue());
    }
}
