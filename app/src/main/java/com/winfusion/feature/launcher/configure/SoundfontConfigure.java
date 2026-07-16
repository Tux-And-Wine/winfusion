package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Constants;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public class SoundfontConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        String filename = profile.getSettingWrapper()
                .getContainerAudioMIDISoundFont();
        if (filename.isEmpty())
            return;
        if (filename.equals("builtin"))
            filename = Constants.BuiltinSoundfont;

        Path directory = profile.getFilesDir()
                .resolve(Constants.Contents)
                .resolve(Constants.Soundfont)
                .normalize();
        Path path = directory.resolve(filename).normalize();
        if (!path.startsWith(directory) || !profile.isSoundfontAvailable(filename) ||
            !Files.isRegularFile(path) || !Files.isReadable(path))
            throw new LauncherException("MIDI SoundFont is not available: " + filename);
        if (!filename.toLowerCase(Locale.ROOT).endsWith(".sf2"))
            throw new LauncherException("Unsupported MIDI SoundFont: " + filename);
        try {
            Path realDirectory = directory.toRealPath();
            Path realPath = path.toRealPath();
            if (!realPath.startsWith(realDirectory))
                throw new LauncherException("Invalid MIDI SoundFont path: " + filename);
            profile.setSoundfontPath(realPath);
        } catch (IOException e) {
            throw new LauncherException("Failed to resolve MIDI SoundFont: " + filename, e);
        }
    }

    @Override
    public int stageResId() {
        return R.string.soundfont;
    }
}
