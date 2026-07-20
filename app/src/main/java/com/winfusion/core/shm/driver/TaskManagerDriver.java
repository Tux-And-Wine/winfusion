package com.winfusion.core.shm.driver;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shm.exception.SHMDriverException;
import com.winfusion.core.shm.exception.SHMServerException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

public class TaskManagerDriver implements BaseSHMDriver {

    static {
        System.loadLibrary("winfusion");
    }

    public static final int KILL_BY_PID = 1;
    public static final int KILL_BY_NAME = 2;

    private static final String TAG = "TaskManagerDriver";
    private static final long NullPtr = 0;
    private static final int InvalidFd = -1;

    private final Object lifecycleLock = new Object();
    private final Object processLock = new Object();
    private final ExecutorService callbackExecutor;
    private final DriverRuntimeCallback callback;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<ProcessInfo> processes = new ArrayList<>();
    private long jniHandle = NullPtr;
    private Thread loopThread;
    private int memFD = InvalidFd;
    private boolean stopping;
    private int lastProcessCount;

    public TaskManagerDriver(@NonNull ExecutorService callbackExecutor,
                             @NonNull DriverRuntimeCallback callback) {
        this.callbackExecutor = callbackExecutor;
        this.callback = callback;
    }

    @NonNull
    @Override
    public String name() {
        return "WinfusionTaskManagerDriver";
    }

    @Override
    public boolean attach() throws SHMDriverException {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                return false;

            long handle = setupTaskManagerDriver();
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
                        "Winfusion-TaskManager");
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

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    @NonNull
    public List<ProcessInfo> getProcesses() {
        synchronized (processLock) {
            return new ArrayList<>(processes);
        }
    }

    public void killProcess(int pid) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                killProcessNative(jniHandle, KILL_BY_PID, pid, "");
        }
    }

    public void killProcess(@NonNull String processName) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                killProcessNative(jniHandle, KILL_BY_NAME, 0, processName);
        }
    }

    public void exec(@NonNull String command, @Nullable String parameters) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                execNative(jniHandle, command, parameters == null ? "" : parameters);
        }
    }

    public void setProcessAffinity(int pid, int affinityMask) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                setAffinityNative(jniHandle, pid, affinityMask, "");
        }
    }

    public void setProcessAffinity(@NonNull String processName, int affinityMask) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                setAffinityNative(jniHandle, 0, affinityMask, processName);
        }
    }

    public void bringToFront(@NonNull String processName) {
        bringToFront(processName, 0);
    }

    public void bringToFront(@NonNull String processName, long windowHandle) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                bringToFrontNative(jniHandle, processName, windowHandle);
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
                    Log.e(TAG, "Failed to dispatch task manager runtime failure.", exception);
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
                Log.e(TAG, "Task manager driver cannot detach from its loop thread.");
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
    private void dispatchProcess(int pid, int affinityMask, long memoryUsage,
                                 int wow64Process, String name, int index, int count) {
        ProcessInfo info = new ProcessInfo(pid, name == null ? "" : name, memoryUsage,
                affinityMask, wow64Process != 0);
        synchronized (processLock) {
            if (index == 0 || processes.size() != count)
                processes.clear();
            while (processes.size() < count)
                processes.add(null);
            if (index >= 0 && index < count)
                processes.set(index, info);
            lastProcessCount = count;
        }
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onProcessInfo(index, count, info);
            });
        } catch (RuntimeException exception) {
            Log.e(TAG, "Failed to dispatch process info.", exception);
        }
    }

    @SuppressWarnings("unused")
    private void dispatchListDone(int count) {
        List<ProcessInfo> snapshot;
        synchronized (processLock) {
            lastProcessCount = count;
            if (count == 0)
                processes.clear();
            snapshot = new ArrayList<>();
            for (ProcessInfo process : processes) {
                if (process != null)
                    snapshot.add(process);
            }
            processes.clear();
            processes.addAll(snapshot);
        }
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onProcessList(snapshot);
            });
        } catch (RuntimeException exception) {
            Log.e(TAG, "Failed to dispatch process list.", exception);
        }
    }

    private void cleanupLocked(long handle) {
        doClean(handle);
        loopThread = null;
        memFD = InvalidFd;
        jniHandle = NullPtr;
        stopping = false;
        synchronized (processLock) {
            processes.clear();
            lastProcessCount = 0;
        }
    }

    private native long setupTaskManagerDriver() throws SHMDriverException;

    private native int setupSharedMemory(long handle) throws SHMDriverException;

    private native void startDriverLoop(long handle) throws SHMServerException;

    private native void stopDriverLoop(long handle);

    private native void killProcessNative(long handle, int mode, int pid, String name);

    private native void execNative(long handle, String command, String parameters);

    private native void setAffinityNative(long handle, int pid, int affinityMask, String name);

    private native void bringToFrontNative(long handle, String name, long windowHandle);

    private native void doClean(long handle);

    public interface Listener {

        default void onProcessInfo(int index, int count, @NonNull ProcessInfo processInfo) {
        }

        default void onProcessList(@NonNull List<ProcessInfo> processes) {
        }
    }

    public static final class ProcessInfo {
        public final int pid;
        public final String name;
        public final long memoryUsage;
        public final int affinityMask;
        public final boolean wow64Process;

        public ProcessInfo(int pid, @NonNull String name, long memoryUsage,
                           int affinityMask, boolean wow64Process) {
            this.pid = pid;
            this.name = name;
            this.memoryUsage = memoryUsage;
            this.affinityMask = affinityMask;
            this.wow64Process = wow64Process;
        }
    }
}
