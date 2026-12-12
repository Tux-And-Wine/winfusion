package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Rect;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.overlay.gesture.Finger;

public abstract class BaseWidget<T extends BaseWidget.Config> {

    /** 控件透明度的默认值：总透明度为 100% 时就是最终观感。 */
    public static final float DefaultOpacity = 0.6f;

    /** 编辑模式下单个控件的透明度下限：调到几乎透明之后还得看得见、点得中。 */
    private static final float EditModeMinOpacity = 0.15f;
    private static final float SNAP_THRESHOLD_RATIO = 0.2f;
    private static final float BREAK_THRESHOLD_RATIO = 0.4f;

    protected final WidgetProvider widgetProvider;
    protected final T config;
    /**
     * 常驻态的控件底色（MD3 的 surface 容器）。
     *
     * <p>控件以前是白色线框，遇到白色画面就整块消失。改成"面色块"之后，控件靠
     * 一层实心的深色面把自身从背景里立起来：浅色背景上是清晰的深色块，深色背景上
     * 由那圈高光描边勾出形状。</p>
     */
    protected static final int SurfaceColor = Color.BLACK;
    /**
     * 按下态的底色：比常驻浅一档、透明度也退一档，视觉上像按进去之后退后了一层。
     *
     * <p>两态的差别刻意做成"常驻更实、按下更淡"：常驻态是玩家一直看着的东西，
     * 应该立得住；按下是瞬时的，退一档反而更有"被按进去"的手感。</p>
     */
    protected static final int SurfacePressedColor = Color.rgb(0x3A, 0x38, 0x40);
    /** 前景色：文字与摇杆头等"内容"。 */
    protected static final int OnSurfaceColor = Color.rgb(0xFF, 0xFF, 0xFF);
    /** 面色边界的高光描边色。 */
    private static final int SurfaceOutlineColor = Color.rgb(0xFF, 0xFF, 0xFF);
    /** 高光描边的透明度占前景透明度的百分比。 */
    private static final int SurfaceOutlineAlphaPercent = 45;
    /** 高光描边的线宽（像素）。 */
    private static final float SurfaceOutlineWidthPx = 7f;

    protected final Rect bounding;
    private final Paint outlinePaint = new Paint();
    protected InputInterface inputInterface;
    private boolean configUpdated;
    private boolean selected = false;
    private PointF lastDragPoint;
    private boolean snapped = false;
    private float dragOffsetX;
    private float dragOffsetY;
    private boolean firstUpdate = true;

    public BaseWidget(@NonNull WidgetProvider widgetProvider,
                      @NonNull T config) {

        this.widgetProvider = widgetProvider;
        this.config = config;
        this.configUpdated = true;
        bounding = new Rect();
    }

    public void onDrawView(@NonNull Canvas canvas) {
        if (configUpdated) {
            onBoundingUpdated();
            onConfigUpdated();
            inputInterface = widgetProvider.getInputInterface();
            if (firstUpdate) {
                firstUpdate = false;
            } else
                widgetProvider.setWidgetChanged();
            configUpdated = false;
        }

        WidgetProvider.Status status = widgetProvider.getStatus();
        if (status == WidgetProvider.Status.Control) {
            if (config.hide)
                return;
            onDraw(canvas);
        } else if (status == WidgetProvider.Status.Edit) {
            onDraw(canvas);
            if (config.hide)
                drawHidingBox(canvas);
            if (selected)
                drawBoundingBox(canvas);
        } else if (status == WidgetProvider.Status.Preview) {
            if (config.hide)
                return;
            onDraw(canvas);
            if (selected)
                drawBoundingBox(canvas);
        }
    }

    public boolean onFingerTouch(@NonNull Finger finger) {
        WidgetProvider.Status status = widgetProvider.getStatus();
        if (status == WidgetProvider.Status.Edit) {
            dragByFinger(finger);
        } else if (status == WidgetProvider.Status.Control || status == WidgetProvider.Status.Preview) {
            if (config.hide)
                return false;
            onFinger(finger);
        }
        return true;
    }

    @NonNull
    public Rect getBounding() {
        return bounding;
    }

    @NonNull
    public T getConfig() {
        return config;
    }

