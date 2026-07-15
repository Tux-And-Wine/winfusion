package com.winfusion.core.wayland;

import android.content.Context;
import android.hardware.HardwareBuffer;
import android.opengl.GLSurfaceView;
import android.util.AttributeSet;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.constraintlayout.widget.ConstraintSet;

public class WestonSurfaceView extends GLSurfaceView {

    private PixmanBufferRenderer pixmanRenderer;
    private volatile boolean surfaceReady = false;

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

    public boolean isSurfaceReady() {
        return surfaceReady;
    }

    public boolean cancelPixmanBufferUpdate() {
        return pixmanRenderer.cancelPixmanBufferUpdate();
    }

    public void releasePixmanRenderer() {
        pixmanRenderer.release();
        try {
            queueEvent(pixmanRenderer::releaseGlResources);
        } catch (RuntimeException ignored) {
        }
    }

    public void configureForRenderer(int rendererType, int width, int height,
                                     @NonNull Runnable configured) {
        post(() -> {
            if (rendererType == Constants.WESTON_RENDERER_PIXMAN) {
                onResume();
            } else {
                onPause();
                ConstraintLayout.LayoutParams params =
                        (ConstraintLayout.LayoutParams) getLayoutParams();
                params.width = 0;
                params.height = 0;
                params.startToStart = ConstraintSet.PARENT_ID;
                params.endToEnd = ConstraintSet.PARENT_ID;
                params.topToTop = ConstraintSet.PARENT_ID;
                params.bottomToBottom = ConstraintSet.PARENT_ID;
                params.horizontalBias = 0.5f;
                params.verticalBias = 0.5f;
                params.dimensionRatio = width + ":" + height;
                setLayoutParams(params);
                getHolder().setFixedSize(width, height);
            }
            configured.run();
        });
    }

    private void init() {
        pixmanRenderer = new PixmanBufferRenderer();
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
}
