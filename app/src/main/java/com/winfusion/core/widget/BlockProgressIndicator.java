package com.winfusion.core.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 方块进度指示器。
 * <p>
 * 用一排正方形表示进度：确定进度时按百分比填充方块；
 * 不确定进度时一个暗色窗口从左往右循环扫过，方块逐个变暗又显现。
 * </p>
 */
public class BlockProgressIndicator extends View {

    private static final int BLOCK_COUNT = 12;
    private static final float GAP_DP = 3f;
    private static final float BLOCK_SIZE_DP = 10f;
    private static final long ANIM_DURATION_MS = 900L;
    private static final float SCAN_WINDOW = 2f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int indicatorColor;
    private final int trackColor;

    private boolean indeterminate = true;
    private float progress;
    private ValueAnimator animator;
    private float animValue;

    public BlockProgressIndicator(@NonNull Context context) {
        this(context, null);
    }

    public BlockProgressIndicator(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.colorAccent, value, true);
        indicatorColor = value.data;
        trackColor = Color.argb(0x40, Color.red(indicatorColor), Color.green(indicatorColor),
                Color.blue(indicatorColor));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = (int) dp(BLOCK_SIZE_DP);
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
                resolveSize(size, heightMeasureSpec));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float gap = dp(GAP_DP);
        float size = Math.min(dp(BLOCK_SIZE_DP), getHeight());
        float totalWidth = BLOCK_COUNT * size + (BLOCK_COUNT - 1) * gap;
        float startX = (getWidth() - totalWidth) / 2f;
        float top = (getHeight() - size) / 2f;

        if (indeterminate) {
            // 暗窗口从左边进入，扫过全部方块后从右边离开，再从头循环
            float phase = animValue * (BLOCK_COUNT + SCAN_WINDOW) - SCAN_WINDOW / 2f;
            for (int i = 0; i < BLOCK_COUNT; i++) {
                float dist = Math.abs(i - phase);
                float t = clamp((dist - 0.5f) / SCAN_WINDOW, 0f, 1f);
                paint.setColor(lerpColor(trackColor, indicatorColor, t));
                drawBlock(canvas, startX, top, size, gap, i);
            }
        } else {
            float filled = progress * BLOCK_COUNT;
            for (int i = 0; i < BLOCK_COUNT; i++) {
                paint.setColor(i < filled ? indicatorColor : trackColor);
                drawBlock(canvas, startX, top, size, gap, i);
            }
        }
    }

    private void drawBlock(@NonNull Canvas canvas, float startX, float top, float size,
                           float gap, int index) {
        float left = startX + index * (size + gap);
        canvas.drawRect(left, top, left + size, top + size, paint);
    }

    public void setIndeterminate(boolean indeterminate) {
        this.indeterminate = indeterminate;
        if (indeterminate) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(ANIM_DURATION_MS);
                animator.setRepeatCount(ValueAnimator.INFINITE);
                animator.setInterpolator(new LinearInterpolator());
                animator.addUpdateListener(animation -> {
                    animValue = (float) animation.getAnimatedValue();
                    invalidate();
                });
            }
            animator.start();
        } else if (animator != null) {
            animator.cancel();
        }
        invalidate();
    }

    public void setProgressCompat(int progress, boolean animated) {
        this.progress = Math.max(0, Math.min(progress, 100)) / 100f;
        setIndeterminate(false);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(value, max));
    }

    private static int lerpColor(int from, int to, float t) {
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(a, r, g, b);
    }
}
