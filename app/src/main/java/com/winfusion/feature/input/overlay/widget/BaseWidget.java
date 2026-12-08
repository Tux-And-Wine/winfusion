package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Rect;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.overlay.gesture.Finger;

public abstract class BaseWidget<T extends BaseWidget.Config> {

    public static final float DefaultOpacity = 0.6f;
    private static final float SNAP_THRESHOLD_RATIO = 0.2f;
    private static final float BREAK_THRESHOLD_RATIO = 0.4f;

    protected final WidgetProvider widgetProvider;
    protected final T config;
    protected final Rect bounding;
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

    protected int getOpacity() {
        return (int) (0.1f * 255 + config.opacity * 0.9f * 255);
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

        protected float getNormalizedSize() {
            return defaultSize * scale;
        }
    }
}
