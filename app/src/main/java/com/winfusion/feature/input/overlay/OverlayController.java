package com.winfusion.feature.input.overlay;

import android.graphics.Color;
import android.graphics.Paint;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogOverlayOpacityBinding;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.event.MouseButtonEvent;
import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.MouseScrollEvent;
import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.overlay.popupwindow.OverlayToolbarPopupWindow;
import com.winfusion.feature.input.overlay.popupwindow.WidgetEditorPopupWindow;
import com.winfusion.feature.input.overlay.utils.OverlayBuilder;
import com.winfusion.feature.input.overlay.widget.BaseWidget;
import com.winfusion.feature.input.overlay.widget.ButtonWidget;
import com.winfusion.feature.input.overlay.widget.ComboWidget;
import com.winfusion.feature.input.overlay.widget.DPadWidget;
import com.winfusion.feature.input.overlay.widget.ThumbStickWidget;
import com.winfusion.feature.input.overlay.widget.TouchpadWidget;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.feature.input.overlay.widget.WidgetType;
import com.winfusion.utils.UiUtils;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.function.Consumer;

/**
 * 覆盖层控制器，提供从外部控制覆盖层的功能。
 */
public class OverlayController implements WidgetProvider {

    private static final String TAG = "WinFusionOverlay";
    private static final InputInterface DEFAULT_INPUT_INTERFACE = new EmptyInputInterface();
    private static final float DEFAULT_GRID_SIZE_DP = 48f;
    public static final int DEFAULT_MASK_ALPHA = 96;

    private final View overlayView;
    private int gridSizePx;
    private InputInterface inputInterface;
    private Paint boundsPaint;
    private int baseWidth = 0;
    private int baseHeight = 0;
    private int baseSize = 0;
    private Status status = Status.Control;
    private OverlayProfile profile = new OverlayProfile();
    /** 总透明度，控件自己的透明度是相对它的倍率。全局一份，所有方案共用。 */
    private float globalOpacity =
            GlobalSettingsConfig.getInstance().getOverlayOpacity() / 100f;
    private Collection<BaseWidget<?>> widgets = Collections.emptyList();
    private final TouchpadWidget touchpadWidget;
    private WeakReference<BaseWidget<?>> selectedWidgetReference = new WeakReference<>(null);
    private OverlayToolbarPopupWindow toolbar;
    private WidgetEditorPopupWindow editor;
    private boolean widgetChanged = false;
    private boolean gridEnabled = true;
    private boolean snapEnabled = true;
    private int editMaskAlpha = DEFAULT_MASK_ALPHA;
    private FinishEditListener finishEditListener;
    /**
     * 控件诊断日志的出口（由容器侧接上，见 {@link #setLogSink}），可为 null。
     */
    @Nullable
    private Consumer<String> logSink;

    public OverlayController(@NonNull View overlayView) {
        this.overlayView = overlayView;
        gridSizePx = UiUtils.dpToPx(overlayView.getContext(), DEFAULT_GRID_SIZE_DP);
        touchpadWidget = new TouchpadWidget(this, new TouchpadWidget.TouchpadConfig());
        setupBoundsPaint();
        setupToolbar();
        setupEditor();
    }

    @Override
    public int getBaseWidth() {
        return baseWidth;
    }

    @Override
    public int getBaseHeight() {
        return baseHeight;
    }

    @Override
    public int getBaseSize() {
        return baseSize;
    }

    @Override
    public int getGridSizePx() {
        return gridSizePx;
    }

    @Override
    public boolean isSnapEnabled() {
        return snapEnabled;
    }

    public boolean isGridEnabled() {
        return gridEnabled;
    }

    public void setGridSizeDp(float dp) {
        gridSizePx = UiUtils.dpToPx(overlayView.getContext(), dp);
        overlayView.invalidate();
    }

    public int getEditMaskAlpha() {
        return editMaskAlpha;
    }

