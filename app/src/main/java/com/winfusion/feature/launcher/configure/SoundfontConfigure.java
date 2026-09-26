package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Constants;
import com.winfusion.feature.manager.ContentManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 把设置页勾选的音色库解析成一组可用的绝对路径。
 * <p>
 * 设置里存的是逗号分隔的文件名，都是 {@code contents/soundfont} 下的文件；
 * 这里逐个校验（存在、可读、.sf2、没有跑出该目录）后交给
 * {@link AudioConfigure} 写进 {@code WINE_MIDI_SOUNDFONT} —— 勾几个就加载几个，
 * 勾一个就是只加载它。
 * </p>
 */
public class SoundfontConfigure extends Configure {

    private static final String TAG = "SoundfontConfigure";

    /** 设置里可能残留的旧值：更早的版本用 {@code builtin} 表示内置音色库。 */
    private static final String LEGACY_BUILTIN = "builtin";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        // 默认值就是内置音色库，先确保它解压好了：全新安装后直接启动容器时，
        // 它还没被任何一次「内容管理」页面解压过。
        ContentManager.getInstance().ensureBuiltinSoundfont();

        Path directory = profile.getFilesDir()
                .resolve(Constants.Contents)
                .resolve(Constants.Soundfont)
                .normalize();

        List<String> names = profile.getSettingWrapper().getContainerAudioMIDISoundFonts();
        List<Path> paths = resolve(directory, names);

        // 勾的那些一个都不在了（被删掉或改了名）：退回内置音色库。
        // 一个音色库都没有时每个通道都拿不到音色、整个 MIDI 就是静音，
        // 那不是设置页里能看出来的状态。
        if (paths.isEmpty() && !names.contains(Constants.BuiltinSoundfont))
            paths = resolve(directory, Collections.singletonList(Constants.BuiltinSoundfont));

        if (paths.isEmpty()) {
            // 降级 = 不注入 WINE_MIDI_SOUNDFONT，交给 Wine 侧按它自己的目录找。
            // 音色库不可用不该让整个容器起不来：MIDI 只是容器里的一项功能。
            Log.w(TAG, "No usable MIDI SoundFont, not injecting "
                    + "WINE_MIDI_SOUNDFONT (configured: " + String.join(",", names) + ")");
            return;
        }

        profile.setSoundfontPaths(paths);
    }

    /**
     * 把一组文件名解析成确实可用的绝对路径，不可用的逐个跳过。
     *
     * @param directory {@code contents/soundfont} 目录
     * @param names     音色库文件名列表
     * @return 可用的绝对路径，按传入顺序
     */
    @NonNull
    private List<Path> resolve(@NonNull Path directory, @NonNull List<String> names) {
        List<Path> paths = new ArrayList<>();
        Path realDirectory;

        try {
            realDirectory = directory.toRealPath();
        } catch (IOException e) {
            Log.w(TAG, "SoundFont directory is not available: " + directory, e);
            return paths;
        }

        for (String name : names) {
            String fileName = LEGACY_BUILTIN.equals(name) ? Constants.BuiltinSoundfont : name;
            Path path = directory.resolve(fileName).normalize();

            if (!path.startsWith(directory) || !Files.isRegularFile(path) ||
                    !Files.isReadable(path) ||
                    !fileName.toLowerCase(Locale.ROOT).endsWith(".sf2")) {
                Log.w(TAG, "MIDI SoundFont is not available, skipping: " + fileName);
                continue;
            }

            try {
                Path realPath = path.toRealPath();
                if (!realPath.startsWith(realDirectory)) {
                    Log.w(TAG, "MIDI SoundFont escapes the soundfont directory, skipping: "
                            + fileName);
                    continue;
                }
                paths.add(realPath);
            } catch (IOException e) {
                Log.w(TAG, "Failed to resolve MIDI SoundFont, skipping: " + fileName, e);
            }
        }
        return paths;
    }

    @Override
    public int stageResId() {
        return R.string.soundfont;
    }
}
