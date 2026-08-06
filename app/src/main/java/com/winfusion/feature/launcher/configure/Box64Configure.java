package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetParser;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

public class Box64Configure extends Configure {

    private static final String BOX64_PRESETS_ASSET = "builtin/box64_presets.json";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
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

        Wfp wfp = profile.getWfpContent(box64Version);
        if (wfp == null || wfp.getWfpHome() == null)
            throw new LauncherException("Box64 is not found: " + box64Version);

        Path box64BinaryPath = Paths.get(wfp.getWfpHome(), "box64");
        if (!Files.isRegularFile(box64BinaryPath))
            throw new LauncherException("Box64 binary is not found: " + box64Version);

        profile.setBox64BinaryPath(box64BinaryPath);
    }

    private void setupEnv(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        Map<String, String> env = profile.getEnv();
        env.put("BOX64_LD_LIBRARY_PATH", profile.getRootfs().getRootfsDir()
                .resolve("usr/lib-x86_64").toString());
        env.put("BOX64_PREFER_EMULATED", "1");

        String presetName = profile.getSettingWrapper().getContainerBox64Preset();
        for (EnvItem item : loadPreset(presetName, context))
            env.put(item.getKey(), item.getValue());
    }

    @NonNull
    private static List<EnvItem> loadPreset(@NonNull String presetName, @NonNull Context context)
            throws LauncherException {
        try {
            for (Box64Preset preset : Box64PresetParser.parseFromAssets(BOX64_PRESETS_ASSET, context)) {
                if (preset.getName().equals(presetName))
                    return preset.getEnvItems();
            }
            return List.of();
        } catch (IOException | Box64ProfileBadFormatException e) {
            throw new LauncherException(e);
        }
    }
}
