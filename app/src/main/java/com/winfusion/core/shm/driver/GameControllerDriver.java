package com.winfusion.core.shm.driver;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.exception.SHMDriverException;
import com.winfusion.core.shm.exception.SHMServerException;

import java.util.concurrent.ExecutorService;

public class GameControllerDriver implements BaseSHMDriver {

    static {
        System.loadLibrary("winfusion");
    }

    private static final String TAG = "GameControllerDriver";
    private static final long NullPtr = 0;
    private static final int InvalidFd = -1;
    private final Object lifecycleLock = new Object();
    private final ExecutorService callbackExecutor;
    private final DriverRuntimeCallback callback;
    private final RumbleCallback rumbleCallback;
    private long jniHandle = NullPtr;
    private Thread loopThread;
    private int memFD = InvalidFd;
    private boolean stopping;

    public GameControllerDriver(@NonNull ExecutorService callbackExecutor,
                                @NonNull DriverRuntimeCallback callback,
                                @NonNull RumbleCallback rumbleCallback) {
        this.callbackExecutor = callbackExecutor;
        this.callback = callback;
        this.rumbleCallback = rumbleCallback;
    }

    @NonNull
    @Override
    public String name() {
        return "WinfusionGameControllerDriver";
    }

    @Override
    public boolean attach() throws SHMDriverException {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                return false;

            long handle = setupGameControllerDriver();
            if (handle == NullPtr)
                return false;
            jniHandle = handle;
            stopping = false;
            try {
                memFD = setupSharedMemory(handle);
                if (memFD < 0) {
                    cleanupLocked(handle);
                    return false;
                }
                Thread thread = new Thread(() -> runLoop(handle),
                        "Winfusion-GameController");
                loopThread = thread;
                thread.start();
                return true;
            } catch (SHMDriverException e) {
                cleanupLocked(handle);
                throw e;
            } catch (RuntimeException | Error e) {
                cleanupLocked(handle);
                throw e;
            }
        }
    }

    public void publishState(int controllerId, int connected, long sequence, int buttons, int hat,
                             short leftX, short leftY, short rightX, short rightY,
                             int leftTrigger, int rightTrigger) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                publishStateNative(jniHandle, controllerId, connected, sequence, buttons, hat,
                        leftX, leftY, rightX, rightY, leftTrigger, rightTrigger);
        }
    }

    private void runLoop(long handle) {
        try {
            startDriverLoop(handle);
        } catch (SHMServerException e) {
            boolean report;
            synchronized (lifecycleLock) {
                report = !stopping && jniHandle == handle;
            }
            if (report) {
                try {
                    callbackExecutor.execute(() -> callback.onRuntimeFatal(this, e));
                } catch (RuntimeException exception) {
                    Log.e(TAG, "Failed to dispatch game controller runtime failure.", exception);
                }
            }
        } finally {
            synchronized (lifecycleLock) {
                lifecycleLock.notifyAll();
            }
        }
    }

    @Override
    public void detach() {
        Thread thread;
        long handle;

        synchronized (lifecycleLock) {
            handle = jniHandle;
            if (handle == NullPtr)
                return;
            stopping = true;
            thread = loopThread;
            stopDriverLoop(handle);
            if (Thread.currentThread() == thread) {
                Log.e(TAG, "Game controller driver cannot detach from its loop thread.");
                return;
            }
        }

        boolean interrupted = false;
        if (thread != null) {
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }

        synchronized (lifecycleLock) {
            if (jniHandle == handle)
                cleanupLocked(handle);
        }
        if (interrupted)
            Thread.currentThread().interrupt();
    }

    @Override
    public int getSharedMemoryFd() {
        synchronized (lifecycleLock) {
            return memFD;
        }
    }

    @SuppressWarnings("unused")
    private void dispatchRumble(int controllerId, int lowFrequency, int highFrequency,
                                int leftTrigger, int rightTrigger, int durationMs) {
        try {
            callbackExecutor.execute(() -> rumbleCallback.onRumble(this, controllerId,
                    lowFrequency, highFrequency, leftTrigger, rightTrigger, durationMs));
        } catch (RuntimeException exception) {
            Log.e(TAG, "Failed to dispatch game controller rumble.", exception);
        }
    }

    private void cleanupLocked(long handle) {
        doClean(handle);
        loopThread = null;
        memFD = InvalidFd;
        jniHandle = NullPtr;
        stopping = false;
    }

    private native long setupGameControllerDriver() throws SHMDriverException;

    private native int setupSharedMemory(long handle) throws SHMDriverException;

    private native void publishStateNative(long handle, int controllerId, int connected,
                                           long sequence, int buttons, int hat, short leftX,
                                           short leftY, short rightX, short rightY,
                                           int leftTrigger, int rightTrigger);

    private native void startDriverLoop(long handle) throws SHMServerException;

    private native void stopDriverLoop(long handle);

    private native void doClean(long handle);

    public interface RumbleCallback {

        void onRumble(@NonNull GameControllerDriver driver, int controllerId, int lowFrequency,
                      int highFrequency, int leftTrigger, int rightTrigger, int durationMs);
    }
}
