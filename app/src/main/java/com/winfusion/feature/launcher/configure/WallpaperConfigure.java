package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.wallpaper.WineThemeManager;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

import java.io.IOException;

/**
 * 应用容器的桌面壁纸与配色。
 * <p>
 * 读取容器设置中的壁纸主题字符串，按需把用户图片（或内置默认图）转换成 BMP，
 * 并写入前缀的 {@code user.reg}（{@code Control Panel\Desktop\Wallpaper} 与
 * {@code Control Panel\Colors}）。必须在 wineboot 初始化前缀之后执行。
 * </p>
 */
public class WallpaperConfigure extends Configure {

    private static final String TAG = "WallpaperConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        String value = profile.getSettingWrapper().getContainerWallpaper();
        try {
            WineThemeManager.apply(context, profile.getContainer(), value);
        } catch (IOException e) {
            Log.e(TAG, "Failed to apply wallpaper.", e);
            throw new LauncherException("Failed to apply wallpaper.", e);
        }
    }

    @Override
    public int stageResId() {
        return R.string.wallpaper;
    }
}
