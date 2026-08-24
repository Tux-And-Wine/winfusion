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

    private final MutableLiveData<Integer> progressData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> errorData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> finishedData = new MutableLiveData<>();
    private final AtomicBoolean started = new AtomicBoolean();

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

    private void postProgress(int percent) {
        progressData.postValue(percent);
    }
}
