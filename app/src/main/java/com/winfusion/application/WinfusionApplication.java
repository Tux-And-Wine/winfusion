package com.winfusion.application;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;

import com.google.android.material.color.DynamicColors;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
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
    /** 换肤要等当前这一轮消息跑完（对话框先关掉）再动手。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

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
        // 深浅色必须在任何 Activity 创建之前定下来，晚于第一个 Activity 就不会重新套用了。
        applyDarkMode();
        // 动态取色不在这里一次性注册：它是「外观」里的一项开关，改了要能立刻生效，
        // 而 DynamicColors.applyToActivitiesIfAvailable 注册的回调撤不掉 —— 关掉之后
        // 新建的 Activity 照样会被改成壁纸配色。改成在下面的 onActivityPreCreated
        // 里按当前设置逐个应用，改完重建一次 Activity 就切换过来了。
        registerActivityLifecycleCallbacks(mActivityLifecycleCallbacks);
        mThreadPoolExecutor = new ThreadPoolExecutor(4, 16, 10,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        // 仅在主进程清理孤儿进程。应用存在多个进程（如分析用远程进程），
        // 它们同样会走到 onCreate，若在其中清理，会把主进程正在运行的 wine 会话
        // 误判为孤儿并杀掉，导致容器启动中途被打断。
        if (isMainProcess())
            mThreadPoolExecutor.execute(ProcessCleanup::cleanup);
    }

    /**
     * 把设置里的深浅色模式应用到整个应用。
     * <p>
     * 设置项改完调这个方法即可：已打开的页面由 AppCompat 自己重建，调用方不用再手动刷新。
     * </p>
     */
    public void applyDarkMode() {
        AppCompatDelegate.setDefaultNightMode(
                toNightMode(GlobalSettingsConfig.getInstance().getDarkMode()));
    }

    /**
     * 「外观」里的设置改完之后调用，让改动生效。
     * <p>
     * 延后一拍再动手：设置项的回调夹在对话框「写值 → dismiss」中间，当场换肤会把
     * 正在关闭的对话框一起卷进重建。这里不挂 LifecycleOwner —— 换肤要作用在重建后的
     * 那个页面上，当前页面销毁了也得继续执行。
     * </p>
     */
    public void applyAppearanceChange() {
        mainHandler.post(() -> {
            int target = toNightMode(GlobalSettingsConfig.getInstance().getDarkMode());
            if (AppCompatDelegate.getDefaultNightMode() != target) {
                // 夜间模式变了：AppCompat 会重建已打开的页面，重建过程中动态取色
                // 也会按当前设置重新套一遍，不用再单独处理。
                AppCompatDelegate.setDefaultNightMode(target);
                return;
            }
            // 只有动态取色变了：它是在 Activity 创建之前套的主题叠加层，
            // 光改设置不会自动生效，必须重建一次。
            Activity activity = requireCurrentActivity();
            if (activity != null && !activity.isFinishing())
                activity.recreate();
        });
    }

    /**
     * 把设置里的深浅色模式翻译成 {@link AppCompatDelegate} 的夜间模式常量。
     *
     * @param mode 设置中的模式
     * @return {@code AppCompatDelegate} 的 MODE_NIGHT_* 常量
     */
    private static int toNightMode(@NonNull SettingOptions.DarkMode mode) {
        return switch (mode) {
            case Light -> AppCompatDelegate.MODE_NIGHT_NO;
            case Dark -> AppCompatDelegate.MODE_NIGHT_YES;
            case FollowSystem -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        };
    }

    private boolean isMainProcess() {
        String processName = getProcessName();
        return processName == null || processName.equals(getPackageName());
    }

    private final ActivityLifecycleCallbacks mActivityLifecycleCallbacks = new ActivityLifecycleCallbacks() {
        /**
         * 在 Activity 的 onCreate 之前套上动态取色。
         * <p>
         * 必须赶在内容视图创建之前，晚一步主题就已经套用完了 —— 这也是 material 库自己
         * 用这个回调的原因。API 29 才有这个回调，而动态取色本身要 Android 12 才生效，
         * 更低版本不会走到这里，不需要额外兜底。
         * </p>
         */
        @Override
        public void onActivityPreCreated(@NonNull Activity activity,
                                         @Nullable Bundle savedInstanceState) {
            if (GlobalSettingsConfig.getInstance().isDynamicColorEnabled())
                DynamicColors.applyToActivityIfAvailable(activity);
        }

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

