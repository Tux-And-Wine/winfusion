package com.winfusion.core.wayland;

import android.content.Context;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;

/** Focusable bridge between Android IMEs and Wayland text-input-v3. */
public final class WestonInputConnection extends View {

    public interface Callback {
        void onTextUpdate(@Nullable byte[] preedit, int cursorBegin, int cursorEnd,
                          @Nullable byte[] commit);
        boolean onKeyEvent(@NonNull KeyEvent event);

        /**
         * 抢在输入法之前接住物理键盘的按键（见 {@link #dispatchKeyEventPreIme}）。
         *
         * @return true 表示已转发给容器，事件到此为止，不再交给输入法
         */
        boolean onPreImeKeyEvent(@NonNull KeyEvent event);
    }

    private Callback callback;

    public WestonInputConnection(@NonNull Context context) {
        this(context, null);
    }

    public WestonInputConnection(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setAlpha(0f);
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    public void showKeyboard() {
        requestFocus();
        InputMethodManager manager = (InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        manager.restartInput(this);
        post(() -> manager.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT));
    }

    public void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager)
                getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        manager.hideSoftInputFromWindow(getWindowToken(), 0);
        clearFocus();
    }

    /**
     * 抢在输入法之前接住物理键盘的按键，转发给容器。
     *
     * <p>Android 的按键派发链是 {@code nativePreIme → viewPreIme → 输入法 → … → viewPostIme}，
     * 而 {@code Activity.dispatchKeyEvent} 在**最后**那一级。只要输入法处于活动状态，**字符键的
     * 按下就会被输入法这一级消费掉**（它拿去产生文本），Activity 只收得到抬起——容器里看到的
     * 就是"这个键从没被按下，却时不时松开一次"，游戏里按了完全没反应。
     *
     * <p>为什么症状看起来是"只有一部分键失灵"：输入法只碰字符键。回车、退格、方向键、Delete
     * 这些它不管的键照旧走 {@code dispatchKeyEvent}，一直是好的。
     *
     * <p>这个 View 本身就是让输入法常驻的那一个（{@link #onCheckIsTextEditor()} 为真 + 提供
     * {@link InputConnection}），所以焦点在它身上时，{@code viewPreIme} 那一级必然经过它——这是
     * 整条链里唯一比输入法更早的位置，也是最可靠的一个。
     */
    @Override
    public boolean dispatchKeyEventPreIme(KeyEvent event) {
        Callback current = callback;
        if (current != null && current.onPreImeKeyEvent(event))
            return true;
        return super.dispatchKeyEventPreIme(event);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Nullable
    @Override
    public InputConnection onCreateInputConnection(@NonNull EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                EditorInfo.IME_FLAG_NO_FULLSCREEN |
                EditorInfo.IME_ACTION_NONE;
        return new BridgeConnection(this);
    }

    private final class BridgeConnection extends BaseInputConnection {

        private BridgeConnection(@NonNull View targetView) {
            super(targetView, true);
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            Callback current = callback;
            if (current == null)
                return false;
            String value = text == null ? "" : text.toString();
            int cursor = value.getBytes(StandardCharsets.UTF_8).length;
            current.onTextUpdate(value.getBytes(StandardCharsets.UTF_8), cursor, cursor, null);
            return true;
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            Callback current = callback;
            if (current == null)
                return false;
            String value = text == null ? "" : text.toString();
            current.onTextUpdate(new byte[0], 0, 0,
                    value.getBytes(StandardCharsets.UTF_8));
            return true;
        }

        @Override
        public boolean finishComposingText() {
            Callback current = callback;
            if (current == null)
                return false;
            current.onTextUpdate(new byte[0], 0, 0, null);
            return true;
        }

        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            Callback current = callback;
            return current != null && current.onKeyEvent(event);
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            Callback current = callback;
            if (current == null)
                return false;
            for (int i = 0; i < beforeLength; i++) {
                if (!sendKey(current, KeyEvent.KEYCODE_DEL))
                    return false;
            }
            for (int i = 0; i < afterLength; i++) {
                if (!sendKey(current, KeyEvent.KEYCODE_FORWARD_DEL))
                    return false;
            }
            return true;
        }

        @Override
        public boolean performEditorAction(int actionCode) {
            Callback current = callback;
            return current != null && sendKey(current, KeyEvent.KEYCODE_ENTER);
        }

        private boolean sendKey(@NonNull Callback current, int keyCode) {
            return current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) &&
                    current.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        }
    }
}
