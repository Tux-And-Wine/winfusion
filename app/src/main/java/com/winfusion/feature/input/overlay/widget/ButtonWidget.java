package com.winfusion.feature.input.overlay.widget;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.key.StandardKey;
import com.winfusion.feature.input.overlay.bind.Binding;
import com.winfusion.feature.input.overlay.bind.BindingHandler;
import com.winfusion.feature.input.overlay.gesture.Finger;

public class ButtonWidget extends BaseWidget<ButtonWidget.Config> {

    /** 绑定数组的长度上限（组合键用满这个数；普通按钮只用第 0 个）。 */
    public static final int MaxBindingCount = 4;
    private static final int BorderWidth = 5; // px
    private static final int MaxTextLength = 8;
    private static final float NormalizedSquareRadiusSize = 0.2f; // radius = radiusSize * width
    private static final int MinTextSize = 10;
    private static final int TextMargin = 15;
    private static final float RectAspectRatio = 2f;

    private final Paint borderPaint = new Paint();
    private final Paint textPaint = new Paint();
    private State state = State.Released;
    private int handledFingerId = -1;
    private final PaintCache paintCache = new PaintCache();
    private final BindingHandler[] bindingHandlers = new BindingHandler[MaxBindingCount];

    public enum Shape {
        Circle,
        Square,
        Rect,
        RoundRect
    }

    private enum State {
        Pressed,
        Released
    }

    public ButtonWidget(@NonNull WidgetProvider widgetProvider,
                        @NonNull Config config) {

        super(widgetProvider, config);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        drawBorder(canvas);
        drawText(canvas);
    }

    @Override
    protected void onFinger(@NonNull Finger finger) {
        if (config.toggleSwitch) {
            onSwitchFinger(finger);
            return;
        }
        if (finger.getAction() == Finger.Action.Down) {
            if (handledFingerId != -1)
                return;
            handledFingerId = finger.getId();
            press();
        } else if (finger.getAction() == Finger.Action.Up) {
            if (finger.getId() != handledFingerId)
                return;
            handledFingerId = -1;
            release();
        }
    }

    /**
     * 开关式按钮的手指处理：点一下按住，再点一下松开。
     *
     * <p>抬起只清手指跟踪、不释放输出——释放由下一次点按切换。这样按住状态能跨手势
     * 保持，适合「连发 / 一直压着」这类按键。</p>
     */
    private void onSwitchFinger(@NonNull Finger finger) {
        if (finger.getAction() == Finger.Action.Down) {
            if (handledFingerId != -1)
                return;
            handledFingerId = finger.getId();
            if (state == State.Pressed)
                release();
            else
                press();
        } else if (finger.getAction() == Finger.Action.Up) {
            if (finger.getId() != handledFingerId)
                return;
            handledFingerId = -1;
        }
    }

    @Override
    public void resetInputState(boolean force) {
        super.resetInputState(force);
        handledFingerId = -1;
        /* 开关式的按下状态是跨手势保持的：新手势开始若也复位，第二下点按会先被
         * 复位成 Released，永远切不到"松开"那一档。真要松开的路径传 force=true
         * （手势取消、切状态、开关抽屉）。 */
        if (!force && config.toggleSwitch)
            return;
        state = State.Released;
        updateBorderPaint();
        updateTextPaint();
        performBindings(false);
    }

    /** 按下：切到 Pressed 并开始全部绑定。 */
    private void press() {
        if (state != State.Pressed) {
            state = State.Pressed;
            updateBorderPaint();
            updateTextPaint();
        }
        performBindings(true);
    }

    /** 松开：切回 Released 并停止全部绑定。 */
    private void release() {
        if (state != State.Released) {
            state = State.Released;
            updateBorderPaint();
            updateTextPaint();
        }
        performBindings(false);
    }

    @Override
    protected void onConfigUpdated() {
        updateBorderPaint();
        updateTextPaint();
        updatePaintCache();
    }

    @Override
    protected void onBoundingUpdated() {
        if (config.shape == Shape.Circle || config.shape == Shape.Square)
            super.onBoundingUpdated();
        else
            updateBoundingForRect();

        updatePaintCache();
    }

