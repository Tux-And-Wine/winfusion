package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerState;
import com.winfusion.feature.input.interfaces.Mouse;
import com.winfusion.feature.input.overlay.bind.Binding;
import com.winfusion.feature.input.overlay.bind.BindingHandler;
import com.winfusion.feature.input.overlay.gesture.Finger;

public class ThumbStickWidget extends BaseDirWidget<ThumbStickWidget.Config> {

    private static final int MinMouseMoveInterval = 20; // ms
    private static final int MaxMouseMoverInterval = 60; // ms
    private static final int MouseMoveStep = 1; // px
    private static final int BorderWidth = 5; // px
    private final static float NormalizedDeadZoneSize = 0.05f; // deadZone = deadZoneSize * width
    private final static float NormalizedStickRadiusSize = 0.25f; // stickRadius = stickRadiusSize * width;

    private final Paint paint = new Paint();
    private final PointF center = new PointF();
    private final PointF stickCenter = new PointF();
    private int handledFingerId = -1;
    private float stickRadius;
    private float mainRadius;
    private float deadZone;
    private float effectiveZone;
    private ControllerState controllerState;
    private final Handler mouseTaskHandler = new Handler(Looper.getMainLooper());
    private MouseMoveTask mouseXTask;
    private MouseMoveTask mouseYTask;
    private final BindingHandler[] bindingHandler = new BindingHandler[BindingCount];
    private byte lastState = Dir.NONE.mask;

    public enum Mode {
        LeftThumbStick,
        RightThumbStick,
        Mouse,
        Mapping
    }

    public ThumbStickWidget(@NonNull WidgetProvider widgetProvider,
                            @NonNull Config widgetConfig) {

        super(widgetProvider, widgetConfig);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        /* 底盘是一整块面色，摇杆头是落在它上面的浅色实心圆：白底上看得见底盘，
         * 黑底上看得见摇杆头，不再依赖白色描边。 */
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(SurfaceColor);
        paint.setAlpha(getSurfaceAlpha(false));
        canvas.drawCircle(center.x, center.y, mainRadius, paint);
        canvas.drawCircle(center.x, center.y, mainRadius, getSurfaceOutlinePaint());

        paint.setColor(OnSurfaceColor);
        paint.setAlpha(getOpacity());
        canvas.drawCircle(stickCenter.x, stickCenter.y, stickRadius, paint);
    }