    public void setEditMaskAlpha(int alpha) {
        editMaskAlpha = Math.clamp(alpha, 0, 255);
        overlayView.invalidate();
    }

    public void setFinishEditListener(@Nullable FinishEditListener listener) {
        finishEditListener = listener;
    }

    @NonNull
    @Override
    public Status getStatus() {
        return status;
    }

    @NonNull
    @Override
    public Paint getBoundsPaint() {
        return boundsPaint;
    }

    @NonNull
    @Override
    public InputInterface getInputInterface() {
        return inputInterface == null ? DEFAULT_INPUT_INTERFACE : inputInterface;
    }

    @Override
    public void setWidgetChanged() {
        widgetChanged = true;
    }

    @Override
    public void setSelectedWidget(@Nullable BaseWidget<?> widget) {
        BaseWidget<?> lastSelectedWidget = selectedWidgetReference.get();
        if (lastSelectedWidget != null)
            lastSelectedWidget.setSelected(false);

        if (widget != null)
            widget.setSelected(true);

        if (status == Status.Edit)
            updateEditor(widget);

        selectedWidgetReference = new WeakReference<>(widget);
    }

    @Nullable
    @Override
    public BaseWidget<?> getSelectedWidget() {
        return selectedWidgetReference.get();
    }

    /**
     * 更新屏幕大小，单位为像素。
     *
     * @param width  屏幕宽度
     * @param height 屏幕高度
     */
    public void updateScreenSize(int width, int height) {
        baseWidth = width;
        baseHeight = height;
        baseSize = Math.min(height, width);
        notifyWidgetsConfigUpdated();
        overlayView.invalidate();
    }

    /**
     * 更新状态。
     *
     * @param status 状态
     */
    public void updateStatus(@NonNull Status status) {
        if (this.status != status)
            resetInputState();
        this.status = status;
        if (status == Status.Edit)
            toolbar.showAtLastLocation(overlayView, 0, 0);
        else if (status == Status.Control) {
            toolbar.dismiss();
            editor.dismiss();
        } else if (status == Status.Preview) {
            toolbar.showAtLastLocation(overlayView, 0, 0);
            editor.dismiss();
        }
    }

    /**
     * 设定覆盖层配置文件。
     *
     * @param profile 配置文件对象
     */
    public void setProfile(@NonNull OverlayProfile profile) {
        // 先松开旧控件按住的键再换列表：widgets 一换，旧实例上还在运行的
        // BindingHandler 就没人持有引用了，它按下的键永远等不到那次 stop，
        // 手柄状态会一直停在最后一次按下的样子（摇杆同理）。
        resetInputState();
        this.profile = profile;
        toolbar.setProfileName(profile.getName());
        widgets = OverlayBuilder.buildWidgets(profile, this);
        overlayView.invalidate();
    }

    /**
     * 清空当前方案，但保留覆盖层本身。
     *
     * <p>「关闭虚拟按键」只应该停掉按键。触摸板是触屏用户移动指针的唯一入口，它挂在
     * {@link OverlayView} 上（没有单独的控件条目），覆盖层一旦被藏起来，触摸板就跟着
     * 失效，屏幕上的指针再也动不了。所以这里只把控件列表清空、把按着的键补松开，
     * 视图继续可见、继续收触摸。
     */
    public void clearProfile() {
        resetInputState();
        setSelectedWidget(null);
        setProfile(new OverlayProfile());
    }

    /**
     * 从当前状态生成覆盖层配置文件。
     *
     * @return 配置文件对象
     */
    @NonNull
    public OverlayProfile toProfile() {
        OverlayProfile p = new OverlayProfile();
        p.setConfigs(OverlayBuilder.buildConfigs(widgets));
        p.setName(profile.getName());
        return p;
    }

    @Override
    public float getGlobalOpacity() {
        return globalOpacity;
    }

