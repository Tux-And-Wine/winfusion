package com.winfusion.core.wayland;

import android.hardware.HardwareBuffer;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.wayland.exception.WaylandException;
import com.winfusion.core.wayland.exception.WaylandRuntimeException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public class Weston {

    static {
        System.loadLibrary("winfusion");
    }

    private static final String TAG = "Weston";
    private static final long NullPtr = 0;
    private static final long SURFACE_RELEASE_TIMEOUT_MS = 2000;

    private final Object lifecycleLock = new Object();
    private final Object pixmanLock = new Object();
    private volatile long jniHandle;
    private Future<?> displayFuture;
    private volatile Thread displayThread;
    private boolean initialized;
    private long outputGeneration;
    private final WestonConfig westonConfig;
    private final WestonInput westonInput;
    private WestonCallback westonCallback;
    @Nullable
    private volatile TextInputListener textInputListener;
    @Nullable
    private volatile ClipboardListener clipboardListener;
    private WestonSurfaceView westonSurfaceView;
    private volatile boolean surfaceConfigured;
    private volatile boolean destroying;
    private boolean pixmanUpdatesEnabled = true;
    private boolean pixmanSurfaceAvailable;
    private CountDownLatch outputReleasedLatch;
    private long outputReleasedGeneration;

    /**
     * 容器里的文本输入状态，由合成器线程发出。
     *
     * <p>{@code focused} 是 Wayland 客户端把 zwp_text_input_v3 置成了 enable。注意 wine 的
     * 判据是「窗口拿到键盘焦点」，所以它只能说明这个窗口*能*收字，不能说明光标在输入框里。</p>
     *
     * <p>{@code width/height} 是客户端最后报上来的光标矩形（surface 自己的像素）。EDIT 这类
     * 控件拿到光标时 wine 会 ShowCaret / ImmSetCompositionWindow，把真实的光标位置发过来，
     * 所以 <b>非零矩形才是「光标进了输入框」</b>，也就是 {@link #hasCaret()}。</p>
     *
     * <p>实现方只做转发（切到主线程），不要在这里回碰合成器。</p>
     */
    public static final class TextInputState {

        private final boolean focused;
        private final int x;
        private final int y;
        private final int width;
        private final int height;

        public TextInputState(boolean focused, int x, int y, int width, int height) {
            this.focused = focused;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        public boolean isFocused() {
            return focused;
        }

        /** 光标矩形左上角，容器 surface 内的像素坐标。 */
        public int getX() {
            return x;
        }

        public int getY() {
            return y;
        }

        public int getWidth() {
            return width;
        }

        public int getHeight() {
            return height;
        }

        /**
         * 光标是不是真的落在一个可编辑位置里。
         *
         * <p>enable 时客户端会先发一个 0,0,0,0 占位，那不算光标；
         * 尺寸有一个不为 0 才算控件把 caret 立起来了。</p>
         */
        public boolean hasCaret() {
            return focused && (width > 0 || height > 0);
        }
    }

    public interface TextInputListener {

        void onTextInputState(@NonNull TextInputState state);
    }

    private final Runnable pixmanRenderDone = this::completePixmanRender;
    private final PixmanBufferRenderer.FrameReleaseCallback asyncRenderDone =
            this::completeHardwareBufferRender;

    private final class DisplayTask extends FutureTask<Void> {
        private DisplayTask(long handle) {
            super(() -> {
                initialize(handle);
                startDisplay(handle);
                return null;
            });
        }

        @Override
        public void run() {
            synchronized (lifecycleLock) {
                if (isCancelled())
                    return;
                displayThread = Thread.currentThread();
            }
            super.run();
        }

        @Override
        protected void done() {
            displayThread = null;
            if (isCancelled())
                return;

            WestonCallback callback;
            synchronized (lifecycleLock) {
                callback = westonCallback;
            }
            if (callback != null)
                callback.onDisplayTerminated();
        }
    }

    public Weston() throws WaylandException {
        jniHandle = create();

        this.westonConfig = new WestonConfig(jniHandle);
        this.westonInput = new WestonInput(jniHandle, lifecycleLock);

        if (jniHandle == NullPtr)
            throw new WaylandException("Failed to create jni handle.");
    }

    public void setWestonGLSurfaceView(@NonNull WestonSurfaceView westonSurfaceView) {
        synchronized (lifecycleLock) {
            this.westonSurfaceView = westonSurfaceView;
            surfaceConfigured = false;
            westonSurfaceView.getHolder().addCallback(surfaceHolderCallback);
        }
        westonSurfaceView.configureForRenderer(westonConfig.getRendererType(),
                westonConfig.getScalingMode(),
                westonConfig.getScreenWidth(), westonConfig.getScreenHeight(),
                westonConfig.getRenderRefreshRate(), () -> {
                    synchronized (lifecycleLock) {
                        surfaceConfigured = true;
                        if (!destroying && jniHandle != NullPtr && westonSurfaceView.isSurfaceReady())
                            enableSurface(westonSurfaceView.getHolder().getSurface());
                    }
                });
    }

    public void setCallback(@Nullable WestonCallback westonCallback) {
        synchronized (lifecycleLock) {
            this.westonCallback = westonCallback;
        }
    }

    /**
     * 注册文本输入状态监听。
     *
     * <p>与 {@link #setCallback} 分开：那个是显示循环的生命周期回调，这一个来自合成器
     * 线程上的输入法状态变化，两者时机完全不同。</p>
     *
     * <p>字段用 volatile 而不是 lifecycleLock：回调是在合成器线程上读的，
     * 不去抢生命周期锁，免得与正在等表面释放的那条路形成新的锁序。</p>
     */
    public void setTextInputListener(@Nullable TextInputListener listener) {
        textInputListener = listener;
    }

    @SuppressWarnings("unused")
    private void JNINotifyTextInputState(boolean focused, int x, int y, int width, int height) {
        TextInputListener listener = textInputListener;
        if (listener != null)
            listener.onTextInputState(new TextInputState(focused, x, y, width, height));
    }

    /** 容器里复制了文本，由合成器线程发出。实现方只做转发（切主线程再写系统剪贴板）。 */
    public interface ClipboardListener {

        /**
         * @param text UTF-8 解出来的文本，null 表示这次没内容可交
         */
        void onClipboardText(@Nullable String text);
    }

    public void setClipboardListener(@Nullable ClipboardListener listener) {
        clipboardListener = listener;
    }

    /**
     * 把安卓剪贴板的文本交给容器。
     *
     * <p>不直接调进合成器：native 侧会走 input ring buffer，由合成循环自己执行
     * （libwayland 不是线程安全的，主线程不能直接往它的对象上写）。</p>
     *
     * @param text 文本，null 或空串表示清空
     */
    public void setTextClipboard(@Nullable String text) {
        long handle;
        synchronized (lifecycleLock) {
            if (destroying || jniHandle == NullPtr)
                return;
            handle = jniHandle;
        }
        nativeSetClipboardText(handle,
                text == null || text.isEmpty() ? null : text.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unused")
    private void JNINotifyClipboardText(byte[] text) {
        ClipboardListener listener = clipboardListener;
        if (listener == null)
            return;
        listener.onClipboardText(text == null || text.length == 0 ? null
                : new String(text, StandardCharsets.UTF_8));
    }

    public void start(@NonNull ExecutorService executorService)
            throws WaylandException {

        DisplayTask displayTask;
        synchronized (lifecycleLock) {
            if (jniHandle == NullPtr)
                throw new WaylandRuntimeException("Weston handle has not been created or has been destroyed.");
            if (initialized)
                throw new WaylandRuntimeException("Weston has been initialized already.");

            long handle = jniHandle;
            initialized = true;
            displayTask = new DisplayTask(handle);
            displayFuture = displayTask;
        }

        try {
            executorService.execute(displayTask);
        } catch (RuntimeException e) {
            synchronized (lifecycleLock) {
                displayTask.cancel(false);
                if (displayFuture == displayTask)
                    displayFuture = null;
            }
            throw e;
        }
    }

    public void stop() {
        Future<?> future;
        long handle;

        while (true) {
            synchronized (lifecycleLock) {
                handle = jniHandle;
                future = displayFuture;
                if (handle == NullPtr || future == null)
                    return;
                if (future.isDone()) {
                    stopPixmanUpdates();
                    break;
                }

                Thread thread = displayThread;
                if (thread == null) {
                    if (future.cancel(false)) {
                        if (displayFuture == future)
                            displayFuture = null;
                        return;
                    }
                    continue;
                }
                if (thread == Thread.currentThread())
                    return;
            }

            while (!future.isDone()) {
                synchronized (lifecycleLock) {
                    if (jniHandle != handle)
                        return;
                    if (isDisplayRunning(handle)) {
                        stopPixmanUpdates();
                        stopDisplay(handle);
                        break;
                    }
                }
                Thread.yield();
            }
            break;
        }

        waitDisplayStop(future);
        synchronized (lifecycleLock) {
            if (displayFuture == future)
                displayFuture = null;
        }
    }

    public void destroy() {
        synchronized (lifecycleLock) {
            if (jniHandle == NullPtr || destroying)
                return;

            destroying = true;
            surfaceConfigured = false;
            // 监听者可能持有页面引用，先摘掉：合成器在下面才真正拆，中间还会发状态回调
            textInputListener = null;
            clipboardListener = null;
            if (westonSurfaceView != null)
                westonSurfaceView.getHolder().removeCallback(surfaceHolderCallback);
        }

        stop();

        synchronized (lifecycleLock) {
            if (jniHandle == NullPtr)
                return;

            if (westonSurfaceView != null) {
                Runnable completion = westonSurfaceView.releasePixmanRenderer();
                if (completion != null)
                    completion.run();
                try {
                    westonSurfaceView.onPause();
                } catch (RuntimeException ignored) {
                }
            }
            destroy(jniHandle);
            jniHandle = NullPtr;
            westonConfig.setJniHandle(NullPtr);
            westonInput.setJniHandle(NullPtr);
        }
    }

    public boolean isDisplayRunning() {
        synchronized (lifecycleLock) {
            return jniHandle != NullPtr && isDisplayRunning(jniHandle);
        }
    }

    public boolean isDestroyed() {
        return jniHandle == NullPtr;
    }

    @NonNull
    public WestonConfig getConfig() {
        return westonConfig;
    }

    @NonNull
    public WestonInput getInput() {
        return westonInput;
    }

    private final SurfaceHolder.Callback surfaceHolderCallback = new SurfaceHolder.Callback() {

        @Override
        public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
            synchronized (lifecycleLock) {
                if (surfaceConfigured && !destroying && jniHandle != NullPtr)
                    enableSurface(holder.getSurface());
            }
        }

        @Override
        public void surfaceCreated(@NonNull SurfaceHolder holder) {
            synchronized (lifecycleLock) {
                if (surfaceConfigured && !destroying && jniHandle != NullPtr)
                    enableSurface(holder.getSurface());
            }
        }

        @Override
        public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
            CountDownLatch released = null;

            synchronized (lifecycleLock) {
                if (!destroying && jniHandle != NullPtr) {
                    setPixmanSurfaceAvailable(false);
                    long generation = ++outputGeneration;
                    if (isDisplayRunning(jniHandle)) {
                        released = new CountDownLatch(1);
                        outputReleasedLatch = released;
                        outputReleasedGeneration = generation;
                    }
                    try {
                        disableOutput(jniHandle, generation);
                    } catch (RuntimeException e) {
                        /* The request never reached the compositor, so no
                         * reply is coming and there is nothing to wait for. */
                        if (outputReleasedLatch == released)
                            outputReleasedLatch = null;
                        throw e;
                    }
                }
            }

            /* We must not return while the compositor may still render into
             * this Surface, so wait for it to drop the output. Awaited
             * outside the lock, since the compositor takes it to reply. */
            if (released == null)
                return;
            try {
                if (!released.await(SURFACE_RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                    Log.w(TAG, "Timed out waiting for compositor to release the surface.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (lifecycleLock) {
                    if (outputReleasedLatch == released)
                        outputReleasedLatch = null;
                }
            }
        }
    };

    private void enableSurface(@NonNull Surface surface) {
        setPixmanSurfaceAvailable(false);
        enableOutput(jniHandle, surface, ++outputGeneration);
    }

    private void completePixmanRender() {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr)
                onPixmanRenderFinished(jniHandle);
        }
    }

    private void completeHardwareBufferRender(int bufferId, long frameId, int fenceFd) {
        synchronized (lifecycleLock) {
            if (jniHandle != NullPtr) {
                onHardwareBufferRenderFinished(
                        jniHandle, bufferId, frameId, fenceFd);
            } else if (fenceFd >= 0) {
                closeReleaseFence(fenceFd);
            }
        }
    }

    private void setPixmanSurfaceAvailable(boolean available) {
        boolean finish = false;
        Runnable asyncCompletion = null;
        synchronized (pixmanLock) {
            pixmanSurfaceAvailable = available;
            if (!available && westonSurfaceView != null) {
                finish = westonSurfaceView.cancelPixmanBufferUpdate();
                asyncCompletion = westonSurfaceView.cancelAsyncBufferUpdate();
            }
        }
        if (asyncCompletion != null)
            asyncCompletion.run();
        if (finish)
            completePixmanRender();
    }

    private void stopPixmanUpdates() {
        boolean finish = false;
        Runnable asyncCompletion = null;
        synchronized (pixmanLock) {
            pixmanUpdatesEnabled = false;
            pixmanSurfaceAvailable = false;
            if (westonSurfaceView != null) {
                finish = westonSurfaceView.cancelPixmanBufferUpdate();
                asyncCompletion = westonSurfaceView.cancelAsyncBufferUpdate();
            }
        }
        if (asyncCompletion != null)
            asyncCompletion.run();
        if (finish)
            completePixmanRender();
    }

    private void waitDisplayStop(@NonNull Future<?> future) {
        boolean interrupted = false;

        while (true) {
            try {
                future.get();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (CancellationException e) {
                break;
            } catch (ExecutionException e) {
                Log.d(TAG, "Display loop failed.", e);
                break;
            }
        }

        if (interrupted)
            Thread.currentThread().interrupt();
    }

    @SuppressWarnings("unused")
    private void JNINotifyHardwareBufferUpdate(@NonNull HardwareBuffer buffer, int width,
                                                int height) {
        boolean finish = false;
        RuntimeException runtimeException = null;
        Error error = null;

        synchronized (pixmanLock) {
            if (pixmanUpdatesEnabled && pixmanSurfaceAvailable && westonSurfaceView != null) {
                try {
                    westonSurfaceView.notifyHardwareBufferUpdate(buffer, width, height,
                            pixmanRenderDone);
                } catch (RuntimeException e) {
                    finish = true;
                    runtimeException = e;
                } catch (Error e) {
                    finish = true;
                    error = e;
                }
            } else {
                buffer.close();
                finish = true;
            }
        }

        if (finish)
            completePixmanRender();
        if (runtimeException != null)
            throw runtimeException;
        if (error != null)
            throw error;
    }

    @SuppressWarnings("unused")
    private void JNINotifyHardwareBufferUpdateAsync(
            @NonNull HardwareBuffer buffer, int width, int height,
            int bufferId, long frameId) {
        Runnable completion;

        synchronized (pixmanLock) {
            if (pixmanUpdatesEnabled && pixmanSurfaceAvailable &&
                    westonSurfaceView != null) {
                completion = westonSurfaceView.notifyHardwareBufferUpdateAsync(
                        buffer, width, height, bufferId, frameId,
                        asyncRenderDone);
            } else {
                buffer.close();
                completion = () -> completeHardwareBufferRender(
                        bufferId, frameId, -1);
            }
        }

        if (completion != null)
            completion.run();
    }

    @SuppressWarnings("unused")
    private void JNINotifyOutputState(long generation, boolean enabled,
                                      boolean directPresent) {
        synchronized (lifecycleLock) {
            if (!enabled && outputReleasedLatch != null &&
                    generation == outputReleasedGeneration) {
                outputReleasedLatch.countDown();
                outputReleasedLatch = null;
            }

            if (destroying || jniHandle == NullPtr || generation != outputGeneration)
                return;

            /* Direct present means Weston draws into the Surface itself, so
             * no buffers are handed to us and our renderer must stay off. */
            setPixmanSurfaceAvailable(enabled && !directPresent);
            if (westonSurfaceView != null)
                westonSurfaceView.updatePresentMode(generation, enabled, directPresent);
        }
    }

    private native long create();

    private native void initialize(long handle) throws WaylandException;

    private native void destroy(long handle);

    private native void startDisplay(long handle);

    private native void stopDisplay(long handle);

    private native boolean isDisplayRunning(long handle);

    private native void disableOutput(long handle, long generation);

    private native void enableOutput(long handle, @NonNull Surface surface, long generation);

    private native void onPixmanRenderFinished(long handle);

    private native void onHardwareBufferRenderFinished(
            long handle, int bufferId, long frameId, int fenceFd);

    private native void nativeSetClipboardText(long handle, @Nullable byte[] text);

    private static native void closeReleaseFence(int fenceFd);
}
