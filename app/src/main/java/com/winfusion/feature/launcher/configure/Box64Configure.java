package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.ContentManager;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * box64 这一步：定位二进制并记进 profile。
 *
 * <p>
 * 环境变量（{@code BOX64_LD_LIBRARY_PATH}、{@code BOX64_PREFER_EMULATED} 与预设里的那些）
 * 不在这里写 —— 由 {@link com.winfusion.feature.launcher.LaunchPlan} 一处算。
 * </p>
 */
public class Box64Configure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        // arm64ec 的 wine 是 aarch64 原生二进制，不经 box64
        if (profile.isArm64EC())
            return;
        setupBox64BinaryPath(profile);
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
}