    /**
     * 设定整套方案的总透明度。
     *
     * @param opacity 0~1
     */
    public void setGlobalOpacity(float opacity) {
        float clamped = Math.clamp(opacity, 0f, 1f);
        if (clamped == globalOpacity)
            return;
        this.globalOpacity = clamped;
        /* 全局一份：写进全局设置并落盘，切方案、重启应用都还在。不标方案改动——
         * 它不是某个方案的一部分，编辑器退出时不该因为它弹保存。 */
        GlobalSettingsConfig.getInstance().setOverlayOpacity(Math.round(clamped * 100));
        overlayView.invalidate();
    }

    /**
     * 弹总透明度对话框，拖动即时生效。
     *
     * <p>各控件自己的透明度是相对值，这里改的是它们共同的倍率，所以调完各自深浅关系
     * 保持不变。</p>
     *
     * @param onCommitted 点「确定」时的回调，用来把值写回方案文件；不需要落盘时传 null
     */
    public void showOverlayOpacityDialog(@Nullable Runnable onCommitted) {
        DialogOverlayOpacityBinding dialogBinding = DialogOverlayOpacityBinding.inflate(
                LayoutInflater.from(overlayView.getContext()));
        dialogBinding.sliderOpacity.setValue(Math.round(globalOpacity * 100));
        dialogBinding.textOpacityValue.setText(overlayView.getContext().getString(
                R.string.opacity_percent, Math.round(globalOpacity * 100)));

        dialogBinding.sliderOpacity.addOnChangeListener((slider, value, fromUser) -> {
            dialogBinding.textOpacityValue.setText(
                    slider.getContext().getString(R.string.opacity_percent, Math.round(value)));
            setGlobalOpacity(value / 100f);
        });

        new MaterialAlertDialogBuilder(overlayView.getContext())
                .setTitle(R.string.overlay_opacity)
                .setView(dialogBinding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (onCommitted != null)
                        onCommitted.run();
                })
                .show();
    }

    /**
     * 通知全部控件配置发生更新。
     */
    public void notifyWidgetsConfigUpdated() {
        for (BaseWidget<?> widget : widgets)
            widget.notifyConfigUpdated();
        touchpadWidget.notifyConfigUpdated();
    }

    /**
     * 获取全部控件。
     *
     * @return 全部控件的集合
     */
    public Collection<BaseWidget<?>> getWidgets() {
        return widgets;
    }

    /**
     * 获取触摸板控件。
     *
     * @return 触摸板控件
     */
    public TouchpadWidget getTouchpad() {
        return touchpadWidget;
    }

    /**
     * 设定输入接口。
     *
     * @param inputInterface 输入接口对象
     */
    public void setInputInterface(@Nullable InputInterface inputInterface) {
        this.inputInterface = inputInterface;
        for (BaseWidget<?> widget : widgets)
            widget.notifyInputInterfaceUpdated();
        touchpadWidget.notifyInputInterfaceUpdated();
    }

    /**
     * 设定控件诊断日志的出口。
     *
     * <p>容器侧应该把日志缓冲器接在这里（见 {@code Launcher}）：控件只知道"要记一行日志"，
     * 不知道该记到哪儿；而写 logcat 在很多设备上会被整级过滤掉，用户根本看不到。
     *
     * @param logSink 日志出口，传 null 表示只写 logcat
     */
    public void setLogSink(@Nullable Consumer<String> logSink) {
        this.logSink = logSink;
    }

    @Override
    public void log(@NonNull String message) {
        Log.d(TAG, message);
        Consumer<String> sink = logSink;
        if (sink != null)
            sink.accept(message);
    }

    /** 强制松开所有按住的输出（手势取消、切换状态、换方案）。 */
    public void resetInputState() {
        resetInputState(true);
    }

    /**
     * 复位输入状态。
     *
     * @param force {@code true}：无条件松开；{@code false}：新手势开始，只清手势跟踪，
     *              开关式按钮跨手势保持的按下状态不要动
     */
    public void resetInputState(boolean force) {
        for (BaseWidget<?> widget : widgets)
            widget.resetInputState(force);
        touchpadWidget.resetInputState();
        overlayView.invalidate();
    }

    /**
     * 判断控件是否发生了更改。
     *
     * @return 如果发生更改则返回 true，否则返回 false
     */
    public boolean isWidgetChanged() {
        return widgetChanged;
    }

    public void resetWidgetChanged() {
        widgetChanged = false;
    }

    /**
     * 销毁控制器。
     */
    public void destroy() {
        resetInputState();
        finishEditListener = null;
        toolbar.destroy();
        editor.destroy();
    }

    private void setupBoundsPaint() {
        boundsPaint = new Paint();
        boundsPaint.setColor(Color.RED);
        boundsPaint.setStyle(Paint.Style.STROKE);
        boundsPaint.setStrokeWidth(UiUtils.dpToPx(overlayView.getContext(), 1));
    }

    private void setupToolbar() {
        toolbar = new OverlayToolbarPopupWindow(overlayView.getContext());
        toolbar.setToolbarCallback(new OverlayToolbarPopupWindow.Callback() {

            @Override
            public void onCreatingWidget() {
                BaseWidget<?> widget = new ButtonWidget(OverlayController.this,
                        new ButtonWidget.Config());
                widget.getConfig().normalizedX = 0.5f;
                widget.getConfig().normalizedY = 0.5f;
                widgets.add(widget);
                setSelectedWidget(widget);
                overlayView.invalidate();
            }

            @Override
            public void onCopyingSelectedWidget() {
                copySelectedWidget();
            }

            @Override
            public void onAdjustingOpacity() {
                // 编辑器里靠退出时的 toProfile() 落盘，这里不需要额外回调。
                showOverlayOpacityDialog(null);
            }

            @Override
            public void onDeletingSelectedWidget() {
                BaseWidget<?> widget = selectedWidgetReference.get();
                if (widget == null)
                    return;

                new MaterialAlertDialogBuilder(overlayView.getContext())
                        .setTitle(R.string.delete)
                        .setMessage(R.string.delete_widget_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            setSelectedWidget(null);
                            widgets.remove(widget);
                            overlayView.invalidate();
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
                        .show();
            }

            @Override
            public void onStatusUpdate(@NonNull Status status) {
                updateStatus(status);
                overlayView.invalidate();
            }

            @Override
            public void onGridEnabledChanged(boolean enabled) {
                gridEnabled = enabled;
                overlayView.invalidate();
            }

            @Override
            public void onSnapEnabledChanged(boolean enabled) {
                snapEnabled = enabled;
            }

            @Override
            public void onGridDensityChanged(float dp) {
                setGridSizeDp(dp);
            }

            @Override
            public void onFinishEditing() {
                if (finishEditListener != null)
                    finishEditListener.onFinishEditing();
            }

            @Override
            public void onMaskAlphaChanged(int alpha) {
                setEditMaskAlpha(alpha);
            }
        });
    }

    /**
     * 把当前选中的控件复制一份并选中它。
     *
     * <p>落点与新建控件一致（画面正中）：复制完一眼就能看到那个东西，不用满屏去找；
     * 位置随后自己拖。</p>
     */
    private void copySelectedWidget() {
        BaseWidget<?> source = selectedWidgetReference.get();
        if (source == null)
            return;

        BaseWidget.Config config = source.getConfig().copy();
        config.normalizedX = 0.5f;
        config.normalizedY = 0.5f;

        BaseWidget<?> copy = OverlayBuilder.buildWidget(config, this);
        widgets.add(copy);
        setSelectedWidget(copy);
        overlayView.invalidate();
    }

    private void setupEditor() {
        editor = new WidgetEditorPopupWindow(overlayView.getContext());
        editor.setEditorCallback(new WidgetEditorPopupWindow.Callback() {
            @Override
            public void onWidgetConfigUpdated() {
                overlayView.invalidate();
            }

            @Override
            public void onWidgetTypeChanged(@NonNull WidgetType type) {
                BaseWidget<?> selectedWidget = selectedWidgetReference.get();
                if (selectedWidget == null)
                    throw new IllegalStateException("Selected widget must not be null");

                BaseWidget<?> newWidget;
                if (type == WidgetType.Button || type == WidgetType.Combo) {
                    ButtonWidget.Config config = type == WidgetType.Combo
                            ? new ComboWidget.Config() : new ButtonWidget.Config();
                    config.set(selectedWidget.getConfig());
                    /* 按钮与组合键互换时外观、文字、开关式与已配的绑定都该留下：
                     * BaseWidget.Config#set 只管位置/大小/透明度，它不认识按钮特有的字段。 */
                    if (selectedWidget instanceof ButtonWidget button)
                        copyButtonConfig(button.getConfig(), config);
                    /* 切回普通按钮就把多出来的绑定清掉：按钮只有一个绑定，留着的话
                     * 导出后重新加载时「有多个绑定」会被判成组合键，类型自己变回去。 */
                    if (type == WidgetType.Button) {
                        Arrays.fill(config.bindings, 1, ButtonWidget.MaxBindingCount, null);
                    }
                    newWidget = type == WidgetType.Combo
                            ? new ComboWidget(OverlayController.this, config)
                            : new ButtonWidget(OverlayController.this, config);
                } else if (type == WidgetType.DPad) {
                    DPadWidget.Config config = new DPadWidget.Config();
                    config.set(selectedWidget.getConfig());
                    newWidget = new DPadWidget(OverlayController.this, config);
                } else if (type == WidgetType.ThumbStick) {
                    ThumbStickWidget.Config config = new ThumbStickWidget.Config();
                    config.set(selectedWidget.getConfig());
                    newWidget = new ThumbStickWidget(OverlayController.this, config);
                } else {
                    throw new IllegalArgumentException("Unsupported widget: " + selectedWidget.getClass());
                }

                widgets.remove(selectedWidget);
                widgets.add(newWidget);
                setSelectedWidget(newWidget);
                overlayView.invalidate();
            }
        });
    }

    /** 把按钮类控件的外观与绑定整体搬到新配置上（按钮 ↔ 组合键切换时用）。 */
    private static void copyButtonConfig(@NonNull ButtonWidget.Config from,
                                         @NonNull ButtonWidget.Config to) {
        to.shape = from.shape;
        to.text = from.text;
        to.toggleSwitch = from.toggleSwitch;
        System.arraycopy(from.bindings, 0, to.bindings, 0, ButtonWidget.MaxBindingCount);
    }

    private void updateEditor(@Nullable BaseWidget<?> widget) {
        if (widget == null)
            editor.dismiss();
        else
            editor.showAtLastLocation(overlayView, Short.MAX_VALUE, 0);
        editor.setWidget(widget);
    }

    public interface FinishEditListener {

        void onFinishEditing();
    }

    private static class EmptyInputInterface implements InputInterface {
        @Override
        public void onControllerAxisEvent(@NonNull ControllerAxisEvent event) {
            // do nothing
        }

        @Override
        public void onControllerButtonEvent(@NonNull ControllerButtonEvent event) {
            // do nothing
        }

        @Override
        public void onKeyboardEvent(@NonNull KeyboardEvent event) {
            // do nothing
        }

        @Override
        public void onMousePointerEvent(@NonNull MousePointerEvent event) {
            // do nothing
        }

        @Override
        public void onMouseButtonEvent(@NonNull MouseButtonEvent event) {
            // do nothing
        }

        @Override
        public void onMouseScrollEvent(@NonNull MouseScrollEvent event) {
            // do nothing
        }
    }
}
