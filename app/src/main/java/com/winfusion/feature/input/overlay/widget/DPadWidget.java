package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.overlay.bind.Binding;
import com.winfusion.feature.input.overlay.bind.BindingHandler;
import com.winfusion.feature.input.overlay.gesture.Finger;

public class DPadWidget extends BaseDirWidget<DPadWidget.Config> {

    public static final int BindingCount = 4;
    private static final int BorderWidth = 5; // px

    private final static float NormalizedMarginSize = 0.05f; // margin = marginSize * width
    private final static float NormalizedDeadZoneSize = 0.2f; // deadZone = deadZoneSize * width
    private final static float NormalizedOffset = 0.135f;

    private final Path path = new Path();
    private final Paint paint = new Paint();
    private int handledFingerId = -1;
    private final PointF center = new PointF();
    private byte lastState = Dir.NONE.mask;
    private final BindingHandler[] bindingHandlers = new BindingHandler[BindingCount];
    private float margin;
    private float deadZone;
    private float offset;

    public DPadWidget(@NonNull WidgetProvider widgetProvider, @NonNull Config widgetConfig) {
        super(widgetProvider, widgetConfig);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float cx, cy;

        // up
        cx = center.x;
        cy = center.y - margin;
        path.reset();
        path.moveTo(cx, cy);
        path.lineTo(cx - offset, cy - offset);
        path.lineTo(cx - offset, bounding.top + BorderWidth);
        path.lineTo(cx + offset, bounding.top + BorderWidth);
        path.lineTo(cx + offset, cy - offset);
        path.close();
        updatePaintStyle(DirState.Up);
        canvas.drawPath(path, paint);
        canvas.drawPath(path, getSurfaceOutlinePaint(isDirPressed(DirState.Up)));

        // down
        cx = center.x;
        cy = center.y + margin;
        path.reset();
        path.moveTo(cx, cy);
        path.lineTo(cx - offset, cy + offset);
        path.lineTo(cx - offset, bounding.bottom - BorderWidth);
        path.lineTo(cx + offset, bounding.bottom - BorderWidth);
        path.lineTo(cx + offset, cy + offset);
        path.close();
        updatePaintStyle(DirState.Down);
        canvas.drawPath(path, paint);
        canvas.drawPath(path, getSurfaceOutlinePaint(isDirPressed(DirState.Down)));

        // left
        cx = center.x - margin;
        cy = center.y;
        path.reset();
        path.moveTo(cx, cy);
        path.lineTo(cx - offset, cy + offset);
        path.lineTo(bounding.left + BorderWidth, cy + offset);
        path.lineTo(bounding.left + BorderWidth, cy - offset);
        path.lineTo(cx - offset, cy - offset);
        path.close();
        updatePaintStyle(DirState.Left);
        canvas.drawPath(path, paint);
        canvas.drawPath(path, getSurfaceOutlinePaint(isDirPressed(DirState.Left)));

        // right
        cx = center.x + margin;
        cy = center.y;
        path.reset();
        path.moveTo(cx, cy);
        path.lineTo(cx + offset, cy + offset);
        path.lineTo(bounding.right - BorderWidth, cy + offset);
        path.lineTo(bounding.right - BorderWidth, cy - offset);
        path.lineTo(cx + offset, cy - offset);
        path.close();
        updatePaintStyle(DirState.Right);
        canvas.drawPath(path, paint);
        canvas.drawPath(path, getSurfaceOutlinePaint(isDirPressed(DirState.Right)));
    }

    @Override
    protected void onFinger(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            if (handledFingerId != -1 || isDeadZone(finger.getPoint()))
                return;
            handledFingerId = finger.getId();
            updateState(getDir(finger));
        } else if (finger.getAction() == Finger.Action.Move) {
            if (handledFingerId != finger.getId() || isDeadZone(finger.getPoint()))
                return;
            updateState(getDir(finger));
        } else if (finger.getAction() == Finger.Action.Up) {
            if (handledFingerId != finger.getId())
                return;
            updateState(Dir.NONE);
            handledFingerId = -1;
        }
    }

    @Override
    public void resetInputState(boolean force) {
        super.resetInputState(force);
        handledFingerId = -1;
        for (BindingHandler handler : bindingHandlers) {
            if (handler != null)
                handler.stop();
        }
        lastState = Dir.NONE.mask;
    }

    @Override
    protected void onConfigUpdated() {
        updatePaint();
    }

    @Override
    protected void onBoundingUpdated() {
        super.onBoundingUpdated();
        updateCache();
    }

    private void updateCache() {
        center.set(bounding.centerX(), bounding.centerY());
        float width = bounding.width();
        margin = NormalizedMarginSize * width;
        deadZone = NormalizedDeadZoneSize * width;
        offset = NormalizedOffset * width;
    }

    private boolean isDeadZone(@NonNull PointF point) {
        return Math.abs(point.x - center.x) <= deadZone && Math.abs(point.y - center.y) <= deadZone;
    }

    private void updatePaint() {
        paint.setAntiAlias(true);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(SurfaceColor);
        paint.setAlpha(getSurfaceAlpha(false));
    }

    /**
     * 每个方向都是实心面色，按下的方向提亮一档（state layer）。
     *
     * <p>以前是白色线框，遇到白色画面整块消失；改成面色之后靠"面"与背景分开，
     * 也才能像一组按键那样被看出来。</p>
     */
    private void updatePaintStyle(byte dpadState) {
        boolean pressed = isDirPressed(dpadState);
        paint.setColor(pressed ? SurfacePressedColor : SurfaceColor);
        paint.setAlpha(getSurfaceAlpha(pressed));
    }

    /** 某个方向当前是否处于按下状态。 */
    private boolean isDirPressed(byte dpadState) {
        return (lastState & dpadState) == dpadState;
    }

    private void updateState(@NonNull Dir dir) {
        byte currentState = dir.mask;
        for (byte state : DirState.All) {
            performBindingByStateChange(state, (lastState & state) == state,
                    (currentState & state) == state);
        }
        lastState = currentState;
    }

    private void performBindingByStateChange(byte dpadState, boolean last, boolean current) {
        if (last && !current) {
            // stop 不能被"绑定已经不在了"拦住：按下期间把绑定删掉，这次就是
            // 松开这个键的最后机会，错过之后手柄状态会一直停在按下的方向。
            BindingHandler handler = bindingHandlers[getBindingIndex(dpadState)];
            if (handler != null)
                handler.stop();
            return;
        }
        if (!last && current) {
            Binding binding = config.bindings[getBindingIndex(dpadState)];
            if (binding != null)
                getBindingHandlerByState(dpadState).start(binding);
        }
    }

    private Dir getDir(@NonNull Finger finger) {
        return config.enable8Way ? get8WayDir(center, finger.getPoint()) :
                get4WayDir(center, finger.getPoint());
    }

    @NonNull
    private BindingHandler getBindingHandlerByState(byte dpadState) {
        int index = getBindingIndex(dpadState);
        if (bindingHandlers[index] == null)
            bindingHandlers[index] = new BindingHandler(inputInterface);
        return bindingHandlers[index];
    }

    public static class Config extends BaseDirWidget.Config {
        private static final float DefaultSize = 0.3f;

        public Config() {
            super(DefaultSize);
        }

        @NonNull
        @Override
        public Config copy() {
            Config copy = new Config();
            copyCommonTo(copy);
            copy.enable8Way = enable8Way;
            System.arraycopy(bindings, 0, copy.bindings, 0, bindings.length);
            return copy;
        }
    }
}