    public void notifyConfigUpdated() {
        this.configUpdated = true;
    }

    public void notifyInputInterfaceUpdated() {
        inputInterface = widgetProvider.getInputInterface();
    }

    /**
     * 复位输入状态（强制档）。
     *
     * <p>手势取消、切换状态、换方案这些路径都要求把按住的输出全部松开，
     * 否则手柄状态会停在最后一次按下的样子。</p>
     */
    public void resetInputState() {
        resetInputState(true);
    }

    /**
     * 复位输入状态。
     *
     * @param force {@code true}：无条件松开已经按住的输出；
     *              {@code false}：这只是新手势开始，只清手势跟踪，跨手势保持的
     *              按下状态（{@code ButtonWidget} 的开关式）不要动
     */
    public void resetInputState(boolean force) {
        lastDragPoint = null;
        snapped = false;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public boolean isSelected() {
        return selected;
    }

    public void drawBoundingBox(@NonNull Canvas canvas) {
        canvas.drawRect(bounding, widgetProvider.getBoundsPaint());
    }

    public void drawHidingBox(@NonNull Canvas canvas) {
        Paint paint = widgetProvider.getBoundsPaint();
        canvas.drawLine(bounding.left, bounding.top, bounding.right, bounding.bottom, paint);
        canvas.drawLine(bounding.left, bounding.bottom, bounding.right, bounding.top, paint);
    }

    protected abstract void onDraw(@NonNull Canvas canvas);

    protected abstract void onFinger(@NonNull Finger finger);

    protected abstract void onConfigUpdated();

    protected void onBoundingUpdated() {
        int sizePx = (int) (config.getNormalizedSize() * widgetProvider.getBaseSize());
        int xPx = (int) (config.normalizedX * widgetProvider.getBaseWidth());
        int yPx = (int) (config.normalizedY * widgetProvider.getBaseHeight());

        bounding.left = xPx - sizePx / 2;
        bounding.right = bounding.left + sizePx;
        bounding.top = yPx - sizePx / 2;
        bounding.bottom = bounding.top + sizePx;
    }

    /**
     * 控件实际的透明度。
     *
     * <p>控件自己的透明度是相对值，再乘上整套方案的总透明度：调总透明度时所有控件一起
     * 淡出，各自的相对深浅保持不变。两者的起点分别由 {@link #DefaultOpacity} 与方案里的
     * 总透明度默认值决定。</p>
     */
    protected int getOpacity() {
        float opacity = config.opacity;
        if (widgetProvider.getStatus() == WidgetProvider.Status.Edit)
            opacity = Math.max(EditModeMinOpacity, opacity);
        return (int) (0.1f * 255
                + opacity * widgetProvider.getGlobalOpacity() * 0.9f * 255);
    }

    /**
     * 底色的透明度。
     *
     * <p>常驻取满档（整体透明度仍由设置里那个滑条控制），按下时退到四分之三：
     * 这样按下去是"变淡"，与常驻的"实"形成对比。</p>
     *
     * @param pressed 是否处于按下态
     * @return 底色 alpha
     */
    protected int getSurfaceAlpha(boolean pressed) {
        return pressed ? getOpacity() * 3 / 4 : getOpacity();
    }

    /**
     * 面色边界的高光描边。
     *
     * <p>面色只解决浅色背景：压暗之后与背景有明暗差。到了接近纯黑的画面上，深色面
     * 几乎融进背景，只剩前景能看见，控件就"没有边界"了。补一条低透明度的浅色细线
     * 当边界（MD3 里 surface 容器本就有 outline）：深色背景上勾出形状，浅色背景上
     * 几乎不可见，不会像黑描边那样显脏。</p>
     *
     * @return 可直接用于 {@code draw*} 的画笔（每次调用重置，不可长期持有）
     */
    @NonNull
    protected Paint getSurfaceOutlinePaint() {
        return getSurfaceOutlinePaint(false);
    }

    /**
     * 面色边界的高光描边。
     *
     * <p>深浅两种背景各由一层负责：浅色背景看面色，深色背景看这圈高光。常驻态给满档，
     * 按下时退到 {@link #SurfaceOutlineAlphaPercent}，与面色一起变淡。</p>
     *
     * @param pressed 是否处于按下态
     * @return 可直接用于 {@code draw*} 的画笔（每次调用重置，不可长期持有）
     */
    @NonNull
    protected Paint getSurfaceOutlinePaint(boolean pressed) {
        outlinePaint.setAntiAlias(true);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(SurfaceOutlineWidthPx);
        outlinePaint.setColor(SurfaceOutlineColor);
        outlinePaint.setAlpha(pressed
                ? getOpacity() * SurfaceOutlineAlphaPercent / 100
                : getOpacity());
        return outlinePaint;
    }

    private void dragByFinger(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            lastDragPoint = finger.getPoint();
            snapped = false;
            dragOffsetX = config.normalizedX * widgetProvider.getBaseWidth() - finger.getPoint().x;
            dragOffsetY = config.normalizedY * widgetProvider.getBaseHeight() - finger.getPoint().y;
        } else if (finger.getAction() == Finger.Action.Move) {
            PointF point = finger.getPoint();

            config.normalizedX += (point.x - lastDragPoint.x) / widgetProvider.getBaseWidth();
            config.normalizedY += (point.y - lastDragPoint.y) / widgetProvider.getBaseHeight();
            magneticSnap(point);

            onBoundingUpdated();
            widgetProvider.setWidgetChanged();
            lastDragPoint = point;
        } else if (finger.getAction() == Finger.Action.Up) {
            snapped = false;
            lastDragPoint = null;
        }
    }

