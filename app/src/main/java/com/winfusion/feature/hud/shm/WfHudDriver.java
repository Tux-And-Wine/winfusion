package com.winfusion.feature.hud.shm;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.core.shm.exception.SHMDriverException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * 安卓侧 HUD 的宿主侧驱动：轮询 {@code hud.shm}，把 MangoHud 节点写进来的采样
 * 回调给界面。
 *
 * <p>与任务管理器的 {@code helper.shm} 分开：这里只有显示数据，没有进程表、没有
 * 命令槽，也不需要 winfusionhelper.exe 参与。写方是图形进程里的 MangoHud，
 * 容器退出时它随进程消失，映射里留下的最后一份数据由调用方按 tick 新鲜度丢弃。</p>
 *
 * <p>映射的读写全部在一条轮询线程上，这样 {@link #detach()} 可以安全地
 * 「先停线程、再关映射」。</p>
 */
public final class WfHudDriver implements AutoCloseable {

    private static final String TAG = "WfHudDriver";

    /**
     * 映射文件名。宿主放在 rootfs 的 {@code usr/tmp} 下，容器侧通过
     * {@code WINFUSION_HUD_SHM} 拿到绝对路径。
     */
    public static final String SHM_FILE_NAME = "hud.shm";

    /** 轮询步长。写方一秒发布一次，这个值只决定宿主最多晚多久看到。 */
    private static final long POLL_INTERVAL_MS = 100L;

    public interface Listener {
        /** 读到一份新的 HUD 采样。在回调线程上异步送来，调用方自己切主线程。 */
        default void onHud(@NonNull WfHudShm.Hud hud) {
        }
    }

    private final Path mappingPath;
    private final ExecutorService callbackExecutor;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private final Object lock = new Object();
    private WfHudShm mapping;
    private Thread thread;
    private volatile boolean running;

    /* ---- 只在轮询线程上访问 ---- */
    private int lastTick;
    private boolean invalidLogged;

    public WfHudDriver(@NonNull ExecutorService callbackExecutor, @NonNull Path mappingPath) {
        this.callbackExecutor = callbackExecutor;
        this.mappingPath = mappingPath;
    }

    /** 建映射 + 起轮询线程。幂等。 */
    public boolean attach() throws SHMDriverException {
        synchronized (lock) {
            if (mapping != null)
                return true;
            try {
                mapping = new WfHudShm(mappingPath);
            } catch (IOException e) {
                throw new SHMDriverException("Failed to create HUD mapping: " + mappingPath, e);
            }
            if (!mapping.layoutSelfCheck()) {
                Log.e(TAG, "HUD mapping layout self-check failed: " + mappingPath);
                mapping.close();
                mapping = null;
                return false;
            }
            lastTick = 0;
            invalidLogged = false;
            running = true;
            Thread worker = new Thread(this::loop, "Winfusion-Hud");
            worker.setDaemon(true);
            thread = worker;
            worker.start();
            Log.i(TAG, "HUD mapping ready: " + mappingPath);
            return true;
        }
    }

    /** 收尾：先停轮询线程，再关映射。 */
    public void detach() {
        Thread worker;
        synchronized (lock) {
            running = false;
            worker = thread;
            thread = null;
        }

        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
            boolean interrupted = false;
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted)
                Thread.currentThread().interrupt();
        }

        synchronized (lock) {
            if (mapping != null) {
                mapping.close();
                mapping = null;
            }
        }
        lastTick = 0;
        invalidLogged = false;
    }

    @Override
    public void close() {
        detach();
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    private void loop() {
        while (running) {
            WfHudShm target;
            synchronized (lock) {
                target = mapping;
            }
            if (target == null)
                break;

            try {
                WfHudShm.Hud hud = target.readHud();
                if (hud.valid && hud.tick != lastTick) {
                    if (lastTick == 0)
                        Log.i(TAG, "HUD first sample: fps=" + hud.fps
                                + " engine=" + WfHudShm.engineName(hud.engine)
                                + " pid=" + hud.pid + " tick=" + hud.tick);
                    lastTick = hud.tick;
                    dispatchHud(hud);
                } else if (!hud.valid && !invalidLogged && lastTick == 0) {
                    invalidLogged = true;
                    Log.i(TAG, "HUD block not valid yet (writer has not published)");
                }
            } catch (RuntimeException e) {
                Log.e(TAG, "HUD poll failed.", e);
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void dispatchHud(@NonNull WfHudShm.Hud hud) {
        try {
            callbackExecutor.execute(() -> {
                for (Listener listener : listeners)
                    listener.onHud(hud);
            });
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dispatch HUD sample.", e);
        }
    }
}
