package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.registry.WineRegistryConfigurator;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.setting.key.SettingOptions;

import java.nio.file.Files;
import java.nio.file.Path;

public class AudioConfigure extends Configure {

    private static final String TAG = "AudioConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        try {
            PulseAudioServer.start(profile.getRootfs().getRootfsDir());
        } catch (Exception e) {
            Log.e(TAG, "Failed to start PulseAudio.", e);
            throw new LauncherException("Failed to start PulseAudio.", e);
        }

        SettingOptions.AudioDriver driver =
                profile.getSettingWrapper().getContainerAudioDriver();
        String driverName = driver.option();

        try {
            Path userRegistry = profile.getContainer()
                    .getRegistryPath(WineRegExporter.RegType.User);
            if (Files.isRegularFile(userRegistry))
                WineRegistryConfigurator.applyAudioDriver(userRegistry, driverName);
        } catch (Exception e) {
            Log.e(TAG, "Failed to configure audio.", e);
            throw new LauncherException("Failed to configure audio.", e);
        }
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        return 0;
    }

    @Override
    public int stageResId() {
        return R.string.audio;
    }

}
