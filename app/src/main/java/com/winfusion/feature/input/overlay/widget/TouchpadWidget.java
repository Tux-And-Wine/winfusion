package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.event.MouseButtonEvent;
import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.MouseScrollEvent;
import com.winfusion.feature.input.key.StandardButton;
import com.winfusion.feature.input.overlay.gesture.Finger;
import com.winfusion.feature.input.overlay.gesture.FingerHandler;
import com.winfusion.feature.input.overlay.gesture.Gesture;

public class TouchpadWidget extends BaseWidget<TouchpadWidget.TouchpadConfig> {

    private static final String TAG = "WinFusionTouchpad";

    /**
     * 双指滑动多少像素算一格（＝滚轮一响）。
     *
     * <p>常见触摸板大约 20~40px 一格，这里取 40；再乘控件自己的灵敏度
     * （{@link TouchpadConfig#sensitivity}）。太小会滚得飞快，太大又推不动。
     */
    private static final float SCROLL_PIXELS_PER_NOTCH = 40f;
    /**
     * 轻点合成出来的点击至少保持这么久（毫秒）。
     *
     * <p>轻点的按下和抬起只能在抬指那一刻一起发出来，间隔为零。游戏里的 DirectInput
     * 或在每一帧里轮询按键状态的写法，可能两次都没看到按下；外接物理鼠标的点击天生
     * 会跨过至少一帧。这里让抬起晚一点发，让点击在容器里保持一个能被看到的时长。</p>
     */
    private static final long TAP_CLICK_MIN_HOLD_MS = 50;

    private final FingerHandler fingerHandler;
    private final PointF lastPoint;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    @Nullable
    private Runnable pendingLeftTapRelease;
    @Nullable
    private Runnable pendingRightTapRelease;
    /**
     * 双指滚动的累计量，单位是一帧手指移过的像素；不满一格留在下一次接着攒。两个轴各一份。
     *
     * <p>为什么要在控件里攒：滚动值最终要变成"滚了几格"这个整数（客户端只认 {@code axis_discrete}），
     * 而一帧的位移只有几个像素、折成格只有零点零几。如果在控件里取整，每一帧都会被抹成 0，
     * 整段滑动就一格都发不出去。攒够整格才发，发的就是整数。
     */
    private float scrollAccumulatorX;
    private float scrollAccumulatorY;
    /**
     * 双指长按的左键是不是我们按下去的。
     *
     * <p>{@link FingerHandler} 在"驱动光标的手指换了一根"时会补一个 {@code START} 让我们重设参考点，
     * 那个 {@code START} 不是新的一次按下——靠这个标记区分，不然每换一次手指就会多发一次左键按下。
     */
    private boolean dragButtonHeld;

    public TouchpadWidget(@NonNull WidgetProvider widgetProvider,
                          @NonNull TouchpadConfig widgetConfig) {

        super(widgetProvider, widgetConfig);
        fingerHandler = new FingerHandler(this::onGesture);
        // 判定过程写进**应用自己的日志**（日志弹窗 / wine_logs.txt）：logcat 在不少设备上把
        // DEBUG 级别整个丢掉，那边经常一条都看不到。
        fingerHandler.setLogger(this::trace);
        lastPoint = new PointF();
        inputInterface = widgetProvider.getInputInterface();
    }

    @Override
    public void onDrawView(@NonNull Canvas canvas) {

    }

