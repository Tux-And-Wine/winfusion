package com.winfusion.feature.launcher.configure;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

public class XkbConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        // 变量名必须是 XKB_CONFIG_ROOT：libxkbcommon / libxkbregistry 只认这个名字
        // （见 rootfs 内 usr/lib/libxkbcommon.so 的字符串表，没有 XDG_CONFIG_ROOT）。
        // 那两个 .so 的默认根被编成了 /data/data/<包名>/files/rootfs/usr/share/X11/xkb，
        // 换个包名（debug 后缀、改名）就失配，所以在这里显式给出。
        // 指向 xkeyboard-config-2：它同时含 rules/ symbols/ keycodes/ types/ compat/，
        // 正是 libxkbcommon 需要的根（usr/share/X11/xkb 只是指向它的软链接）。
        profile.getEnv().put("XKB_CONFIG_ROOT", profile.getRootfs().getXkbDir().toString());
    }

    @Override
    public int stageResId() {
        return R.string.xkb;
    }
}