    private void magneticSnap(@NonNull PointF point) {
        if (!widgetProvider.isSnapEnabled())
            return;
        int grid = widgetProvider.getGridSizePx();
        if (grid <= 0)
            return;

        float baseWidth = widgetProvider.getBaseWidth();
        float baseHeight = widgetProvider.getBaseHeight();
        float xPx = config.normalizedX * baseWidth;
        float yPx = config.normalizedY * baseHeight;
        float snapX = Math.round(xPx / grid) * grid;
        float snapY = Math.round(yPx / grid) * grid;

        if (snapped) {
            float idealX = point.x + dragOffsetX;
            float idealY = point.y + dragOffsetY;
            if (Math.abs(idealX - snapX) > grid * BREAK_THRESHOLD_RATIO
                    || Math.abs(idealY - snapY) > grid * BREAK_THRESHOLD_RATIO) {
                snapped = false;
                config.normalizedX = idealX / baseWidth;
                config.normalizedY = idealY / baseHeight;
            } else {
                config.normalizedX = snapX / baseWidth;
                config.normalizedY = snapY / baseHeight;
            }
        } else if (Math.abs(xPx - snapX) <= grid * SNAP_THRESHOLD_RATIO
                && Math.abs(yPx - snapY) <= grid * SNAP_THRESHOLD_RATIO) {
            snapped = true;
            config.normalizedX = snapX / baseWidth;
            config.normalizedY = snapY / baseHeight;
        }
    }

    public abstract static class Config {

        public float normalizedX = 0f;
        public float normalizedY = 0f;
        public float scale = 1f;
        public float opacity = DefaultOpacity;
        public boolean hide = false;
        private final float defaultSize;

        public Config(float defaultSize) {
            this.defaultSize = defaultSize;
        }

        public void set(@NonNull Config config) {
            normalizedX = config.normalizedX;
            normalizedY = config.normalizedY;
            scale = config.scale;
            opacity = config.opacity;
        }

        /**
         * 复制一份同类型的配置（工具栏「复制」用）。
         *
         * <p>必须返回新实例并连同类型特有的字段一起复制：绑定数组、形状、模式这些
         * 都不在 {@link #set(Config)} 的范围内，漏一个复制品就变成空控件。</p>
         *
         * @return 与被复制对象互不影响的新配置
         */
        @NonNull
        public abstract Config copy();

        /** 复制位置、尺寸、透明度与隐藏标记这些每个控件都有的字段。 */
        protected final void copyCommonTo(@NonNull Config target) {
            target.set(this);
            target.hide = hide;
        }

        protected float getNormalizedSize() {
            return defaultSize * scale;
        }
    }
}
