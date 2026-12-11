package com.winfusion.feature.input.overlay;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.input.key.StandardKey;

/**
 * 叠加层编辑器里选择按键用的键盘视图。
 *
 * <p>只负责把触摸翻译成"选中某一个键"这一层语义；键位布局、键帽绘制、命中判定都在
 * {@link KeyboardRenderer} 里，与方案里的键盘控件共用同一份渲染，避免两处各画一套。</p>
 */
public class KeyboardSelectorView extends View {

    private static final int DefaultWidth = 960; // px

    private final KeyboardRenderer renderer = new KeyboardRenderer();
    private StandardKey pressedKey;

    public KeyboardSelectorView(Context context) {
        super(context);
    }

    public KeyboardSelectorView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        StandardKey key = renderer.hitTest(event.getX(), event.getY());
        if (key == null) {
            pressedKey = null;
            renderer.setPressedKey(null);
            invalidate();
            return false;
        }

        if (event.getAction() == MotionEvent.ACTION_DOWN
                || event.getAction() == MotionEvent.ACTION_MOVE) {
            if (key != pressedKey) {
                pressedKey = key;
                renderer.setPressedKey(key);
            }
        } else if (event.getAction() == MotionEvent.ACTION_UP
                || event.getAction() == MotionEvent.ACTION_CANCEL) {
            pressedKey = null;
            renderer.setPressedKey(null);
            // 再点一次已选中的键是取消选择。
            renderer.setSelectedKey(renderer.getSelectedKey() == key ? null : key);
        }
        invalidate();
        return true;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        renderer.draw(canvas);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        int width;
        int height;

        if (widthMode == MeasureSpec.EXACTLY) {
            width = widthSize;
            height = (int) (width / KeyboardRenderer.ASPECT_RATIO);
        } else if (widthMode == MeasureSpec.AT_MOST) {
            width = Math.min(DefaultWidth, widthSize);
            height = (int) (width / KeyboardRenderer.ASPECT_RATIO);
        } else if (heightMode == MeasureSpec.EXACTLY) {
            height = heightSize;
            width = (int) (height * KeyboardRenderer.ASPECT_RATIO);
        } else if (heightMode == MeasureSpec.AT_MOST) {
            height = Math.min((int) (DefaultWidth / KeyboardRenderer.ASPECT_RATIO), heightSize);
            width = (int) (height * KeyboardRenderer.ASPECT_RATIO);
        } else {
            width = DefaultWidth;
            height = (int) (width / KeyboardRenderer.ASPECT_RATIO);
        }

        setMeasuredDimension(width, height);
        renderer.resize(width, height);
    }

    /** 选中一个键（null 表示清除选择）。 */
    public void setSelectedKey(@Nullable StandardKey selectedKey) {
        renderer.setSelectedKey(selectedKey);
        invalidate();
    }

    /** 当前选中的键；未选中时为 null。 */
    @Nullable
    public StandardKey getSelectedKey() {
        return renderer.getSelectedKey();
    }
}
