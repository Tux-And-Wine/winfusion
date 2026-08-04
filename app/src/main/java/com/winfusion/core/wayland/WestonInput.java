package com.winfusion.core.wayland;

import androidx.annotation.Nullable;

public class WestonInput {

    private static final long NullPtr = 0;

    private final Object lifecycleLock;
    private long jniHandle;

    protected WestonInput(long jniHandle, Object lifecycleLock) {
        this.jniHandle = jniHandle;
        this.lifecycleLock = lifecycleLock;
    }

    protected void setJniHandle(long jniHandle) {
        synchronized (lifecycleLock) {
            this.jniHandle = jniHandle;
        }
    }

    public void performTouch(int touchId, int touchType, float x, float y) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                performTouch(jniHandle, touchId, touchType, x, y);
        }
    }

    public void performKey(int key, int keyState) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                performKey(jniHandle, key, keyState);
        }
    }

    public void performPointer(int pointerType, float x, float y) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                performPointer(jniHandle, pointerType, x, y);
        }
    }

    public void performButton(int button, int buttonState) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                performButton(jniHandle, button, buttonState);
        }
    }

    public void performAxis(int axisType, float value, boolean hasDiscrete, int discrete) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                performAxis(jniHandle, axisType, value, hasDiscrete, discrete);
        }
    }

    public void updateText(@Nullable byte[] preedit, int cursorBegin, int cursorEnd,
                           @Nullable byte[] commit) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                updateText(jniHandle, preedit, cursorBegin, cursorEnd, commit);
        }
    }

    private native void performTouch(long handle, int touchId, int touchType, float x, float y);

    private native void performKey(long handle, int key, int keyState);

    private native void performPointer(long handle, int pointerType, float x, float y);

    private native void performButton(long handle, int button, int buttonState);

    private native void performAxis(long handle, int axisType, float value, boolean hasDiscrete,
                                    int discrete);

    private native void updateText(long handle, @Nullable byte[] preedit, int cursorBegin,
                                   int cursorEnd, @Nullable byte[] commit);
}
