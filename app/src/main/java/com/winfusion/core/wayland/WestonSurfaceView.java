package com.winfusion.core.wayland;

import android.app.Activity;
import android.content.Context;
import android.hardware.HardwareBuffer;
import android.opengl.GLSurfaceView;
import android.util.AttributeSet;
import android.util.Log;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.constraintlayout.widget.ConstraintSet;

import com.winfusion.utils.UiUtils;

public class WestonSurfaceView extends GLSurfaceView {

    private static final String TAG = "WestonSurfaceView";

    private PixmanBufferRenderer pixmanRenderer;
    private volatile boolean surfaceReady = false;
    private int rendererType;
    private Boolean renderingStarted;
    private long presentGeneration = -1;
    /**
     * 指针捕获状态变化的接收方（见 {@link #setPointerCaptureListener}）。
     */
    private java.util.function.Consumer<Boolean> pointerCaptureListener;

    public WestonSurfaceView(Context context) {
        super(context);
        init();
    }

    public WestonSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public void notifyHardwareBufferUpdate(@NonNull HardwareBuffer buffer, int width, int height,
                                           @NonNull Runnable pixmanRenderDone) {

        if (!pixmanRenderer.updateHardwareBuffer(buffer, width, height, pixmanRenderDone)) {
            buffer.close();
            throw new IllegalStateException("A Pixman frame is pending already.");
        }
        try {
            requestRender();
        } catch (RuntimeException | Error e) {
            if (pixmanRenderer.cancelPixmanBufferUpdate())
                throw e;
        }
    }

    @Nullable
    public Runnable notifyHardwareBufferUpdateAsync(
            @NonNull HardwareBuffer buffer, int width, int height,
            int bufferId, long frameId,
            @NonNull PixmanBufferRenderer.FrameReleaseCallback releaseCallback) {
        Runnable completion = pixmanRenderer.updateHardwareBufferAsync(
                buffer, width, height, bufferId, frameId, releaseCallback);

        try {
            requestRender();
        } catch (RuntimeException | Error e) {
            Runnable canceled = pixmanRenderer.cancelAsyncBufferUpdate(
                    bufferId, frameId);
            if (completion == null)
                completion = canceled;
            else if (canceled != null) {
                Runnable superseded = completion;
                completion = () -> {
                    superseded.run();
                    canceled.run();
                };
            }
            Log.e(TAG, "Failed to request an asynchronous buffer render.", e);
        }
        return completion;
    }

    public boolean isSurfaceReady() {
        return surfaceReady;
    }

    public boolean cancelPixmanBufferUpdate() {
        return pixmanRenderer.cancelPixmanBufferUpdate();
    }

    @Nullable
    public Runnable cancelAsyncBufferUpdate() {
        return pixmanRenderer.cancelAsyncBufferUpdate();
    }

    @Nullable
    public Runnable releasePixmanRenderer() {
        Runnable completion = pixmanRenderer.release();
        try {
            queueEvent(pixmanRenderer::releaseGlResources);
        } catch (RuntimeException ignored) {
        }
        return completion;
    }

    public void configureForRenderer(int rendererType, int scalingMode,
                                     int width, int height, int refreshRate,
                                     @NonNull Runnable configured) {
        post(() -> {
            requestRefreshRate(refreshRate);

            ConstraintLayout.LayoutParams params =
                    (ConstraintLayout.LayoutParams) getLayoutParams();
            params.startToStart = ConstraintSet.PARENT_ID;
            params.endToEnd = ConstraintSet.PARENT_ID;
            params.topToTop = ConstraintSet.PARENT_ID;
            params.bottomToBottom = ConstraintSet.PARENT_ID;
            params.horizontalBias = 0.5f;
            params.verticalBias = 0.5f;

            if (scalingMode == WestonConfig.SCALING_STRETCH) {
                /* 拉伸：四边贴住窗口、去掉宽高比约束。容器比例和屏幕不一致时画面会变形，
                 * 这是这一档的定义，不是错误。 */
                params.width = 0;
                params.height = 0;
                params.dimensionRatio = null;
            } else if (scalingMode == WestonConfig.SCALING_ORIGINAL) {
                /* 原始：按容器分辨率的物理像素 1:1 摆，不缩放；比屏幕大的部分被裁掉。 */
                params.width = width;
                params.height = height;
                params.dimensionRatio = null;
            } else {
                /* 适应（默认）：等比缩放到窗口内并居中，多出来的方向留黑边。 */
                params.width = 0;
                params.height = 0;
                params.dimensionRatio = width + ":" + height;
            }
            setLayoutParams(params);
            getHolder().setFixedSize(width, height);

            /*
             * Stay paused so no EGL connection is made to this Surface:
             * Weston prefers to render into it directly and would fail to
             * create its window surface if we got there first. The renderer
             * is only started if the compositor reports it fell back to
             * presenting through an AHardwareBuffer.
             */
            this.rendererType = rendererType;
            onPause();
            configured.run();
        });
    }

