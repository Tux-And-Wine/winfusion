package com.winfusion.model;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.RootfsInstaller;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 环境配置（Rootfs + 内置 WFP 包）任务模型。
 * <p>
 * 安装耗时可能长达数分钟，放在 Activity 作用域的 ViewModel 中执行：
 * 工作线程只持有 application context，进度经 LiveData 下发，
 * 页面旋转重建后对话框与进度自动恢复，Activity 不再被后台任务持有。
 * </p>
 */
public class EnvironmentInstallViewModel extends ViewModel {

    /**
     * 环境安装进度对话框的 Fragment tag。
     * <p>
     * 首次启动的自动安装（{@code MainActivity}）与调试设置页的手动重装
     * （{@code DebugSettingsFragment}）共用同一个对话框：谁发起谁负责弹出，
     * 关闭统一交给 {@code MainActivity} 的结束回调，因此两处必须用同一个 tag。
     * </p>
     */
    public static final String PROGRESS_DIALOG_TAG = "EnvironmentInstallDialog";

    private final MutableLiveData<Integer> progressData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> errorData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> finishedData = new MutableLiveData<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean reinstalling = new AtomicBoolean();

    /**
     * 进度：null 表示不确定模式，0~100 为百分比。
     */
    @NonNull
    public LiveData<Integer> getProgressData() {
        return progressData;
    }

    /**
     * 安装结束信号（无论成败）；页面收到后关闭进度对话框并调用 {@link #consumeFinished()}。
     */
    @NonNull
    public LiveData<Boolean> getFinished() {
        return finishedData;
    }

    public void consumeFinished() {
        finishedData.setValue(null);
    }

    /**
     * 安装失败信号；由页面消费后调用 {@link #consumeError()} 清除。
     */
    @NonNull
    public LiveData<Boolean> getErrorData() {
        return errorData;
    }

    public void consumeError() {
        errorData.setValue(false);
    }

    /**
     * 首次启动时安装环境；重复调用只会启动一次。
     *
     * @param needRootfs  是否需要安装 Rootfs
     * @param needBuiltin 是否需要安装内置 WFP 包
     */
    public void startIfNeeded(boolean needRootfs, boolean needBuiltin) {
        if (!started.compareAndSet(false, true))
            return;

        Context app = WinfusionApplication.getInstance();
        WinfusionApplication.getInstance().getExecutor().execute(() -> {
            long builtinSize = BuiltinManager.getPendingDefaultSize(app);
            long rootfsSize = 0;
            boolean success = false;
            try {
                if (needRootfs)
                    rootfsSize = RootfsInstaller.getArchiveSize(app);
                final long totalSize = rootfsSize + builtinSize;
                final long rootfsPlanned = rootfsSize;

                if (needRootfs)
                    RootfsInstaller.install(app, (source, dest, size, currentRead) ->
                            postProgress((int) Math.min(100,
                                    Math.round(currentRead * 100.0 / totalSize))));
                BuiltinManager.installDefaults(app, (source, dest, size, currentRead) ->
                        postProgress((int) Math.min(100,
                                Math.round((rootfsPlanned + currentRead) * 100.0 / totalSize))));
                success = true;
            } catch (IOException | CompressorException | RuntimeException ignored) {
            }
            if (!success)
                errorData.postValue(true);
            finishedData.postValue(true);
        });
    }

    /**
     * 手动重装 Rootfs（调试设置页的“重装 Rootfs”）。
     * <p>
     * 与 {@link #startIfNeeded} 的区别：这里不受一次性闸门限制，可以反复触发；
     * 只重装 rootfs 本体（含 rootfs-extra 的字体与光标主题，两者由
     * {@code RootfsInstaller} 一起解压），随后补齐被它清掉的内置组件（wine 位于
     * {@code rootfs/opt/wine} 内，必然要跟着重解压；box64 / mesa 在 rootfs 外，
     * 仍然存在时由 {@link BuiltinManager#installDefaults} 自动跳过）。
     * </p>
     * <p>
     * 用户容器数据由 {@link RootfsInstaller} 保证保留（rootfs 重装只清 {@code home}
     * 之外的内容），所以这个操作对用户是无损的，仅用于换 rootfs 后立刻生效。
     * </p>
     *
     * @return 本次是否真的启动了重装；上一次尚未结束时返回 false
     */
    public boolean reinstallRootfs() {
        if (!reinstalling.compareAndSet(false, true))
            return false;

        Context app = WinfusionApplication.getInstance();
        WinfusionApplication.getInstance().getExecutor().execute(() -> {
            boolean success = false;
            try {
                // wine 位于 rootfs 内部，重装会被清掉，故其体积必须计入总量；
                // getPendingDefaultSize 在重装前统计（此时 wine 目录尚在、不计入），
                // 两者相加正好是本次真正需要解压的总字节数。
                final long rootfsPlanned = RootfsInstaller.getArchiveSize(app);
                final long totalSize = Math.max(1L, rootfsPlanned
                        + BuiltinManager.getPendingDefaultSize(app)
                        + BuiltinManager.getWineTotalSize(app));

                RootfsInstaller.install(app, (source, dest, size, currentRead) ->
                        postProgress((int) Math.min(100,
                                Math.round(currentRead * 100.0 / totalSize))));
                BuiltinManager.installDefaults(app, (source, dest, size, currentRead) ->
                        postProgress((int) Math.min(100,
                                Math.round((rootfsPlanned + currentRead) * 100.0 / totalSize))));
                success = true;
            } catch (IOException | CompressorException | RuntimeException ignored) {
            } finally {
                reinstalling.set(false);
            }
            if (!success)
                errorData.postValue(true);
            finishedData.postValue(true);
        });
        return true;
    }