    @Override
    protected void onFinger(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            if (handledFingerId != -1)
                return;
            handledFingerId = finger.getId();
            clampStickCenter(finger.getPoint());
            performInput(finger);
        } else if (finger.getAction() == Finger.Action.Move) {
            if (handledFingerId != finger.getId())
                return;
            clampStickCenter(finger.getPoint());
            performInput(finger);
        } else if (finger.getAction() == Finger.Action.Up) {
            if (handledFingerId != finger.getId())
                return;
            stickCenter.set(center);
            performInput(finger);
            handledFingerId = -1;
        }
    }

    @Override
    public void resetInputState(boolean force) {
        super.resetInputState(force);
        boolean wasActive = handledFingerId != -1;
        handledFingerId = -1;
        stickCenter.set(center);
        if (mouseXTask != null)
            mouseXTask.stop();
        if (mouseYTask != null)
            mouseYTask.stop();
        for (BindingHandler handler : bindingHandler) {
            if (handler != null)
                handler.stop();
        }
        lastState = Dir.NONE.mask;
        if (wasActive && (config.mode == Mode.LeftThumbStick ||
                config.mode == Mode.RightThumbStick) && controllerState != null)
            inputInterface.onControllerAxisEvent(new ControllerAxisEvent(controllerState, 0, 0));
    }

    @Override
    protected void onConfigUpdated() {
        updatePaint();
        if (config.mode == Mode.LeftThumbStick)
            controllerState = ControllerState.LeftThumbStick;
        else if (config.mode == Mode.RightThumbStick)
            controllerState = ControllerState.RightThumbStick;
    }

    @Override
    protected void onBoundingUpdated() {
        super.onBoundingUpdated();
        updateCache();
    }

    private void updateCache() {
        center.set(bounding.centerX(), bounding.centerY());
        stickCenter.set(center);
        float boundingWidth = bounding.width();
        stickRadius = NormalizedStickRadiusSize * boundingWidth;
        mainRadius = (boundingWidth - BorderWidth) / 2f;
        deadZone = NormalizedDeadZoneSize * boundingWidth;
        effectiveZone = (boundingWidth - deadZone) / 2;
    }

    private void performInput(@NonNull Finger finger) {
        switch (config.mode) {
            case LeftThumbStick, RightThumbStick -> performAsController(finger);
            case Mouse -> performAsMouse(finger);
            case Mapping -> performAsMapping(finger);
        }
    }

    private void performAsController(@NonNull Finger finger) {
        // 抬手要发一次回中：此时手指点已经没有意义，轴必须归零。
        if (finger.getAction() == Finger.Action.Up) {
            inputInterface.onControllerAxisEvent(new ControllerAxisEvent(controllerState, 0, 0));
            return;
        }
        PointF p = finger.getPoint();
        float dx = p.x - center.x;
        float dy = p.y - center.y;
        float scale = clampOffsetToFullScale(dx, dy);
        inputInterface.onControllerAxisEvent(new ControllerAxisEvent(controllerState,
                getNormalizedOffset(dx * scale), getNormalizedOffset(dy * scale)));
    }

    private void performAsMouse(@NonNull Finger finger) {

        if (mouseXTask == null)
            mouseXTask = new MouseMoveTask(mouseTaskHandler, inputInterface);
        if (mouseYTask == null)
            mouseYTask = new MouseMoveTask(mouseTaskHandler, inputInterface);

        PointF p = finger.getPoint();
        float dx = p.x - center.x;
        float dy = p.y - center.y;
        float scale = clampOffsetToFullScale(dx, dy);
        float normalizedStickX = getNormalizedOffset(dx * scale);
        float normalizedStickY = getNormalizedOffset(dy * scale);

        mouseXTask.setX(Math.signum(normalizedStickX) * MouseMoveStep);
        mouseXTask.setInterval((long) (MaxMouseMoverInterval - normalizedStickX *
                (MaxMouseMoverInterval - MinMouseMoveInterval)));
        mouseYTask.setY(Math.signum(normalizedStickY) * MouseMoveStep);
        mouseYTask.setInterval((long) (MaxMouseMoverInterval - normalizedStickY *
                (MaxMouseMoverInterval - MinMouseMoveInterval)));

        if (finger.getAction() == Finger.Action.Down) {
            mouseXTask.start();
            mouseYTask.start();
        } else if (finger.getAction() == Finger.Action.Up) {
            mouseXTask.stop();
            mouseYTask.stop();
        }
    }

    private void performAsMapping(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down || finger.getAction() == Finger.Action.Move) {
            updateState(config.enable8Way ? get8WayDir(center, finger.getPoint()) :
                    get4WayDir(center, finger.getPoint()));
        } else if (finger.getAction() == Finger.Action.Up) {
            updateState(Dir.NONE);
        }
    }

    private void updateState(@NonNull Dir dir) {
        byte currentState = dir.mask;
        for (byte state : DirState.All) {
            performBindingByStateChange(state, (lastState & state) == state,
                    (currentState & state) == state);
        }
        lastState = currentState;
    }

    /**
     * 把手指位置钳到 {@link #mainRadius} 的圆内，用于 stick 头的显示。
     * 按下与拖动都要走它，否则按在圆外时 stick 头会先跳到手指位置再被下一帧拉回圈内。
     */
    private void clampStickCenter(@NonNull PointF point) {
        float dx = point.x - center.x;
        float dy = point.y - center.y;
        float distance = (float) Math.hypot(dx, dy);
        if (distance > mainRadius) {
            float angle = (float) Math.atan2(dy, dx);
            stickCenter.set(center.x + (float) (Math.cos(angle) * mainRadius),
                    center.y + (float) (Math.sin(angle) * mainRadius));
        } else {
            stickCenter.set(point);
        }
    }

    /**
     * 把相对中心的偏移按半径钳回满量程圆，返回缩放系数（圆内返回 1）。
     *
     * <p>真机摇杆有圆形机械限位，对角推到底两轴都是约 0.707；虚拟摇杆如果让 X、Y 各自
     * 饱和到 1，绕圈时轨迹就是贴着正方形边走的折线，斜向速度还会多出根号二倍。
     * 满量程半径＝死区＋有效区，与 {@link #mainRadius} 的差别只是边框宽度那几像素。
     * </p>
     */
    private float clampOffsetToFullScale(float dx, float dy) {
        float distance = (float) Math.hypot(dx, dy);
        float limit = effectiveZone + deadZone;
        return distance > limit ? limit / distance : 1f;
    }

    /** 单个轴的归一化：去掉死区后按 {@link #effectiveZone} 放大，结果落在 [-1, 1]。 */
    private float getNormalizedOffset(float offset) {
        return Math.signum(offset) * Math.clamp((Math.abs(offset) - deadZone) / effectiveZone, 0, 1f);
    }

    private void updatePaint() {
        paint.setAntiAlias(true);
        paint.setAntiAlias(true);
        paint.setAlpha(getOpacity());
    }

    private void performBindingByStateChange(byte state, boolean last, boolean current) {
        if (last && !current) {
            // 与 DPadWidget 同理：释放必须无条件执行，绑定被清空不能挡住 stop。
            BindingHandler handler = bindingHandler[getBindingIndex(state)];
            if (handler != null)
                handler.stop();
            return;
        }
        if (!last && current) {
            Binding binding = config.bindings[getBindingIndex(state)];
            if (binding != null)
                getBindingHandlerByState(state).start(binding);
        }
    }

    @NonNull
    private BindingHandler getBindingHandlerByState(byte state) {
        int index = getBindingIndex(state);
        if (bindingHandler[index] == null)
            bindingHandler[index] = new BindingHandler(inputInterface);
        return bindingHandler[index];
    }

    private static class MouseMoveTask {

        private final Handler handler;
        private long interval;
        private float x;
        private float y;
        private final Runnable runnable;

        public MouseMoveTask(@NonNull Handler handler, @NonNull Mouse mouse) {
            this.handler = handler;
            runnable = new Runnable() {
                @Override
                public void run() {
                    if (x != 0 || y != 0)
                        mouse.onMousePointerEvent(new MousePointerEvent(MousePointerEvent.Type.Relative, x, y));
                    handler.postDelayed(this, interval);
                }
            };
        }

        public void start() {
            handler.postDelayed(runnable, interval);
        }

        public void stop() {
            handler.removeCallbacks(runnable);
        }

        public void setInterval(long internal) {
            this.interval = internal;
        }

        public void setX(float x) {
            this.x = x;
        }

        public void setY(float y) {
            this.y = y;
        }
    }

    public static class Config extends BaseDirWidget.Config {

        private static final float DefaultSize = 0.3f;

        public Mode mode = Mode.LeftThumbStick;
        public boolean invertX = false; // For thumbStick and mouse mode, TODO: not implemented yet
        public boolean invertY = false; // For thumbStick and mouse mode, TODO: not implemented yet

        public Config() {
            super(DefaultSize);
        }

        @NonNull
        @Override
        public Config copy() {
            Config copy = new Config();
            copyCommonTo(copy);
            copy.enable8Way = enable8Way;
            copy.mode = mode;
            copy.invertX = invertX;
            copy.invertY = invertY;
            System.arraycopy(bindings, 0, copy.bindings, 0, bindings.length);
            return copy;
        }
    }
}
