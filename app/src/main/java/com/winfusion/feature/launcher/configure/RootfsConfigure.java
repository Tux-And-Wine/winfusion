package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.gst.GstPluginManager;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;

import java.io.IOException;

/**
 * 根文件系统这一步：把 rootfs 装上（需要时）、把 GStreamer 插件状态同步好、把容器主目录挂出去。
 *
 * <p>
 * 这里不再写环境变量 —— 那些都由 {@link com.winfusion.feature.launcher.LaunchPlan} 一处算。
 * 这一步只负责让 rootfs 里的文件与目录处于「后面几步能直接用」的状态。
 * </p>
 */
public class RootfsConfigure extends Configure {

    private static final String TAG = "RootfsConfigure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        installRootfsIfNeeded(context);
        // 紧跟 rootfs：重装会把插件目录里的禁用重命名一起换掉，需立即重新同步。
        syncGstPlugins(context);
        createUserHomeSymlink(profile);
    }

    @Override
    public int stageResId() {
        return R.string.rootfs;
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (!RootfsInstaller.needsInstall(context))
            return 0;
        try {
            return RootfsInstaller.getArchiveSize(context);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    private void installRootfsIfNeeded(@NonNull Context context) throws LauncherException {
        if (!RootfsInstaller.needsInstall(context))
            return;
        try {
            RootfsInstaller.install(context, getProgressCallback());
        } catch (IOException | CompressorException e) {
            throw new LauncherException(e);
        }
    }

    /**
     * 把设置里勾掉的插件在 rootfs 插件目录里改名停用（幂等）。
     * <p>
     * 失败只记警告：插件状态没同步上顶多是某些格式解不了，不该让人进不去容器。
     * </p>
     */
    private void syncGstPlugins(@NonNull Context context) {
        GstPluginManager.SyncResult result = GstPluginManager.sync(context);
        if (result.hasFailure()) {
            Log.w(TAG, "Failed to apply GStreamer plugin state for "
                    + result.failedCount() + " file(s).");
        }
    }

    private void createUserHomeSymlink(@NonNull Profile profile) throws LauncherException {
        try {
            profile.getRootfs().createUserHomeSymlink(profile.getContainer().getHomeDir());
        } catch (IOException e) {
            throw new LauncherException("Failed to create user home symlink.", e);
        }
    }
}
