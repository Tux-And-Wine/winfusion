package com.winfusion.feature.input.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PointF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.input.overlay.gesture.Finger;
import com.winfusion.feature.input.overlay.widget.BaseWidget;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.utils.UiUtils;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;

/**
 * 覆盖层视图类。
 */
public class OverlayView extends View {

    private final OverlayController controller;
    private final Paint gridPaint;
    private final Paint maskPaint;
    private final HashMap<Integer, WeakReference<BaseWidget<?>>> fingerHandleMap = new HashMap<>(); // <pointerId, widget>

    public OverlayView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        controller = new OverlayController(this);
        gridPaint = new Paint();
        gridPaint.setColor(Color.RED);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(UiUtils.dpToPx(context, 1));
        gridPaint.setAlpha(96);
        maskPaint = new Paint();
        maskPaint.setColor(Color.BLACK);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (controller.getStatus() == WidgetProvider.Status.Edit) {
            drawMask(canvas);
            if (controller.isGridEnabled())
                drawGrid(canvas);
        }
        Collection<BaseWidget<?>> widgets = controller.getWidgets();
        for (BaseWidget<?> widget : widgets)
            widget.onDrawView(canvas);
    }

    private void drawMask(@NonNull Canvas canvas) {
        int alpha = controller.getEditMaskAlpha();
        if (alpha <= 0)
            return;
        maskPaint.setAlpha(alpha);
        canvas.drawRect(0, 0, getWidth(), getHeight(), maskPaint);
    }

    private void drawGrid(@NonNull Canvas canvas) {
        int grid = controller.getGridSizePx();
        int width = getWidth();
        int height = getHeight();
        for (int x = 0; x <= width; x += grid)
            canvas.drawLine(x, 0, x, height, gridPaint);
        for (int y = 0; y <= height; y += grid)
            canvas.drawLine(0, y, width, y, gridPaint);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            resetInputState();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN)
            resetInputStateForNewGesture();
        List<Finger> fingers = generateFingersFromEvent(event);
        Collection<BaseWidget<?>> widgets = controller.getWidgets();

        for (Finger finger : fingers) {
            boolean fingerConsumed = false;

            if (finger.getAction() == Finger.Action.Down) {
                for (BaseWidget<?> widget : widgets) {
                    if (widget.getBounding().contains((int) finger.getPoint().x, (int) finger.getPoint().y)) {
                        if (!widget.onFingerTouch(finger))
                            continue;
                        fingerHandleMap.put(finger.getId(), new WeakReference<>(widget));
                        fingerConsumed = true;
                        controller.setSelectedWidget(widget);
                        break;
                    }
                }
                if (!fingerConsumed) {
                    controller.setSelectedWidget(null);
                    invalidate();
                }
            } else {
                WeakReference<BaseWidget<?>> widgetReference = fingerHandleMap.get(finger.getId());
                if (widgetReference != null) {
                    BaseWidget<?> widget = widgetReference.get();
                    if (widget != null) {
                        widget.onFingerTouch(finger);
                        fingerConsumed = true;
                    }
                    if (finger.getAction() == Finger.Action.Up)
                        fingerHandleMap.remove(finger.getId());
                }
            }

            if (fingerConsumed)
                invalidate();
            else
                controller.getTouchpad().onFingerTouch(finger);
        }

        return true;
    }

    @NonNull
    public OverlayController getController() {
        return controller;
    }

    /** 强制松开所有按住的输出（手势取消、开抽屉、切状态）。 */
    public void resetInputState() {
        fingerHandleMap.clear();
        controller.resetInputState();
    }

    /**
     * 新手势开始。
     *
     * <p>与 {@link #resetInputState()} 的区别：只清手指跟踪，不强制松开已经按住的输出。
     * 开关式按钮的按下是跨手势保持的，这里要是一并复位，第二下点按就永远切不回"松开"。</p>
     */
    private void resetInputStateForNewGesture() {
        fingerHandleMap.clear();
        controller.resetInputState(false);
    }

    @NonNull
    private List<Finger> generateFingersFromEvent(@NonNull MotionEvent event) {
        ArrayList<Finger> fingers = new ArrayList<>();
        int action = event.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            fingers.add(buildFinger(Finger.Action.Down, event, event.getActionIndex()));
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            fingers.add(buildFinger(Finger.Action.Up, event, event.getActionIndex()));
        } else if (action == MotionEvent.ACTION_MOVE) {
            appendMoveFingers(fingers, event);
        }

        return fingers;
    }

    /**
     * 一次 MOVE 里的全部采样点。
     *
     * <p>Android 会把主线程来不及派发的多个采样合并进同一个事件：中间的都放在 historical 里，
     * 只有最后一次在 {@code getX/getY}。只读最后一个点时，中间那些位移就全丢了——手指划一下，
     * 指针走的距离明显比手指短，而且每一次都少一点，越划偏得越多。表现出来就是"不跟手"和
     * "反应慢"，跟光标画在哪儿、谁来画都没有关系。
     *
     * <p>同一批里的几根手指用同一个时间戳，双指那套「按帧成对判定」的规则照旧成立。
     */
    private void appendMoveFingers(@NonNull ArrayList<Finger> fingers,
                                   @NonNull MotionEvent event) {
        int pointerCount = event.getPointerCount();
        int historySize = event.getHistorySize();

        for (int h = 0; h < historySize; h++) {
            long time = event.getHistoricalEventTime(h);
            for (int i = 0; i < pointerCount; i++) {
                fingers.add(new Finger(event.getPointerId(i), Finger.Action.Move,
                        event.getDownTime(), time,
                        new PointF(event.getHistoricalX(i, h), event.getHistoricalY(i, h))));
            }
        }

        for (int i = 0; i < pointerCount; i++)
            fingers.add(buildFinger(Finger.Action.Move, event, i));
    }

    @NonNull
    private Finger buildFinger(@NonNull Finger.Action action, @NonNull MotionEvent event, int actionIndex) {
        return new Finger(
                event.getPointerId(actionIndex),
                action,
                event.getDownTime(),
                event.getEventTime(),
                new PointF(event.getX(actionIndex), event.getY(actionIndex))
        );
    }
}