    @Override
    public void drawBoundingBox(@NonNull Canvas canvas) {

    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {

    }

    @Override
    public boolean onFingerTouch(@NonNull Finger finger) {
        if (widgetProvider.getStatus() == WidgetProvider.Status.Control)
            fingerHandler.handleFinger(finger);
        return true;
    }

    @Override
    protected void onFinger(@NonNull Finger finger) {

    }

    @Override
    public void resetInputState(boolean force) {
        super.resetInputState(force);
        // 先让状态机收尾（长按还在进行时它会补一个 FINISH，把左键松开），再兜一道：
        // 手势被打断而没收到 FINISH 的话，左键会一直按在容器里。
        fingerHandler.reset();
        flushPendingTapRelease(StandardButton.BtnLeft);
        flushPendingTapRelease(StandardButton.BtnRight);
        if (dragButtonHeld) {
            dragButtonHeld = false;
            trace("长按：手势被打断，补发左键松开");
            inputInterface.onMouseButtonEvent(new MouseButtonEvent(KeyState.Released, StandardButton.BtnLeft));
        }
        // 手势断了就把没攒够一格的零头丢掉：留着它下一次刚碰一下屏幕就会先滚一格。
        scrollAccumulatorX = 0;
        scrollAccumulatorY = 0;
    }

    @Override
    public void notifyConfigUpdated() {
        super.notifyConfigUpdated();
        inputInterface = widgetProvider.getInputInterface();
    }

    @Override
    protected void onConfigUpdated() {

    }

    @Override
    protected void onBoundingUpdated() {

    }

    private void onGesture(@NonNull Gesture gesture) {
        switch (gesture.getType()) {
            case ONE_FINGER_CLICK -> handleOneFingerClick(gesture);
            case ONE_FINGER_DRAG -> handleOneFingerDrag(gesture);
            case TWO_FINGERS_CLICK -> handleTwoFingerClick(gesture);
            case TWO_FINGERS_DRAG -> handleTwoFingerDrag(gesture);
            case TWO_FINGERS_SCROLL -> handleTwoFingerScroll(gesture);
            default -> throw new IllegalArgumentException("Unsupported gesture: " + gesture);
        }
    }

    private void handleOneFingerClick(@NonNull Gesture gesture) {
        handleTapClick(StandardButton.BtnLeft, gesture);
    }

    private void handleOneFingerDrag(@NonNull Gesture gesture) {
        if (gesture.getStage() == Gesture.Stage.START)
            lastPoint.set(gesture.getX(), gesture.getY());
        else if (gesture.getStage() == Gesture.Stage.RUNNING || gesture.getStage() == Gesture.Stage.FINISH)
            moveMouseAndUpdatePointCache(gesture);
    }

    private void handleTwoFingerClick(@NonNull Gesture gesture) {
        handleTapClick(StandardButton.BtnRight, gesture);
    }

    /**
     * 一次轻点的按下与抬起。
     *
     * <p>抬起延后 {@link #TAP_CLICK_MIN_HOLD_MS} 发出（见该常量的说明）；期间若有新的
     * 手势开始，{@link #resetInputState(boolean)} 会立刻把上一次的抬起补出去。</p>
     */
    private void handleTapClick(@NonNull StandardButton button, @NonNull Gesture gesture) {
        if (gesture.getStage() == Gesture.Stage.START) {
            flushPendingTapRelease(button);
            inputInterface.onMouseButtonEvent(new MouseButtonEvent(KeyState.Pressed, button));
        } else if (gesture.getStage() == Gesture.Stage.FINISH) {
            scheduleTapRelease(button);
        }
    }

    private void scheduleTapRelease(@NonNull StandardButton button) {
        flushPendingTapRelease(button);
        TapRelease release = new TapRelease(button);
        if (button == StandardButton.BtnLeft)
            pendingLeftTapRelease = release;
        else if (button == StandardButton.BtnRight)
            pendingRightTapRelease = release;
        else
            return;
        mainHandler.postDelayed(release, TAP_CLICK_MIN_HOLD_MS);
    }

    private void flushPendingTapRelease(@NonNull StandardButton button) {
        Runnable pending = takePendingTapRelease(button);
        if (pending == null)
            return;
        mainHandler.removeCallbacks(pending);
        pending.run();
    }

    @Nullable
    private Runnable takePendingTapRelease(@NonNull StandardButton button) {
        if (button == StandardButton.BtnLeft) {
            Runnable pending = pendingLeftTapRelease;
            pendingLeftTapRelease = null;
            return pending;
        }
        if (button == StandardButton.BtnRight) {
            Runnable pending = pendingRightTapRelease;
            pendingRightTapRelease = null;
            return pending;
        }
        return null;
    }

    private final class TapRelease implements Runnable {
        private final StandardButton button;

        TapRelease(@NonNull StandardButton button) {
            this.button = button;
        }

        @Override
        public void run() {
            if (button == StandardButton.BtnLeft && pendingLeftTapRelease == this)
                pendingLeftTapRelease = null;
            else if (button == StandardButton.BtnRight && pendingRightTapRelease == this)
                pendingRightTapRelease = null;
            inputInterface.onMouseButtonEvent(new MouseButtonEvent(KeyState.Released, button));
        }
    }

    /**
     * 双指拖拽：**一根手指按住不动、另一根滑** ⇒ 按下左键，并跟着动的那根拖。
     *
     * <p>与滚动（{@code TWO_FINGERS_SCROLL}，两根手指一起滑）由 {@link FingerHandler} 按"两根各自
     * 累计动了多远"分辨（见 {@code FingerHandler.TwoFingerMoveTolerance} /
     * {@code TwoFingerDragConfirmDistance}）。坐标给的是**在动的那根**，所以指针 1:1 跟手。
     *
     * <p>左键由本控件按下、也由本控件松开，并且是**幂等**的：{@link FingerHandler} 在"换了一根手指
     * 驱动光标"时会再发一个 {@code START}，那只是让我们把参考点重设到新手指上（否则会按
     * "新手指 − 上一根手指"算出一大跳），此时 {@link #dragButtonHeld} 已经是 true，不会重复按下。
     */
    private void handleTwoFingerDrag(@NonNull Gesture gesture) {
        if (gesture.getStage() == Gesture.Stage.START) {
            lastPoint.set(gesture.getX(), gesture.getY());
            if (!dragButtonHeld) {
                dragButtonHeld = true;
                inputInterface.onMouseButtonEvent(new MouseButtonEvent(KeyState.Pressed, StandardButton.BtnLeft));
            }
        } else if (gesture.getStage() == Gesture.Stage.RUNNING) {
            moveMouseAndUpdatePointCache(gesture);
        } else if (gesture.getStage() == Gesture.Stage.FINISH) {
            moveMouseAndUpdatePointCache(gesture);
            if (dragButtonHeld) {
                dragButtonHeld = false;
                inputInterface.onMouseButtonEvent(new MouseButtonEvent(KeyState.Released, StandardButton.BtnLeft));
            }
        }
    }

    /**
     * 双指滚动：像笔记本触摸板那样，两根手指滑＝滚轮。
     *
     * <p>手势给的是这一帧手指移动了多少**像素**（正数＝手指往右 / 往下），而容器要的是
     * "滚了几格"——{@code wl_pointer.axis} 的单位就是一格（＝滚轮一响），而这个客户端（Wine）
     * 更是只认整数格：它的 {@code pointer_handle_axis()} 是个空函数，只实现了
     * {@code axis_value120} / {@code axis_discrete}。所以这里按 {@link #SCROLL_PIXELS_PER_NOTCH}
     * 把像素折成格、攒够整格才发（见 {@link #sendScroll}）。
     *
     * <p>方向与鼠标滚轮一致：两根手指向下滑＝向下滚（Windows 触摸板的**默认**方向；要"自然滚动"
     * 就把 {@link #sendScroll} 的符号取反）。手势里的 y 是"当前帧 − 上一帧"，手指往下滑就是正的，
     * 与 {@code Launcher} 里滚轮那条链的正方向一致。
     */
    private void handleTwoFingerScroll(@NonNull Gesture gesture) {
        switch (gesture.getDirection()) {
            case VERTICAL -> sendScroll(MouseScrollEvent.Dir.Vertical, gesture.getY());
            case HORIZONTAL -> sendScroll(MouseScrollEvent.Dir.Horizontal, gesture.getX());
            default -> {
            }
        }
    }

    /**
     * 把一帧的像素位移折成格、攒够整格发一次滚轮。
     *
     * <p>发的值一定是整数（{@code 1} / {@code -1} / …）：容器只认整数格，小数到了那边一样会被
     * 丢掉；发整数的另一个好处是接到 {@code Launcher} 的滚动累计器上时它就是恒等变换，
     * 不会和那边的取整互相抵消。
     */
    private void sendScroll(@NonNull MouseScrollEvent.Dir dir, float deltaPixels) {
        boolean vertical = dir == MouseScrollEvent.Dir.Vertical;
        float accumulated = (vertical ? scrollAccumulatorY : scrollAccumulatorX)
                + deltaPixels / SCROLL_PIXELS_PER_NOTCH * config.sensitivity;

        int notches = (int) accumulated;
        if (notches == 0) {
            if (vertical)
                scrollAccumulatorY = accumulated;
            else
                scrollAccumulatorX = accumulated;
            return;
        }

        accumulated -= notches;
        if (vertical)
            scrollAccumulatorY = accumulated;
        else
            scrollAccumulatorX = accumulated;

        Log.d(TAG, "scroll " + dir.name() + " " + notches
                + " (delta " + deltaPixels + "px)");
        widgetProvider.log("触摸板滚动 " + dir.name() + " " + notches
                + " 格（这一帧 " + (int) deltaPixels + "px）");
        inputInterface.onMouseScrollEvent(new MouseScrollEvent(dir, notches));
    }

    /**
     * 诊断日志：一路写 logcat，一路写**应用自己的日志**（日志弹窗 / {@code wine_logs.txt}）。
     *
     * <p>两条都写是有必要的：logcat 在不少设备上会把 DEBUG 级别丢掉（外面看到的就是"一条都没有"），
     * 而应用自己的日志页是用户一定能打开看到的。
     */
    private void trace(@NonNull String message) {
        Log.d(TAG, message);
        widgetProvider.log(message);
    }

    private void moveMouseAndUpdatePointCache(@NonNull Gesture gesture) {
        float relX = gesture.getX() - lastPoint.x;
        float relY = gesture.getY() - lastPoint.y;
        if (relX == 0 && relY == 0)
            return;
        inputInterface.onMousePointerEvent(new MousePointerEvent(MousePointerEvent.Type.Relative,
                relX, relY));
        lastPoint.set(gesture.getX(), gesture.getY());
    }

    public static class TouchpadConfig extends Config {

        public float sensitivity = 1f;

        public TouchpadConfig() {
            super(0);
        }

        @NonNull
        @Override
        public TouchpadConfig copy() {
            TouchpadConfig copy = new TouchpadConfig();
            copyCommonTo(copy);
            copy.sensitivity = sensitivity;
            return copy;
        }
    }
}
