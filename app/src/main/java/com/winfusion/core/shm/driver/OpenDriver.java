package com.winfusion.core.shm.driver;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.exception.SHMDriverException;
import com.winfusion.core.shm.exception.SHMServerException;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;

/**
 * 容器内链接的落点驱动。
 *
 * <p>客户端是 rootfs 里的 {@code usr/bin/open}（winebrowser 通过它把 http/https/mailto
 * 转发出来），它连上共享内存通道后把整串目标写进环形队列；本驱动把收齐的目标交给宿主
 * （{@link Handler}），由宿主决定是不是用安卓浏览器真的打开。</p>
 *
 * <p>与手柄、任务管理器那两个驱动不同的是：这里的每一次连接都是「发一条就退」，所以
 * 连接的建立与断开都很频繁，一个驱动实例只服务一条连接（和另外两个驱动一样，
 * 由 {@code SHMServer} 按 clientId 一一对应）。</p>
 */
public class OpenDriver implements BaseSHMDriver {

    static {
        System.loadLibrary("winfusion");
    }

    private static final String TAG = "OpenDriver";
    private static final long NullPtr = 0;
    private static final int InvalidFd = -1;

    /**
     * 与 native 的 {@code OpenIPCStatus} 一一对应。
     * 宿主返回的值会被原样回给 rootfs 里的 {@code open} 程序，作为它退出码的依据
     * （所以这里不要随意改数值）。
     */
    public static final int STATUS_OK = 0;
    public static final int STATUS_DISABLED = 1;
    public static final int STATUS_UNHANDLED = 2;
    public static final int STATUS_INVALID = 3;
    public static final int STATUS_FAILED = 4;

    private final Object lifecycleLock = new Object();
    private final ExecutorService callbackExecutor;
    private final DriverRuntimeCallback callback;
    private final Handler handler;
    private long jniHandle = NullPtr;
    private Thread loopThread;
    private int memFD = InvalidFd;
    private boolean stopping;

    public OpenDriver(@NonNull ExecutorService callbackExecutor,
                      @NonNull DriverRuntimeCallback callback,
                      @NonNull Handler handler) {
        this.callbackExecutor = callbackExecutor;
        this.callback = callback;
        this.handler = handler;
    }

    @NonNull
    @Override
    public String name() {
        return "WinfusionOpenDriver";
    }

    @Override
    public boolean attach() throws SHMDriverException {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                return false;

            long handle = setupOpenDriver();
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
                        "Winfusion-Open");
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
                    Log.e(TAG, "Failed to dispatch open runtime failure.", exception);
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
                Log.e(TAG, "Open driver cannot detach from its loop thread.");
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

    /**
     * native 侧收齐目标后回调。跑在驱动自己的循环线程上，所以宿主可以同步给回状态。
     */
    @SuppressWarnings("unused")
    private int dispatchOpen(@NonNull byte[] target) {
        String value = new String(target, StandardCharsets.UTF_8);
        try {
            return handler.onOpen(value);
        } catch (RuntimeException | Error e) {
            Log.e(TAG, "Failed to handle link target: " + value, e);
            return STATUS_FAILED;
        }
    }

    private void cleanupLocked(long handle) {
        doClean(handle);
        loopThread = null;
        memFD = InvalidFd;
        jniHandle = NullPtr;
        stopping = false;
    }

    private native long setupOpenDriver() throws SHMDriverException;

    private native int setupSharedMemory(long handle) throws SHMDriverException;

    private native void startDriverLoop(long handle) throws SHMServerException;

    private native void stopDriverLoop(long handle);

    private native void doClean(long handle);

    public interface Handler {

        /**
         * 容器里点开了一条链接。
         *
         * @param target http/https/mailto 之类的目标串
         * @return {@code STATUS_*} 之一，会原样回给 rootfs 里的 {@code open} 程序
         */
        int onOpen(@NonNull String target);
    }
}
