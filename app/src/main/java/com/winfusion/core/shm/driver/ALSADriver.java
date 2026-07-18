package com.winfusion.core.shm.driver;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.exception.SHMDriverException;
import com.winfusion.core.shm.exception.SHMServerException;

import java.util.concurrent.ExecutorService;

public class ALSADriver implements BaseSHMDriver {

    static {
        System.loadLibrary("winfusion");
    }

    private static final String TAG = "ALSADriver";
    private static final long NullPtr = 0;
    private static final int InvalidFd = -1;
    private final Object lifecycleLock = new Object();
    private final ExecutorService callbackExecutor;
    private final DriverRuntimeCallback callback;
    private final int volumeGain;
    private long jniHandle = NullPtr;
    private Thread loopThread;
    private int memFD = InvalidFd;
    private boolean stopping;

    public ALSADriver(int volumeGain,
                      @NonNull ExecutorService callbackExecutor,
                      @NonNull DriverRuntimeCallback callback) {
        this.volumeGain = volumeGain;
        this.callbackExecutor = callbackExecutor;
        this.callback = callback;
    }

    @NonNull
    @Override
    public String name() {
        return "WinfusionALSADriver";
    }

    @Override
    public boolean attach() throws SHMDriverException {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                return false;

            long handle = setupALSADriver(volumeGain);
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
                        "Winfusion-ALSA");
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
                    Log.e(TAG, "Failed to dispatch ALSA runtime failure.", exception);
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
                Log.e(TAG, "ALSA driver cannot detach from its loop thread.");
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

    private void cleanupLocked(long handle) {
        doClean(handle);
        loopThread = null;
        memFD = InvalidFd;
        jniHandle = NullPtr;
        stopping = false;
    }

    @Override
    public int getSharedMemoryFd() {
        synchronized (lifecycleLock) {
            return memFD;
        }
    }

    private native long setupALSADriver(int volumeGain) throws SHMDriverException;

    private native int setupSharedMemory(long handle) throws SHMDriverException;

    private native void startDriverLoop(long handle) throws SHMServerException;

    private native void stopDriverLoop(long handle);

    private native void doClean(long handle);
}