    /**
     * 手动重装内置补充包 rootfs-extra（调试设置页的「重装字体与光标主题」）。
     * <p>
     * 只把 {@code builtin/rootfs-extra.tzst} 覆盖解到 {@code <rootfs>/usr}，不碰
     * rootfs 其它内容、容器与前缀，也不改内置版本标记，所以比 {@link #reinstallRootfs}
     * 快得多。针对的是「误删了内置字体（{@code usr/share/fonts}）或光标主题
     * （{@code usr/share/icons}）」；前缀里的 Windows 字体不用管，下次启动容器时
     * {@code WineConfigure#installFonts} 会按「缺失或大小不符才拷」补回去。
     * </p>
     *
     * @return 本次是否真的启动了重装；上一次重装（含 Rootfs / wine）尚未结束时返回 false
     */
    public boolean reinstallRootfsExtra() {
        if (!reinstalling.compareAndSet(false, true))
            return false;

        Context app = WinfusionApplication.getInstance();
        WinfusionApplication.getInstance().getExecutor().execute(() -> {
            boolean success = false;
            try {
                final long totalSize = Math.max(1L, RootfsInstaller.getExtraArchiveSize(app));
                RootfsInstaller.installExtra(app, (source, dest, size, currentRead) ->
                        postProgress((int) Math.min(100,
                                Math.round(currentRead * 100.0 / totalSize))));
                success = true;
            } catch (IOException | CompressorException | RuntimeException ignored) {
            } finally {
                reinstalling.set(false);
            }
            if (!success)
                errorData.postValue(true);
            finishedData.postValue(true);
        });
        return true;
    }

    /**
     * 手动重装内置 wine（调试设置页的「重装 wine」）。
     * <p>
     * 与 {@link #reinstallRootfs} 的区别：不碰 rootfs 本体，只删
     * {@code rootfs/opt/wine/&lt;版本&gt;} 再解压内置 wine 包，因此快得多，也不影响
     * rootfs 里的其它内容与容器。用于「wine 补丁改了但版本号没变、设备上仍是旧产物」
     * 这一场景 —— 按项目约定不按包内容/大小自动判定，改由用户手动触发。
     * </p>
     *
     * @return 本次是否真的启动了重装；上一次（含 Rootfs 重装）尚未结束时返回 false
     */
    public boolean reinstallWine() {
        if (!reinstalling.compareAndSet(false, true))
            return false;

        Context app = WinfusionApplication.getInstance();
        WinfusionApplication.getInstance().getExecutor().execute(() -> {
            boolean success = false;
            try {
                final long totalSize = Math.max(1L, BuiltinManager.getWineTotalSize(app));
                BuiltinManager.reinstallWine(app, (source, dest, size, currentRead) ->
                        postProgress((int) Math.min(100,
                                Math.round(currentRead * 100.0 / totalSize))));
                success = true;
            } catch (IOException | CompressorException | RuntimeException ignored) {
            } finally {
                reinstalling.set(false);
            }
            if (!success)
                errorData.postValue(true);
            finishedData.postValue(true);
        });
        return true;
    }

    /**
     * 手动重装全局内置组件（调试设置页的「重新解包 Box64 / Mesa 驱动」）。
     * <p>
     * 与 {@link #reinstallWine} 同类：只清掉该组件的产物与版本记录再重新解压，不碰
     * rootfs 本体、容器与前缀。用于「内置包内容改了、但版本号没变、设备上仍是旧产物」
     * 这一场景 —— 按项目约定不按包内容自动判定，改由用户手动触发。
     * </p>
     *
     * @param component 组件标识，见 {@link BuiltinManager#COMPONENT_BOX64} /
     *                  {@link BuiltinManager#COMPONENT_MESA}
     * @return 本次是否真的启动了重装；上一次（含 Rootfs / wine 重装）尚未结束时返回 false
     */
    public boolean reinstallBuiltinComponent(@NonNull String component) {
        if (!reinstalling.compareAndSet(false, true))
            return false;

        Context app = WinfusionApplication.getInstance();
        WinfusionApplication.getInstance().getExecutor().execute(() -> {
            boolean success = false;
            try {
                BuiltinManager.reinstallGlobalComponent(app, component);
                success = true;
            } catch (IOException | CompressorException | RuntimeException ignored) {
            } finally {
                reinstalling.set(false);
            }
            if (!success)
                errorData.postValue(true);
            finishedData.postValue(true);
        });
        return true;
    }

    private void postProgress(int percent) {
        progressData.postValue(percent);
    }
}
