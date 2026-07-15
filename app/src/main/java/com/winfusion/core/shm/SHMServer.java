package com.winfusion.core.shm;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shm.driver.BaseSHMDriver;
import com.winfusion.core.shm.exception.SHMServerException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;

public class SHMServer {

    static {
        System.loadLibrary("winfusion");
    }

    private static final String TAG = "SHMServer";
    private static final long NullPtr = 0;

    private final Object lifecycleLock = new Object();
    private final String unixSocketPath;
    private final SHMServerCallback callback;
    private final ConcurrentHashMap<Long, BaseSHMDriver> clientDriverMap =
            new ConcurrentHashMap<>();
    private volatile long jniHandle = NullPtr;
    private LoopTask loopTask;
    private volatile Thread loopThread;
    private boolean cleaning;

    private final class LoopTask extends FutureTask<Void> {
        private final long handle;
        private final CountDownLatch cleaned = new CountDownLatch(1);

        private LoopTask(long handle) {
            super(() -> {
                try {
                    epollLoop(handle);
                } catch (SHMServerException e) {
                    reportFatal(e);
                }
                return null;
            });
            this.handle = handle;
        }

        @Override
        public void run() {
            synchronized (lifecycleLock) {
                if (isCancelled())
                    return;
                loopThread = Thread.currentThread();
            }
            super.run();
        }

        @Override
        protected void done() {
            if (loopThread == null)
                loopThread = Thread.currentThread();
            synchronized (lifecycleLock) {
                cleaning = true;
                if (jniHandle == handle)
                    jniHandle = NullPtr;
            }
            try {
                cleanupDrivers();
            } finally {
                try {
                    doClean(handle);
                } finally {
                    synchronized (lifecycleLock) {
                        if (loopTask == this)
                            loopTask = null;
                        cleaning = false;
                        loopThread = null;
                    }
                    cleaned.countDown();
                }
            }
        }

        private void awaitCleanup() {
            boolean interrupted = false;
            while (true) {
                try {
                    cleaned.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted)
                Thread.currentThread().interrupt();
        }
    }

    public SHMServer(@NonNull String unixSocketPath, @NonNull SHMServerCallback callback) {
        this.unixSocketPath = unixSocketPath;
        this.callback = callback;
    }

    @NonNull
    public String getUnixSocketPath() {
        return unixSocketPath;
    }

    public void start(@NonNull ExecutorService service) throws SHMServerException {
        LoopTask task;
        long handle;

        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr || loopTask != null || cleaning)
                throw new SHMServerException("SHM server is running already.");

            handle = createServerSocket(unixSocketPath);
            if (handle == NullPtr)
                throw new SHMServerException("Failed to create SHM server socket.");

            boolean published = false;
            try {
                if (!createEpollAndCtrl(handle))
                    throw new SHMServerException("Failed to initialize SHM server epoll.");

                task = new LoopTask(handle);
                jniHandle = handle;
                loopTask = task;
                published = true;
            } finally {
                if (!published)
                    doClean(handle);
            }
        }

        try {
            service.execute(task);
        } catch (RuntimeException | Error e) {
            task.cancel(false);
            task.awaitCleanup();
            throw e;
        }
    }

    public void stop() {
        LoopTask task;

        synchronized (lifecycleLock) {
            task = loopTask;
            if (task == null)
                return;

            if (!cleaning && jniHandle != NullPtr)
                sendEpollShutDown(jniHandle);
            if (Thread.currentThread() == loopThread)
                return;
            if (!cleaning && jniHandle != NullPtr && loopThread == null)
                task.cancel(false);
        }
        task.awaitCleanup();
    }

    @SuppressWarnings("unused")
    private boolean JNIOnClientRequireDriver(long clientId, int clientType) {
        SHMDriverType type = SHMDriverType.fromValue(clientType);
        BaseSHMDriver driver = null;
        boolean attached = false;
        boolean mapped = false;
        boolean success = false;

        if (type == SHMDriverType.Unknown || clientDriverMap.containsKey(clientId))
            return false;

        try {
            driver = callback.onRequireDriver(clientType);
            if (driver == null)
                return false;

            attached = driver.attach();
            if (!attached)
                return false;

            if (clientDriverMap.putIfAbsent(clientId, driver) != null)
                return false;
            mapped = true;
            callback.onDriverAttached(driver);
            sendSharedMemoryToClient(jniHandle, clientId, driver.getSharedMemoryFd());
            success = true;
            return true;
        } catch (Throwable throwable) {
            reportFatal(new SHMServerException(throwable));
            return false;
        } finally {
            if (!success && driver != null && attached) {
                if (mapped)
                    clientDriverMap.remove(clientId, driver);
                rollbackDriver(driver, mapped);
            }
        }
    }

    @SuppressWarnings("unused")
    private void JNIOnClientClosed(long clientId) {
        BaseSHMDriver driver = clientDriverMap.remove(clientId);
        if (driver != null)
            detachDriver(driver);
    }

    private void cleanupDrivers() {
        for (Map.Entry<Long, BaseSHMDriver> entry : clientDriverMap.entrySet()) {
            if (clientDriverMap.remove(entry.getKey(), entry.getValue()))
                detachDriver(entry.getValue());
        }
    }

    private void rollbackDriver(@NonNull BaseSHMDriver driver, boolean notify) {
        try {
            driver.detach();
        } catch (Throwable throwable) {
            reportFatal(new SHMServerException(throwable));
        }
        if (notify) {
            try {
                callback.onDriverDetached(driver);
            } catch (Throwable throwable) {
                Log.e(TAG, "SHM driver detach callback failed.", throwable);
            }
        }
    }

    private void detachDriver(@NonNull BaseSHMDriver driver) {
        rollbackDriver(driver, true);
    }

    private void reportFatal(@NonNull SHMServerException exception) {
        try {
            callback.onRuntimeFatal(exception);
        } catch (Throwable throwable) {
            Log.e(TAG, "SHM runtime fatal callback failed.", throwable);
        }
    }

    private native long createServerSocket(@NonNull String path) throws SHMServerException;

    private native boolean createEpollAndCtrl(long handle) throws SHMServerException;

    private native void epollLoop(long handle) throws SHMServerException;

    private native void sendEpollShutDown(long handle);

    private native void doClean(long handle);

    private native void sendSharedMemoryToClient(long handle, long clientId, int memFd)
            throws SHMServerException;
}
