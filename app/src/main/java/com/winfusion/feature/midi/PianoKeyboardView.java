package com.winfusion.feature.midi;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.SparseIntArray;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.utils.ThemeUtils;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 一条可以按的钢琴键盘（自绘）。
 * <p>
 * 只做一件事：把手指落在哪个键翻译成 MIDI 音符号，通过 {@link Listener} 报给外面；
 * 是否发得出去、发给谁，一概不管。调试页拿它来确认合成器到底出不出声。
 * </p>
 * <p>
 * 几个刻意的实现选择：
 * </p>
 * <ul>
 *   <li><b>整键盘按宽度铺满</b>，不做横向滚动。滚动容器会与「按住某个键再滑到下一个键」
 *       （滑音）抢手势，要么滚不动要么按不准。八度数由 {@link #setOctaves(int)} 控制，
 *       小屏就调少一点。</li>
 *   <li><b>按 pointer 记账而不是按「当前按下的键」</b>：多点触控下每个手指各自持有一个音，
 *       手指滑出键区就释放、滑进新键就换音。同一个音被两根手指按住时用计数处理，
 *       不会因为先松开的那根手指把后按的那根的音也断掉。</li>
 *   <li><b>黑键优先命中</b>：黑键画在白键之上且更短，命中判定必须跟着一致，
 *       否则按黑键会响出白键的音。</li>
 * </ul>
 */
public class PianoKeyboardView extends View {

    /** 一个八度里 7 个白键相对 C 的半音数（C D E F G A B）。 */
    private static final int[] WHITE_SEMITONES = {0, 2, 4, 5, 7, 9, 11};
    /** 一个八度里 5 个黑键相对 C 的半音数（C# D# F# G# A#）。 */
    private static final int[] BLACK_SEMITONES = {1, 3, 6, 8, 10};
    /**
     * 第 i 个黑键挂在第几个白键的右边界上。
     * 黑白键是 C#=C/D 之间、D#=D/E 之间、F#/G#/A# 同理，E 与 B 之间没有黑键。
     */
    private static final int[] BLACK_AFTER_WHITE = {0, 1, 3, 4, 5};

    private static final int MIN_OCTAVES = 1;
    private static final int MAX_OCTAVES = 3;
    /** 最低的白键起点：C0（MIDI 12）。 */
    private static final int MIN_BASE_NOTE = 12;
    /** 最高的白键起点：C6（MIDI 84）。再高配 3 个八度就超出 127 了。 */
    private static final int MAX_BASE_NOTE = 84;

    private static final String[] NOTE_NAMES = {
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    private static final float BLACK_WIDTH_RATIO = 0.62f;
    private static final float BLACK_HEIGHT_RATIO = 0.62f;
    /** 没在布局里写高度时用的默认高度。 */
    private static final float DEFAULT_HEIGHT_DP = 160f;
    /** 白键窄于这个宽度就不画音名了，否则字会糊成一片。 */
    private static final float LABEL_MIN_KEY_WIDTH_DP = 18f;

    private static final int COLOR_WHITE_KEY = 0xFFFDFDFD;
    private static final int COLOR_BLACK_KEY = 0xFF212121;
    private static final int COLOR_KEY_LINE = 0xFF9E9E9E;
    private static final int COLOR_KEY_LABEL = 0xFF757575;
    /** 按下底色偏亮时用的音名颜色。 */
    private static final int COLOR_KEY_LABEL_DARK = 0xFF212121;
    /** 按下底色偏暗时用的音名颜色。 */
    private static final int COLOR_KEY_LABEL_LIGHT = 0xFFFFFFFF;
    /** 取不到主题色时的按下高亮。 */
    private static final int COLOR_PRESSED_FALLBACK = 0xFF3F51B5;

    /** 没有音（手指在键区之外）。 */
    private static final int NO_NOTE = -1;

    /**
     * 按键回调。
     */
    public interface Listener {

        /**
         * 某个音被按下。
         *
         * @param note     MIDI 音符号（0 ~ 127）
         * @param velocity 力度（1 ~ 127）
         */
        void onNoteOn(int note, int velocity);

        /**
         * 某个音被松开。同一次按压一定会配对调用一次，页面退出时也会补上。
         *
         * @param note MIDI 音符号
         */
        void onNoteOff(int note);
    }

    /** 一个黑键的矩形与音高。 */
    private static final class BlackKey {
        final float left;
        final float right;
        final int note;

        BlackKey(float left, float right, int note) {
            this.left = left;
            this.right = right;
            this.note = note;
        }
    }

    @Nullable
    private Listener listener;

    /** 最左白键的音符号，恒为 C（12 的倍数）。 */
    private int baseNote = 60;
    private int octaves = 2;
    private int velocity = 100;

    /** 白键数量：每个八度 7 个，末尾再补一个 C 收尾。 */
    private int whiteCount = 1;
    private float whiteWidth;
    private float blackWidth;
    private float blackHeight;

    private final List<BlackKey> blackKeys = new ArrayList<>();

    /** pointerId -> 该手指当前按住的音。 */
    private final SparseIntArray pointerNotes = new SparseIntArray();
    /** 音符号 -> 有几个手指按住它。 */
    private final SparseIntArray pressedCounts = new SparseIntArray();

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int pressedColor = COLOR_PRESSED_FALLBACK;
    /** 按下时的音名颜色，按底色亮度取黑白里对比更强的一侧。 */
    private int pressedLabelColor = contrastLabelColor(COLOR_PRESSED_FALLBACK);
    private float labelMinWidthPx;
    private float labelBaselinePadding;

    public PianoKeyboardView(Context context) {
        this(context, null);
    }

    public PianoKeyboardView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PianoKeyboardView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        fillPaint.setStyle(Paint.Style.FILL);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setColor(COLOR_KEY_LINE);
        linePaint.setStrokeWidth(UiUtils.dpToPx(context, 1f));
        labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(UiUtils.dpToPx(context, 10f));

        labelMinWidthPx = UiUtils.dpToPx(context, LABEL_MIN_KEY_WIDTH_DP);
        labelBaselinePadding = UiUtils.dpToPx(context, 6f);

        // colorPrimary 由 AppCompat 声明（Material 只声明 colorOn* 这类 M3 属性），
        // 且项目开了 nonTransitiveRClass，所以必须走 androidx.appcompat.R。
        int primary = ThemeUtils.getColorFromAttr(context, androidx.appcompat.R.attr.colorPrimary);
        if (primary != 0)
            pressedColor = primary;
        pressedLabelColor = contrastLabelColor(pressedColor);
    }

    // ------------------------------------------------------------------ 配置

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /**
     * 设置最左白键的音符号。不是 C（12 的倍数）时会向下取到最近的 C，并夹在 C0 ~ C6。
     */
    public void setBaseNote(int note) {
        int snapped = note - Math.floorMod(note, 12);
        this.baseNote = Math.max(MIN_BASE_NOTE, Math.min(MAX_BASE_NOTE, snapped));
        rebuildGeometry();
    }

    public int getBaseNote() {
        return baseNote;
    }

    /**
     * 设置键盘跨度（八度个数），夹在 {@value MIN_OCTAVES} ~ {@value MAX_OCTAVES}。
     */
    public void setOctaves(int octaves) {
        this.octaves = Math.max(MIN_OCTAVES, Math.min(MAX_OCTAVES, octaves));
        rebuildGeometry();
    }

    /**
     * 按键力度（1 ~ 127）。本视图不做力度感应，所有按键统一用它。
     */
    public void setVelocity(int velocity) {
        this.velocity = Math.max(1, Math.min(127, velocity));
    }

    /**
     * 一个音符号的名字，例如 60 -> {@code C4}。
     */
    @NonNull
    public static String noteName(int note) {
        int octave = Math.floorDiv(note, 12) - 1;
        return NOTE_NAMES[Math.floorMod(note, 12)] + octave;
    }

    /**
     * 给定底色，返回在黑 / 白里对比更强的那一侧，用于压在底色上的文字。
     */
    private static int contrastLabelColor(@ColorInt int background) {
        double luma = (0.299 * Color.red(background)
                + 0.587 * Color.green(background)
                + 0.114 * Color.blue(background)) / 255.0;
        return luma > 0.6 ? COLOR_KEY_LABEL_DARK : COLOR_KEY_LABEL_LIGHT;
    }

    // ------------------------------------------------------------------ 尺寸与几何

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = resolveSize(getSuggestedMinimumWidth(), widthMeasureSpec);
        int desired = UiUtils.dpToPx(getContext(), DEFAULT_HEIGHT_DP);
        setMeasuredDimension(width, resolveSize(desired, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildGeometry();
    }

    /**
     * 按当前宽度重建键位（白键宽、黑键矩形）。宽度还没量出来时只把白键数算出来。
     */
    private void rebuildGeometry() {
        int width = getWidth();
        int height = getHeight();

        whiteCount = octaves * WHITE_SEMITONES.length + 1;
        whiteWidth = width > 0 ? width / (float) whiteCount : 0f;
        blackWidth = whiteWidth * BLACK_WIDTH_RATIO;
        blackHeight = height * BLACK_HEIGHT_RATIO;

        blackKeys.clear();
        if (whiteWidth <= 0)
            return;

        for (int octave = 0; octave < octaves; octave++) {
            for (int i = 0; i < BLACK_SEMITONES.length; i++) {
                int whiteIndex = octave * WHITE_SEMITONES.length + BLACK_AFTER_WHITE[i];
                // 黑键骑在两个白键的交界上，中心对着交界线
                float boundary = (whiteIndex + 1) * whiteWidth;
                float left = boundary - blackWidth / 2f;
                blackKeys.add(new BlackKey(left, left + blackWidth,
                        baseNote + octave * 12 + BLACK_SEMITONES[i]));
            }
        }
        invalidate();
    }

    // ------------------------------------------------------------------ 绘制

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);

        int height = getHeight();
        if (whiteWidth <= 0 || height <= 0)
            return;

        boolean drawLabels = whiteWidth >= labelMinWidthPx;

        for (int i = 0; i < whiteCount; i++) {
            float left = i * whiteWidth;
            float right = left + whiteWidth;
            int note = whiteNoteAt(i);

            fillPaint.setColor(isPressed(note) ? pressedColor : COLOR_WHITE_KEY);
            canvas.drawRect(left, 0f, right, height, fillPaint);
            canvas.drawRect(left, 0f, right, height, linePaint);

            // 只在 C 上标音名：每组白键标一个既够认位置，又不会挤成一团
            if (drawLabels && Math.floorMod(note, 12) == 0) {
                labelPaint.setColor(isPressed(note) ? pressedLabelColor : COLOR_KEY_LABEL);
                canvas.drawText(noteName(note), left + whiteWidth / 2f,
                        height - labelBaselinePadding, labelPaint);
            }
        }

        // 黑键后画，压在白键之上
        for (BlackKey key : blackKeys) {
            fillPaint.setColor(isPressed(key.note) ? pressedColor : COLOR_BLACK_KEY);
            canvas.drawRect(key.left, 0f, key.right, blackHeight, fillPaint);
        }
    }

    private int whiteNoteAt(int whiteIndex) {
        return baseNote + (whiteIndex / WHITE_SEMITONES.length) * 12
                + WHITE_SEMITONES[whiteIndex % WHITE_SEMITONES.length];
    }

    private boolean isPressed(int note) {
        return pressedCounts.get(note, 0) > 0;
    }

    // ------------------------------------------------------------------ 触摸

    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                // 拦住外层滚动容器：按住键横向滑音（或手指稍微带点竖直抖动）会被它判成翻页
                // 手势，一旦被抢走，本 view 只会收到 CANCEL，按住的音全被掐掉。有手指落下
                // 就拦，抬完最后一根再放开，页面照常能从其它区域滚动。
                requestParentTouch(true);
                pressPointer(event.getPointerId(event.getActionIndex()),
                        event.getX(event.getActionIndex()),
                        event.getY(event.getActionIndex()));
                return true;

            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < event.getPointerCount(); i++)
                    dragPointer(event.getPointerId(i), event.getX(i), event.getY(i));
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                releasePointer(event.getPointerId(event.getActionIndex()));
                // getPointerCount() 含正在抬起的那根，故 ≤1 就是最后一根
                if (event.getPointerCount() <= 1)
                    requestParentTouch(false);
                return true;

            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                requestParentTouch(false);
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    /** 让外层容器在这段时间内不要抢手势；没有 parent 时是空操作。 */
    private void requestParentTouch(boolean disallowIntercept) {
        ViewParent parent = getParent();
        if (parent != null)
            parent.requestDisallowInterceptTouchEvent(disallowIntercept);
    }

    @Override
    protected void onDetachedFromWindow() {
        // 页面被关掉时手指可能还按着，补上 noteOff，免得合成器上留一串停不下来的音
        releaseAll();
        super.onDetachedFromWindow();
    }

    private void pressPointer(int pointerId, float x, float y) {
        int note = noteAt(x, y);
        if (note == NO_NOTE)
            return;

        releasePointer(pointerId);
        pointerNotes.put(pointerId, note);
        pressedCounts.put(note, pressedCounts.get(note, 0) + 1);
        invalidate();

        Listener current = listener;
        if (current != null)
            current.onNoteOn(note, velocity);
    }

    private void dragPointer(int pointerId, float x, float y) {
        int currentNote = pointerNotes.get(pointerId, NO_NOTE);
        int note = noteAt(x, y);
        if (note == currentNote)
            return;

        if (currentNote != NO_NOTE)
            releasePointer(pointerId);
        if (note != NO_NOTE)
            pressPointer(pointerId, x, y);
    }

    private void releasePointer(int pointerId) {
        int note = pointerNotes.get(pointerId, NO_NOTE);
        if (note == NO_NOTE)
            return;

        pointerNotes.delete(pointerId);
        int remaining = pressedCounts.get(note, 0) - 1;
        if (remaining > 0) {
            // 同一个音还被别的手指按着，不能断
            pressedCounts.put(note, remaining);
            return;
        }

        pressedCounts.delete(note);
        invalidate();

        Listener current = listener;
        if (current != null)
            current.onNoteOff(note);
    }

    private void releaseAll() {
        if (pointerNotes.size() == 0)
            return;
        for (int i = pointerNotes.size() - 1; i >= 0; i--)
            releasePointer(pointerNotes.keyAt(i));
        invalidate();
    }

    /**
     * 命中测试：先黑键后白键，与绘制顺序一致。
     *
     * @return 命中的音符号；落在键区之外返回 {@link #NO_NOTE}
     */
    private int noteAt(float x, float y) {
        if (x < 0f || y < 0f || x >= getWidth() || y >= getHeight() || whiteWidth <= 0)
            return NO_NOTE;

        if (y <= blackHeight) {
            for (BlackKey key : blackKeys) {
                if (x >= key.left && x < key.right)
                    return key.note;
            }
        }

        int whiteIndex = (int) (x / whiteWidth);
        if (whiteIndex < 0)
            whiteIndex = 0;
        if (whiteIndex >= whiteCount)
            whiteIndex = whiteCount - 1;
        return whiteNoteAt(whiteIndex);
    }

    /**
     * 仅供调试日志使用：{@code C4 - C6}。
     */
    @NonNull
    public String describeRange() {
        return String.format(Locale.ROOT, "%s - %s",
                noteName(baseNote), noteName(baseNote + octaves * 12));
    }
}