    private void updateBoundingForRect() {
        int widthPx = (int) ((config.getNormalizedSize() + 0.03f) * widgetProvider.getBaseSize());
        int heightPx = (int) (widthPx / RectAspectRatio);
        int xPx = (int) (config.normalizedX * widgetProvider.getBaseWidth());
        int yPx = (int) (config.normalizedY * widgetProvider.getBaseHeight());

        bounding.left = xPx - widthPx / 2;
        bounding.right = bounding.left + widthPx;
        bounding.top = yPx - heightPx / 2;
        bounding.bottom = bounding.top + heightPx;
    }

    private void drawBorder(@NonNull Canvas canvas) {
        /* 面色负责浅色背景上的分离，边界高光负责深色背景上的分离，两者配合才在任何
         * 画面下都看得见完整的一块按键。 */
        /* 透明度每次绘制现算：总透明度由宿主随时调整，缓存在画笔里就不会跟着变，
         * 表现是面色和文字不动、只有每帧重算的描边在变。 */
        borderPaint.setAlpha(getSurfaceAlpha(state == State.Pressed));
        Paint outline = getSurfaceOutlinePaint(state == State.Pressed);
        if (config.shape == Shape.Circle) {
            canvas.drawCircle(paintCache.circleCenterX, paintCache.circleCenterY,
                    paintCache.circleRadius, borderPaint);
            canvas.drawCircle(paintCache.circleCenterX, paintCache.circleCenterY,
                    paintCache.circleRadius, outline);
        } else if (config.shape == Shape.Square || config.shape == Shape.Rect ||
                config.shape == Shape.RoundRect) {
            canvas.drawRoundRect(paintCache.borderRect, paintCache.radiusSize,
                    paintCache.radiusSize, borderPaint);
            canvas.drawRoundRect(paintCache.borderRect, paintCache.radiusSize,
                    paintCache.radiusSize, outline);
        }
    }

    private void drawText(@NonNull Canvas canvas) {
        textPaint.setAlpha(getOpacity());
        canvas.drawText(paintCache.text, paintCache.textStartX, paintCache.textCenterY, textPaint);
    }

    private void updatePaintCache() {
        // border cache
        if (config.shape == Shape.Circle) {
            paintCache.circleCenterX = bounding.centerX();
            paintCache.circleCenterY = bounding.centerY();
            paintCache.circleRadius = (bounding.width() - BorderWidth) / 2f;
        } else if (config.shape == Shape.Square) {
            updateBorderRectWithMargin();
            paintCache.radiusSize = bounding.width() * NormalizedSquareRadiusSize;
        } else if (config.shape == Shape.Rect) {
            updateBorderRectWithMargin();
            paintCache.radiusSize = 0;
        } else if (config.shape == Shape.RoundRect) {
            updateBorderRectWithMargin();
            paintCache.radiusSize = Integer.MAX_VALUE;
        }

        // text cache
        String text = config.text;
        if (text.isEmpty())
            text = getDefaultText();
        if (text.length() > MaxTextLength)
            text = text.substring(0, MaxTextLength);

        float maxWidth = config.getNormalizedSize() * widgetProvider.getBaseSize() - 2 * BorderWidth -
                TextMargin;
        float textSize = maxWidth / 2f;

        textPaint.setTextSize(textSize);
        while (textPaint.measureText(text) > maxWidth && textSize > MinTextSize) {
            textSize -= 2;
            textPaint.setTextSize(textSize);
        }

        Paint.FontMetrics fontMetrics = textPaint.getFontMetrics();
        paintCache.text = text;
        paintCache.textCenterY = bounding.centerY() - (fontMetrics.ascent + fontMetrics.descent) / 2;
        paintCache.textStartX = bounding.centerX() - textPaint.measureText(text) / 2;
    }

    private void updateBorderRectWithMargin() {
        int margin = BorderWidth / 2;
        paintCache.borderRect.set(
                bounding.left + margin, bounding.top + margin, bounding.right - margin,
                bounding.bottom - margin);
    }

    /**
     * 没有填自定义文字时，控件上显示的内容。
     *
     * <p>普通按钮显示自己唯一那个绑定的键位；组合键覆写成把各个绑定的键位拼起来，
     * 只显示第一个槽位会让人以为这个键只发那一个键。</p>
     *
     * @return 默认显示文字；没有绑定则为空串
     */
    @NonNull
    protected String getDefaultText() {
        Binding binding = config.bindings[0];
        return binding == null ? "" : binding.getItem().getSymbol();
    }

    /**
     * 这个控件实际能用的绑定数量。
     *
     * <p>普通按钮只有一个绑定；{@link ComboWidget} 覆写成 {@link #MaxBindingCount}。
     * 数组本身固定按上限分配，存档格式因此不用随类型变。</p>
     *
     * @return 可用绑定数量
     */
    public int getBindingCount() {
        return 1;
    }

