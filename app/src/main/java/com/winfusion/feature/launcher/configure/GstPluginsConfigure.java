package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.gst.GstPluginManager;
import com.winfusion.feature.launcher.Profile;

/**
 * 把用户的 GStreamer 插件禁用选择同步到 rootfs 的插件目录。
 * <p>
 * 必须紧跟 {@link RootfsConfigure}：rootfs 重装会换掉 {@code home} 之外的全部内容，
 * 被禁用的插件文件（{@code libgstX.so.disabled}）会随镜像重新变成 {@code .so}，
 * 重装后立刻同步一次即可恢复用户的禁用状态。
 * </p>
 * <p>
 * 同步失败（例如插件目录不可写）只记录日志，不阻断容器启动——禁用不生效属于可接受的降级，
 * 而为此让整个容器起不来则不可接受。
 * </p>
 */
public class GstPluginsConfigure extends Configure {

    private static final String TAG = "GstPluginsConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) {
        GstPluginManager.SyncResult result = GstPluginManager.sync(context);
        if (result.hasFailure()) {
            Log.w(TAG, "Failed to apply GStreamer plugin state for "
                    + result.failedCount() + " file(s).");
        }
    }

    @Override
    public int stageResId() {
        return R.string.gstreamer_plugins;
    }
}
