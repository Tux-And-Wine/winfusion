package com.winfusion.utils;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.util.TypedValue;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.annotation.ArrayRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;

import java.util.Objects;

/**
 * UI 相关的工具类。
 */
public final class UiUtils {

    private UiUtils() {

    }

    /**
     * 获取当前上下文下 dp 对应的 px 值。
     *
     * @param context 上下文对象
     * @param dp      设备无关像素值
     * @return 像素值
     */
    public static int dpToPx(@NonNull Context context, float dp) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                context.getResources().getDisplayMetrics());
    }

    /**
     * 找到 value 对应 valuesId 数组的索引位置，并返回 entriesId 数组对应位置的字符串元素。
     *
     * @param context   上下文对象
     * @param value     要匹配的值
     * @param entriesId 入口数组的资源 id
     * @param valuesId  值数组的资源 id
     * @return 对应的 entry
     * @throws IllegalStateException 如果 value 不对应于 valuesId 中的任何值
     */
    @NonNull
    public static String getEntryByValue(@NonNull Context context, @NonNull String value,
                                         @ArrayRes int entriesId, @ArrayRes int valuesId) {

        String[] entries = context.getResources().getStringArray(entriesId);
        String[] values = context.getResources().getStringArray(valuesId);
        for (int i = 0; i < values.length; i++) {
            if (Objects.equals(values[i], value))
                return entries[i];
        }
        throw new IllegalStateException("Value not found: " + value);
    }

    /**
     * 从 Context 链上向外找到宿主 Activity，找不到返回 null。
     */
    @Nullable
    public static Activity findActivity(@Nullable Context context) {
        while (context instanceof ContextWrapper wrapper) {
            if (context instanceof Activity activity)
                return activity;
            context = wrapper.getBaseContext();
        }
        return null;
    }

    /**
     * 请求窗口以不低于 {@code targetHz} 的刷新率显示，返回实际选中的刷新率。
     *
     * <p>Android 默认把窗口停在显示屏的基准模式（通常 60 Hz），高刷必须由应用
     * 显式申请。只在与当前模式同分辨率的模式里挑选，避免顺带改变分辨率；优先取
     * 达标模式中最低的一档，达不到目标时退而取最快的一档。
     */
    public static float setWindowRefreshRate(@NonNull Activity activity, float targetHz) {
        Display display;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            display = activity.getDisplay();
        else
            display = activity.getWindowManager().getDefaultDisplay();

        if (display == null)
            return 0f;

        Display.Mode current = display.getMode();
        Display.Mode best = null;
        Display.Mode fastest = null;

        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                    mode.getPhysicalHeight() != current.getPhysicalHeight())
                continue;
            if (fastest == null || mode.getRefreshRate() > fastest.getRefreshRate())
                fastest = mode;
            // 容忍 59.94 这类非整数上报
            if (mode.getRefreshRate() + 0.5f < targetHz)
                continue;
            if (best == null || mode.getRefreshRate() < best.getRefreshRate())
                best = mode;
        }

        if (best == null)
            best = fastest;
        if (best == null)
            return current.getRefreshRate();

        Window window = activity.getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        if (params.preferredDisplayModeId != best.getModeId()) {
            params.preferredDisplayModeId = best.getModeId();
            window.setAttributes(params);
        }
        return best.getRefreshRate();
    }

    /**
     * 取物理显示屏在当前分辨率下的最高刷新率，取不到时返回 0。
     *
     * <p>虚拟屏幕的刷新率必须钳在这个值以内：容器里的 weston 用它排 repaint
     * 节拍，超过面板能力时每个节拍都兑现不了，合成器的采样时刻会散掉。只在和
     * 当前模式同分辨率的模式里挑，口径与
     * {@link #setWindowRefreshRate(Activity, float)} 一致，避免顺带换分辨率。
     *
     * @param context 任意上下文，内部按默认显示屏取模式表
     * @return 最高刷新率，取不到返回 0
     */
    public static float getDisplayMaxRefreshRate(@Nullable Context context) {
        if (context == null)
            return 0f;

        DisplayManager manager =
                (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (manager == null)
            return 0f;

        Display display = manager.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null)
            return 0f;

        Display.Mode current = display.getMode();
        if (current == null)
            return 0f;

        float max = 0f;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() != current.getPhysicalWidth() ||
                    mode.getPhysicalHeight() != current.getPhysicalHeight())
                continue;
            if (mode.getRefreshRate() > max)
                max = mode.getRefreshRate();
        }

        return max > 0f ? max : current.getRefreshRate();
    }

    /**
     * 把目标刷新率钳到显示屏能兑现的上限。
     *
     * <p>取不到显示屏信息、或者目标本来就不是正数时原样返回——读不到能力不能
     * 变成「一律按 60 跑」。
     *
     * @param context  任意上下文
     * @param targetHz 期望刷新率
     * @return 不超过物理上限的刷新率
     */
    public static int clampToDisplayRefreshRate(@Nullable Context context, int targetHz) {
        float max = getDisplayMaxRefreshRate(context);
        if (max <= 0f || targetHz <= 0)
            return targetHz;

        // 59.94 这类上报四舍五入成 60，避免把 60 钳成 59
        int limit = (int) (max + 0.5f);
        return Math.min(targetHz, limit);
    }

    /** 「自动」档在设置里存的值，实际值由 {@link #resolveRefreshRate} 按屏幕能力算。 */
    public static final int REFRESH_RATE_AUTO = 0;

    /** 读不到显示屏能力时的兜底刷新率。 */
    private static final int REFRESH_RATE_FALLBACK = 60;

    /**
     * 把设置里的刷新率解析成真正下发给合成器的值。
     *
     * <p>{@link #REFRESH_RATE_AUTO} 表示自动：取这块屏在当前分辨率下能跑的最高刷新率。
     * 用「最高」而不是「此刻正在用的那个」，是因为当前值可能被系统按省电策略临时压低，
     * 而容器要的是面板能兑现的上限；真要不到时 {@link #setWindowRefreshRate} 会退回到
     * 实际给出的模式。正数表示用户指定，超过面板能力的仍然钳回上限。
     * </p>
     *
     * <p>两头都读不到时给 60：宁可慢一点，也不能把 0 交给合成器去排 repaint 节拍。</p>
     *
     * @param context      任意上下文
     * @param configuredHz 设置里存的值
     * @return 实际要用的刷新率，永远为正
     */
    public static int resolveRefreshRate(@Nullable Context context, int configuredHz) {
        if (configuredHz > 0)
            return clampToDisplayRefreshRate(context, configuredHz);

        float max = getDisplayMaxRefreshRate(context);
        return max > 0f ? Math.round(max) : REFRESH_RATE_FALLBACK;
    }

    /**
     * 设置 Activity 全屏，即隐藏状态栏和导航栏。
     *
     * @param activity 活动对象
     */
    public static void setActivityFullscreen(@NonNull Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller;
            controller = activity.getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            activity.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
        }
    }

    /**
     * 设置 Activity 不全屏，即显示状态栏和导航栏。
     *
     * @param activity 活动对象
     */
    public static void setActivityNotFullscreen(@NonNull Activity activity) {
        Window window = activity.getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        window.setStatusBarColor(ContextCompat.getColor(activity, android.R.color.transparent));
        window.setNavigationBarColor(ContextCompat.getColor(activity, android.R.color.transparent));
    }

    /**
     * 显示短消息。
     *
     * @param context 上下文对象
     * @param msg     短消息内容
     */
    public static void showShortToast(@NonNull Context context, @NonNull String msg) {
        Toast.makeText(unwrapApplication(context), msg, Toast.LENGTH_SHORT).show();
    }

    /**
     * 显示短消息。
     *
     * @param context 上下文对象
     * @param msgId   短消息的资源 id
     */
    public static void showShortToast(@NonNull Context context, @StringRes int msgId) {
        Toast.makeText(unwrapApplication(context), msgId, Toast.LENGTH_SHORT).show();
    }

    /**
     * 统一取应用级 Context 用于 Toast。
     * <p>
     * Toast 的 {@code ToastPresenter} 会被 native 侧的全局变量持有，直到系统端的
     * binder 对端被回收，期间不会主动释放。若传入 Activity 作为 context，已销毁的
     * Activity 会被其长期拖住，LeakCanary 会稳定报出 Library Leak。这里统一换用
     * application context，从根上切断该引用链。
     * </p>
     */
    @NonNull
    private static Context unwrapApplication(@NonNull Context context) {
        Context application = context.getApplicationContext();
        return application != null ? application : context;
    }

    /**
     * 设置列表滚动时隐藏悬浮按钮，停下时显示悬浮按钮。
     *
     * @param recyclerView 列表对象
     * @param buttons      按钮数组
     */
    public static void hideExtendedFloatingActionButtonOnScroll(@NonNull RecyclerView recyclerView,
                                                                @NonNull ExtendedFloatingActionButton... buttons) {

        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            private boolean show = true;

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    for (ExtendedFloatingActionButton btn : buttons)
                        btn.show();
                    show = true;
                } else {
                    if (show) {
                        for (ExtendedFloatingActionButton btn : buttons)
                            btn.hide();
                        show = false;
                    }
                }
            }
        });
    }

    /**
     * 列表滚动时淡出/淡入任意视图（用于 FloatingToolbarLayout 这类不是
     * ExtendedFloatingActionButton 的悬浮元素）。
     *
     * <p>MD3 本身推荐用 CoordinatorLayout + {@code HideViewOnScrollBehavior} 做随滚隐藏，
     * 但那是 CoordinatorLayout 的能力；页面根布局不是 CoordinatorLayout 时，用这个等效实现。
     * 用透明度而不是 show()/hide()：工具条内部是 MaterialButton，没有 FAB 那套收起动画。</p>
     *
     * @param recyclerView 列表对象
     * @param views        需要随滚淡出的视图
     */
    public static void fadeViewsOnScroll(@NonNull RecyclerView recyclerView,
                                         @NonNull View... views) {

        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            private boolean visible = true;

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                boolean shouldShow = newState == RecyclerView.SCROLL_STATE_IDLE;
                if (shouldShow == visible)
                    return;

                visible = shouldShow;
                for (View view : views) {
                    view.animate()
                            .alpha(shouldShow ? 1f : 0f)
                            .setDuration(200L)
                            .start();
                }
            }
        });
    }
}
