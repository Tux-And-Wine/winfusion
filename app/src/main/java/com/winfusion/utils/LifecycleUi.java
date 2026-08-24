package com.winfusion.utils;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

/**
 * 生命周期感知的主线程投递工具。
 * <p>
 * 后台任务回调 UI 的统一出口：owner 销毁后任务直接丢弃，
 * 避免后台线程（网络、解压、native 驱动回调等）把已销毁的
 * Activity/Fragment 拖在引用链上无法回收，或更新失效的视图。
 * </p>
 */
public final class LifecycleUi {

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private LifecycleUi() {
    }

    /**
     * 在主线程执行任务；owner 已销毁时立即丢弃，排队期间销毁则执行时丢弃。
     *
     * @param owner  页面生命周期拥有者（Activity / Fragment）
     * @param action 待执行的 UI 任务
     */
    public static void post(@NonNull LifecycleOwner owner, @NonNull Runnable action) {
        if (owner.getLifecycle().getCurrentState() == Lifecycle.State.DESTROYED)
            return;
        MAIN_HANDLER.post(() -> {
            if (owner.getLifecycle().getCurrentState() != Lifecycle.State.DESTROYED)
                action.run();
        });
    }
}
