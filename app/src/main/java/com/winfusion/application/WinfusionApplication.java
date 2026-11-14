package com.winfusion.application;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.DynamicColors;
import com.winfusion.utils.ProcessCleanup;

import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class WinfusionApplication extends Application {

    @SuppressLint("StaticFieldLeak")
    private static WinfusionApplication instance;

    private ThreadPoolExecutor mThreadPoolExecutor;
    private final CopyOnWriteArraySet<Activity> mActivities = new CopyOnWriteArraySet<>();
    private Activity currentActivity = null;

    public static WinfusionApplication getInstance() {
        return instance;
    }

    public WinfusionApplication() {
        super();
        instance = this;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // Android 12+（API 31+）由系统壁纸取色改写 MD3 color role；低版本自动跳过，
        // 继续使用父主题的 Theme.Material3 基线色板。必须在任何 Activity 创建之前调用。
        DynamicColors.applyToActivitiesIfAvailable(this);
        registerActivityLifecycleCallbacks(mActivityLifecycleCallbacks);
        mThreadPoolExecutor = new ThreadPoolExecutor(4, 16, 10,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        // 仅在主进程清理孤儿进程。应用存在多个进程（如分析用远程进程），
        // 它们同样会走到 onCreate，若在其中清理，会把主进程正在运行的 wine 会话
        // 误判为孤儿并杀掉，导致容器启动中途被打断。
        if (isMainProcess())
            mThreadPoolExecutor.execute(ProcessCleanup::cleanup);
    }

    private boolean isMainProcess() {
        String processName = getProcessName();
        return processName == null || processName.equals(getPackageName());
    }

    private final ActivityLifecycleCallbacks mActivityLifecycleCallbacks = new ActivityLifecycleCallbacks() {
        @Override
        public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
            mActivities.add(activity);
        }

        @Override
        public void onActivityStarted(@NonNull Activity activity) {

        }

        @Override
        public void onActivityResumed(@NonNull Activity activity) {
            currentActivity = activity;
        }

        @Override
        public void onActivityPaused(@NonNull Activity activity) {
            currentActivity = null;
        }

        @Override
        public void onActivityStopped(@NonNull Activity activity) {

        }

        @Override
        public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {

        }

        @Override
        public void onActivityDestroyed(@NonNull Activity activity) {
            mActivities.remove(activity);
        }
    };

    @NonNull
    public ExecutorService getExecutor() {
        return mThreadPoolExecutor;
    }

    public void finishAllActivities() {
        for (Activity activity : mActivities) {
            if (!activity.isFinishing())
                activity.finish();
        }
    }

    @Nullable
    public synchronized Activity requireCurrentActivity() {
        return currentActivity;
    }
}