    /**
     * 非空绑定的槽位下标，按实际按下顺序排列。
     *
     * <p>键盘修饰键排在前、其余按槽位顺序排在后面。组合键若照槽位顺序发，槽位是
     * 「A、Ctrl」时 A 先到、Ctrl 后到，容器里只是一次普通按键，Ctrl+A 根本不会成立。</p>
     *
     * @return 按下顺序的槽位下标
     */
    @NonNull
    protected int[] getOrderedBindingIndices() {
        int count = getBindingCount();
        int size = 0;
        for (int i = 0; i < count; i++) {
            if (config.bindings[i] != null)
                size++;
        }

        int[] order = new int[size];
        int at = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < count; i++) {
                Binding binding = config.bindings[i];
                if (binding == null || isModifierBinding(binding) != (pass == 0))
                    continue;
                order[at++] = i;
            }
        }
        return order;
    }

    private static boolean isModifierBinding(@NonNull Binding binding) {
        if (binding.getType() != Binding.Type.Keyboard
                || !(binding.getItem() instanceof StandardKey key))
            return false;
        return switch (key) {
            case LShift, RShift, LCtrl, RCtrl, LAlt, RAlt, LWin, RWin -> true;
            default -> false;
        };
    }

    private void performBindings(boolean start) {
        int[] order = getOrderedBindingIndices();
        if (start) {
            for (int index : order)
                getBindingHandler(index).start(config.bindings[index]);
        } else {
            /* 抬起按按下顺序倒着来：主键先抬、修饰键后抬。 */
            for (int i = order.length - 1; i >= 0; i--) {
                BindingHandler handler = bindingHandlers[order[i]];
                if (handler != null)
                    handler.stop();
            }
            /* 按下期间配置可能被改过（切类型、删绑定），当时的 handler 未必还在上面的
             * 顺序里；停止要扫满整个数组，不能漏下任何一个。 */
            for (int i = 0; i < MaxBindingCount; i++) {
                BindingHandler handler = bindingHandlers[i];
                if (handler != null)
                    handler.stop();
            }
        }
    }

    @NonNull
    private BindingHandler getBindingHandler(int index) {
        if (bindingHandlers[index] == null)
            bindingHandlers[index] = new BindingHandler(inputInterface);
        return bindingHandlers[index];
    }

    /**
     * 底色：始终是一整块面。常驻态最实，按下时变浅、退一档，形成"按进去"的反馈。
     *
     * <p>以前松开态只画一圈白线（STROKE），白色画面上直接消失；现在松开与按下都是实心面色，
     * 靠"面"而不是"线"与背景分开，这也是 MD3 按钮的表达方式。</p>
     */
    private void updateBorderPaint() {
        borderPaint.setStyle(Paint.Style.FILL);
        borderPaint.setColor(state == State.Pressed ? SurfacePressedColor : SurfaceColor);
        borderPaint.setAntiAlias(true);
    }

    /** 前景：深色面上永远用浅色字，不受按下状态影响。 */
    private void updateTextPaint() {
        textPaint.setColor(OnSurfaceColor);
        textPaint.setAntiAlias(true);
    }

    private static class PaintCache {

        // text cache
        public String text;
        public float textStartX;
        public float textCenterY;

        // border cache
        public float circleCenterX;
        public float circleCenterY;
        public float circleRadius;
        public RectF borderRect = new RectF();
        public float radiusSize;
    }

    public static class Config extends BaseWidget.Config {

        private static final float DefaultSize = 0.12f;

        public Shape shape = Shape.Circle;
        public String text = "";
        public Binding[] bindings = new Binding[MaxBindingCount];
        public boolean toggleSwitch;

        public Config() {
            super(DefaultSize);
        }

        @Override
        protected float getNormalizedSize() {
            return DefaultSize * scale;
        }

        @NonNull
        @Override
        public Config copy() {
            Config copy = createConfig();
            copyCommonTo(copy);
            copy.shape = shape;
            copy.text = text;
            copy.toggleSwitch = toggleSwitch;
            System.arraycopy(bindings, 0, copy.bindings, 0, bindings.length);
            return copy;
        }

        /** 组合键覆写成自己的配置类型，复制逻辑直接继承。 */
        @NonNull
        protected Config createConfig() {
            return new Config();
        }
    }
}
