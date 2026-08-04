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