    /**
     * Called once the compositor knows how it presents. Direct present means
     * Weston renders into this Surface itself and nothing may be composited
     * here; otherwise frames arrive as AHardwareBuffers and need our renderer.
     */
    public void updatePresentMode(long generation, boolean outputEnabled,
                                  boolean directPresent) {
        post(() -> {
            boolean generationChanged = presentGeneration != generation;
            presentGeneration = generation;
            if (generationChanged) {
                try {
                    queueEvent(pixmanRenderer::invalidateHardwareBufferCache);
                } catch (RuntimeException ignored) {
                }
            }

            boolean needsRenderer = outputEnabled && !directPresent &&
                    (rendererType == Constants.WESTON_RENDERER_PIXMAN ||
                            rendererType == Constants.WESTON_RENDERER_GL);

            if (renderingStarted != null && renderingStarted == needsRenderer)
                return;
            renderingStarted = needsRenderer;

            if (needsRenderer) {
                onResume();
            } else {
                if (!generationChanged) {
                    try {
                        queueEvent(pixmanRenderer::invalidateHardwareBufferCache);
                    } catch (RuntimeException ignored) {
                    }
                }
                onPause();
            }
        });
    }

    /**
     * 让宿主窗口切到不低于容器刷新率的显示模式。
     *
     * <p>直接呈现路径下合成器的节拍完全由 eglSwapBuffers() 的 vsync 决定，
     * 窗口停在 60 Hz 就意味着容器无论配置多高都只能跑到 60 fps。
     *
     * <p>容器配置可能高于这块屏的能力（自定义值、或者换了设备），先钳到物理
     * 上限再申请：申请一个做不到的模式只会一直失败。
     */
    private void requestRefreshRate(int refreshRate) {
        /* 0 是「自动」，按这块屏的上限解析；正数超过面板能力的也在这里钳回来。 */
        int resolved = UiUtils.resolveRefreshRate(getContext(), refreshRate);
        if (resolved != refreshRate) {
            if (refreshRate > 0) {
                Log.w(TAG, "Refresh rate " + refreshRate + " Hz is above this display, using " +
                        resolved + " Hz instead.");
            } else {
                Log.i(TAG, "Refresh rate is automatic, using " + resolved + " Hz.");
            }
            refreshRate = resolved;
        }

        Activity activity = UiUtils.findActivity(getContext());
        if (activity == null) {
            Log.w(TAG, "No host activity, cannot raise the display refresh rate.");
            return;
        }

        float applied = UiUtils.setWindowRefreshRate(activity, refreshRate);
        if (applied > 0f && applied + 0.5f < refreshRate) {
            Log.w(TAG, "Display tops out at " + applied + " Hz, below the requested " +
                    refreshRate + " Hz.");
        } else {
            Log.d(TAG, "Requested display mode at " + applied + " Hz for " +
                    refreshRate + " Hz output.");
        }
    }

    private void init() {
        pixmanRenderer = new PixmanBufferRenderer(this::requestRender);
        setEGLContextClientVersion(2);
        setRenderer(pixmanRenderer);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
        super.onPause();
        getHolder().addCallback(new SurfaceHolder.Callback() {

            @Override
            public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {

            }

            @Override
            public void surfaceCreated(@NonNull SurfaceHolder holder) {
                surfaceReady = true;
            }

            @Override
            public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
                surfaceReady = false;
            }
        });
    }

    /**
     * 指针捕获状态变化时回调（参数＝现在有没有拿着捕获）。
     *
     * <p>捕获是本窗口向系统要来的（{@code View#requestPointerCapture()}）：拿着的时候系统
     * 不再画它自己的鼠标指针，并且所有鼠标事件都只给本窗口——屏幕底部那条系统手势区
     * （主屏 / 最近任务）也拿不到，容器里的指针因此不会再在那里卡住。
     *
     * <p>这个回调是**权威**的：窗口失焦、容器退出时系统会把捕获收走并回调 false，外面据此
     * 复位状态、下次鼠标一动重新请求。所以这里只管把状态报出去，不自己猜。
     */
    public void setPointerCaptureListener(@Nullable java.util.function.Consumer<Boolean> listener) {
        pointerCaptureListener = listener;
    }

    @Override
    public void onPointerCaptureChange(boolean hasCapture) {
        super.onPointerCaptureChange(hasCapture);

        java.util.function.Consumer<Boolean> listener = pointerCaptureListener;
        if (listener != null)
            listener.accept(hasCapture);
    }
}
