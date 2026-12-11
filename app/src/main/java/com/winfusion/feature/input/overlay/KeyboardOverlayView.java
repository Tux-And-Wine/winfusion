package com.winfusion.feature.input.overlay;

import static com.winfusion.feature.input.key.StandardKey.LAlt;
import static com.winfusion.feature.input.key.StandardKey.LCtrl;
import static com.winfusion.feature.input.key.StandardKey.LShift;
import static com.winfusion.feature.input.key.StandardKey.LWin;
import static com.winfusion.feature.input.key.StandardKey.RAlt;
import static com.winfusion.feature.input.key.StandardKey.RCtrl;
import static com.winfusion.feature.input.key.StandardKey.RShift;
import static com.winfusion.feature.input.key.StandardKey.RWin;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.key.StandardKey;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * 从画面底部呼出的屏幕键盘。
 *
 * <p>键位与绘制来自 {@link KeyboardRenderer}（与叠加层编辑器里的键盘选择弹窗同一份），
 * 这里只负责把触摸翻译成物理键事件，走的是虚拟控件同一条
 * {@link InputInterface#onKeyboardEvent} 通道。</p>
 *
 * <p>修饰键是"点一下锁住、再点一下松开"：手机上按住 Shift 就没手指点字母了。</p>
 */
public class KeyboardOverlayView extends View {

    /** 点一下锁住、再点一下松开的修饰键。 */
    private static final Set<StandardKey> StickyKeys = Set.of(
            LShift, RShift, LCtrl, RCtrl, LAlt, RAlt, LWin, RWin);

    private final KeyboardRenderer renderer = new KeyboardRenderer();
    /** 当前锁住的修饰键（画成选中态）。 */
    private final Set<StandardKey> lockedKeys = new HashSet<>();
    private StandardKey pressedKey;
    /** 本次手势已经完成过一次切换（按下或松开修饰键），后续的 move 不再处理。 */
    private boolean toggledInGesture;
    private InputInterface inputInterface;

    public KeyboardOverlayView(Context context) {
        this(context, null);
    }

    public KeyboardOverlayView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(false);
    }

    /** 发键通道。容器起来之后由宿主设置。 */
    public void setInputInterface(@NonNull InputInterface inputInterface) {
        this.inputInterface = inputInterface;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        /* 宿主给了确定高度就照办（对齐系统键盘高度那档），否则按键盘自身比例算。
         * 渲染器会把键位在这个高度里居中，宽高比不变，不会把键帽拉变形。 */
        int height = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
                ? MeasureSpec.getSize(heightMeasureSpec)
                : Math.round(width / KeyboardRenderer.ASPECT_RATIO);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        renderer.resize(width, height);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        renderer.draw(canvas);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        /* 一律消费：键盘盖在画面上，点空的缝隙也不该漏给底下的窗口。 */
        if (inputInterface == null)
            return true;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                toggledInGesture = false;
                StandardKey key = renderer.hitTest(event.getX(), event.getY());
                if (key == null)
                    return true;
                // 已锁住的修饰键：这一次点击是松开它，本次手势到此为止。
                if (lockedKeys.contains(key)) {
                    unlockKey(key);
                    toggledInGesture = true;
                } else {
                    pressKey(key);
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                /* 按下后几乎必然带几个 move。手势里已经切换过修饰键的话必须什么都不做，
                 * 否则解锁之后紧跟的 move 会重新把它按回去，表现就是松不开。 */
                if (toggledInGesture)
                    return true;
                StandardKey key = renderer.hitTest(event.getX(), event.getY());
                if (key == pressedKey)
                    return true;
                releasePressedKey();
                if (key != null)
                    pressKey(key);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releasePressedKey();
            default -> {
            }
        }

        invalidate();
        return true;
    }

    /** 收起键盘前把按住的键全部松开，免得容器里一直压着某个键。 */
    public void releaseAll() {
        releasePressedKey();
        for (StandardKey key : new ArrayList<>(lockedKeys))
            unlockKey(key);
        toggledInGesture = false;
        invalidate();
    }

    private void pressKey(@NonNull StandardKey key) {
        pressedKey = key;
        inputInterface.onKeyboardEvent(new KeyboardEvent(KeyState.Pressed, key));

        if (StickyKeys.contains(key)) {
            lockedKeys.add(key);
            renderer.setSelectedKeys(lockedKeys);
            // 修饰键按一下就锁住，本次手势不再处理后续移动。
            toggledInGesture = true;
        } else {
            renderer.setPressedKey(key);
        }
    }

    private void releasePressedKey() {
        if (pressedKey == null)
            return;

        StandardKey key = pressedKey;
        pressedKey = null;
        renderer.setPressedKey(null);

        // 修饰键抬手不松开：它已经锁住，等下一次点击再放。
        if (!StickyKeys.contains(key))
            inputInterface.onKeyboardEvent(new KeyboardEvent(KeyState.Released, key));
    }

    private void unlockKey(@NonNull StandardKey key) {
        lockedKeys.remove(key);
        inputInterface.onKeyboardEvent(new KeyboardEvent(KeyState.Released, key));
        renderer.setSelectedKeys(lockedKeys);
    }
}
