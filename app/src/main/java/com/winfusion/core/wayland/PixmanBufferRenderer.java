package com.winfusion.core.wayland;

import android.hardware.HardwareBuffer;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class PixmanBufferRenderer implements GLSurfaceView.Renderer {

    public interface FrameReleaseCallback {
        void release(int bufferId, long frameId, int fenceFd);
    }

    private static final String TAG = "PixmanBufferRenderer";

    static {
        System.loadLibrary("winfusion");
    }

    private static final class PendingFrame {
        private HardwareBuffer buffer;
        private final int width;
        private final int height;
        private final int bufferId;
        private final long frameId;
        private final Runnable legacyRelease;
        private final FrameReleaseCallback asyncRelease;

        private PendingFrame(HardwareBuffer buffer, int width, int height,
                             Runnable legacyRelease) {
            this.buffer = buffer;
            this.width = width;
            this.height = height;
            this.bufferId = 0;
            this.frameId = 0;
            this.legacyRelease = legacyRelease;
            this.asyncRelease = null;
        }

        private PendingFrame(HardwareBuffer buffer, int width, int height,
                             int bufferId, long frameId,
                             FrameReleaseCallback asyncRelease) {
            this.buffer = buffer;
            this.width = width;
            this.height = height;
            this.bufferId = bufferId;
            this.frameId = frameId;
            this.legacyRelease = null;
            this.asyncRelease = asyncRelease;
        }

        private boolean isAsync() {
            return asyncRelease != null;
        }

        private void closeBuffer() {
            if (buffer != null) {
                buffer.close();
                buffer = null;
            }
        }

        private Runnable closeWithoutSampling() {
            closeBuffer();
            if (isAsync())
                return () -> asyncRelease.release(bufferId, frameId, -1);
            return legacyRelease;
        }
    }

    private static final class CachedBuffer {
        private enum Mode { EGL_IMAGE, CPU_UPLOAD }

        private final HardwareBuffer buffer;
        private final int textureId;
        private final long image;
        private final Mode mode;
        private final int width;
        private final int height;

        private CachedBuffer(HardwareBuffer buffer, int textureId, long image,
                             Mode mode, int width, int height) {
            this.buffer = buffer;
            this.textureId = textureId;
            this.image = image;
            this.mode = mode;
            this.width = width;
            this.height = height;
        }
    }

    private final Runnable requestRender;
    private final Object resourceLock = new Object();
    private final Map<Integer, CachedBuffer> cachedBuffers = new HashMap<>();
    private final ArrayList<Long> staleImages = new ArrayList<>();

    private PendingFrame pendingFrame;
    private boolean released;
    private int legacyTextureId = -1;
    private int program;
    private int positionLocation = -1;
    private int texCoordLocation = -1;
    private int textureLocation = -1;
    private FloatBuffer vertexBuffer;
    private FloatBuffer texCoordBuffer;
    private int surfaceWidth;
    private int surfaceHeight;
    private int supersededFrames;
    private long mailboxLogSince;

    private static final String vertexShaderCode =
            "attribute vec4 aPosition;" +
                    "attribute vec2 aTexCoord;" +
                    "varying vec2 vTexCoord;" +
                    "void main() {" +
                    "  gl_Position = aPosition;" +
                    "  vTexCoord = aTexCoord;" +
                    "}";

    private static final String fragmentShaderCode =
            "precision mediump float;" +
                    "uniform sampler2D uTexture;" +
                    "varying vec2 vTexCoord;" +
                    "void main() {" +
                    "  vec4 color = texture2D(uTexture, vTexCoord);" +
                    "  gl_FragColor = vec4(color.rgb, 1.0);" +
                    "}";

    public PixmanBufferRenderer(@NonNull Runnable requestRender) {
        this.requestRender = requestRender;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        PendingFrame frame;

        synchronized (this) {
            frame = pendingFrame;
            pendingFrame = null;
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (frame != null) {
            if (frame.isAsync())
                drawAsyncFrame(frame);
            else
                drawLegacyFrame(frame);
        }

        logMailboxStats();
        synchronized (this) {
            if (pendingFrame != null && !released)
                requestRender.run();
        }
    }

    private void drawLegacyFrame(PendingFrame frame) {
        long image = 0;

        try {
            releaseStaleImages();
            if (frame.buffer != null && frame.width > 0 && frame.height > 0) {
                image = nativeBindHardwareBuffer(frame.buffer, legacyTextureId, true);
                if (image != 0 && drawLetterboxedQuad(
                        frame.width, frame.height, legacyTextureId))
                    GLES20.glFinish();
            }
        } finally {
            if (image != 0 && !nativeReleaseHardwareBufferImage(image))
                retainStaleImage(image);
            frame.closeBuffer();
            if (frame.legacyRelease != null)
                frame.legacyRelease.run();
        }
    }

    private void drawAsyncFrame(PendingFrame frame) {
        int fenceFd = -1;

        try {
            synchronized (resourceLock) {
                CachedBuffer cached = cachedBuffers.get(frame.bufferId);
                if (cached != null &&
                        (cached.width != frame.width ||
                         cached.height != frame.height)) {
                    nativeDiscardHardwareBufferImage(cached.image);
                    cached.buffer.close();
                    deleteTexture(cached.textureId);
                    cachedBuffers.remove(frame.bufferId);
                    cached = null;
                }
                if (cached == null && frame.buffer != null) {
                    int textureId = createTexture();
                    long image = nativeBindHardwareBuffer(
                            frame.buffer, textureId, true);

                    if (image != 0) {
                        CachedBuffer.Mode mode =
                                nativeHardwareBufferImageIsEglImage(image)
                                        ? CachedBuffer.Mode.EGL_IMAGE
                                        : CachedBuffer.Mode.CPU_UPLOAD;
                        cached = new CachedBuffer(frame.buffer, textureId, image,
                                mode, frame.width, frame.height);
                        cachedBuffers.put(frame.bufferId, cached);
                        frame.buffer = null;
                    } else {
                        deleteTexture(textureId);
                    }
                }

                if (cached != null) {
                    boolean ready = cached.width == frame.width &&
                            cached.height == frame.height;
                    if (ready && cached.mode == CachedBuffer.Mode.CPU_UPLOAD &&
                            frame.buffer != null) {
                        ready = nativeUpdateHardwareBuffer(
                                frame.buffer, cached.textureId);
                    }
                    frame.closeBuffer();
                    if (ready && drawLetterboxedQuad(frame.width, frame.height,
                                                     cached.textureId))
                        fenceFd = nativeCreateReleaseFence();
                }
            }
        } finally {
            frame.closeBuffer();
            frame.asyncRelease.release(frame.bufferId, frame.frameId, fenceFd);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        surfaceWidth = width;
        surfaceHeight = height;
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        synchronized (resourceLock) {
            discardCachedBuffers(false);
            discardStaleImages();
            legacyTextureId = createTexture();
            initShaders();
            initQuad();
            GLES20.glClearColor(0f, 0f, 0f, 1f);
        }
    }

    public synchronized boolean updateHardwareBuffer(
            @NonNull HardwareBuffer buffer, int width, int height,
            @NonNull Runnable renderDone) {
        if (pendingFrame != null || released)
            return false;

        pendingFrame = new PendingFrame(buffer, width, height, renderDone);
        return true;
    }

    @Nullable
    public Runnable updateHardwareBufferAsync(
            @NonNull HardwareBuffer buffer, int width, int height,
            int bufferId, long frameId,
            @NonNull FrameReleaseCallback releaseCallback) {
        PendingFrame oldFrame;

        synchronized (this) {
            PendingFrame newFrame = new PendingFrame(
                    buffer, width, height, bufferId, frameId, releaseCallback);
            if (released) {
                return newFrame.closeWithoutSampling();
            }
            if (pendingFrame != null && !pendingFrame.isAsync()) {
                return newFrame.closeWithoutSampling();
            }

            oldFrame = pendingFrame;
            pendingFrame = newFrame;
            if (oldFrame != null)
                supersededFrames++;
        }

        return oldFrame == null ? null : oldFrame.closeWithoutSampling();
    }

    public synchronized boolean cancelPixmanBufferUpdate() {
        if (pendingFrame == null || pendingFrame.isAsync())
            return false;

        pendingFrame.closeBuffer();
        pendingFrame = null;
        return true;
    }

    @Nullable
    public Runnable cancelAsyncBufferUpdate() {
        PendingFrame frame;

        synchronized (this) {
            if (pendingFrame == null || !pendingFrame.isAsync())
                return null;
            frame = pendingFrame;
            pendingFrame = null;
        }
        return frame.closeWithoutSampling();
    }

    @Nullable
    public Runnable cancelAsyncBufferUpdate(int bufferId, long frameId) {
        PendingFrame frame;

        synchronized (this) {
            if (pendingFrame == null || !pendingFrame.isAsync() ||
                    pendingFrame.bufferId != bufferId ||
                    pendingFrame.frameId != frameId)
                return null;
            frame = pendingFrame;
            pendingFrame = null;
        }
        return frame.closeWithoutSampling();
    }

    private int createTexture() {
        int[] textureIds = new int[1];
        GLES20.glGenTextures(1, textureIds, 0);
        int textureId = textureIds[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return textureId;
    }

    private void deleteTexture(int textureId) {
        if (textureId <= 0)
            return;
        int[] textureIds = { textureId };
        GLES20.glDeleteTextures(1, textureIds, 0);
    }

    private void initShaders() {
        int vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexShaderCode);
        int fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER,
                                        fragmentShaderCode);

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertexShader);
        GLES20.glAttachShader(program, fragmentShader);
        GLES20.glLinkProgram(program);
        positionLocation = GLES20.glGetAttribLocation(program, "aPosition");
        texCoordLocation = GLES20.glGetAttribLocation(program, "aTexCoord");
        textureLocation = GLES20.glGetUniformLocation(program, "uTexture");
        GLES20.glDeleteShader(vertexShader);
        GLES20.glDeleteShader(fragmentShader);
    }

    private int loadShader(int type, String code) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, code);
        GLES20.glCompileShader(shader);
        return shader;
    }

    private void initQuad() {
        vertexBuffer = ByteBuffer.allocateDirect(8 * Float.BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        texCoordBuffer = ByteBuffer.allocateDirect(8 * Float.BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        texCoordBuffer.put(0, 0.0f);
        texCoordBuffer.put(1, 1.0f);
        texCoordBuffer.put(2, 0.0f);
        texCoordBuffer.put(3, 0.0f);
        texCoordBuffer.put(4, 1.0f);
        texCoordBuffer.put(5, 1.0f);
        texCoordBuffer.put(6, 1.0f);
        texCoordBuffer.put(7, 0.0f);
    }

    private boolean drawLetterboxedQuad(int contentWidth, int contentHeight,
                                        int textureId) {
        if (surfaceWidth <= 0 || surfaceHeight <= 0 ||
            contentWidth <= 0 || contentHeight <= 0)
            return false;

        float contentAspect = (float) contentWidth / contentHeight;
        float screenAspect = (float) surfaceWidth / surfaceHeight;
        float scaledWidth;
        float scaledHeight;
        if (contentAspect > screenAspect) {
            scaledWidth = surfaceWidth;
            scaledHeight = surfaceWidth / contentAspect;
        } else {
            scaledHeight = surfaceHeight;
            scaledWidth = surfaceHeight * contentAspect;
        }

        float left = (surfaceWidth - scaledWidth) / 2f;
        float right = left + scaledWidth;
        float bottom = (surfaceHeight - scaledHeight) / 2f;
        float top = bottom + scaledHeight;
        float leftNdc = left / surfaceWidth * 2f - 1f;
        float rightNdc = right / surfaceWidth * 2f - 1f;
        float topNdc = 1f - top / surfaceHeight * 2f;
        float bottomNdc = 1f - bottom / surfaceHeight * 2f;

        vertexBuffer.put(0, leftNdc);
        vertexBuffer.put(1, topNdc);
        vertexBuffer.put(2, leftNdc);
        vertexBuffer.put(3, bottomNdc);
        vertexBuffer.put(4, rightNdc);
        vertexBuffer.put(5, topNdc);
        vertexBuffer.put(6, rightNdc);
        vertexBuffer.put(7, bottomNdc);
        vertexBuffer.position(0);
        texCoordBuffer.position(0);

        GLES20.glUseProgram(program);
        GLES20.glEnableVertexAttribArray(positionLocation);
        GLES20.glVertexAttribPointer(positionLocation, 2, GLES20.GL_FLOAT,
                false, 0, vertexBuffer);
        GLES20.glEnableVertexAttribArray(texCoordLocation);
        GLES20.glVertexAttribPointer(texCoordLocation, 2, GLES20.GL_FLOAT,
                false, 0, texCoordBuffer);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1i(textureLocation, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(positionLocation);
        GLES20.glDisableVertexAttribArray(texCoordLocation);
        return true;
    }

    private synchronized void retainStaleImage(long image) {
        if (released)
            nativeDiscardHardwareBufferImage(image);
        else
            staleImages.add(image);
    }

    private synchronized void releaseStaleImages() {
        for (int i = staleImages.size() - 1; i >= 0; i--) {
            if (nativeReleaseHardwareBufferImage(staleImages.get(i)))
                staleImages.remove(i);
        }
    }

    private synchronized void discardStaleImages() {
        for (long image : staleImages)
            nativeDiscardHardwareBufferImage(image);
        staleImages.clear();
    }

    private void discardCachedBuffers(boolean deleteTextures) {
        for (CachedBuffer cached : cachedBuffers.values()) {
            nativeDiscardHardwareBufferImage(cached.image);
            cached.buffer.close();
            if (deleteTextures)
                deleteTexture(cached.textureId);
        }
        cachedBuffers.clear();
    }

    private void logMailboxStats() {
        int superseded;
        long now = SystemClock.elapsedRealtime();

        synchronized (this) {
            if (mailboxLogSince == 0)
                mailboxLogSince = now;
            if (now - mailboxLogSince < 1000)
                return;
            superseded = supersededFrames;
            supersededFrames = 0;
            mailboxLogSince = now;
        }
        if (superseded > 0)
            Log.d(TAG, "AHB mailbox superseded " + superseded + " pending frame(s).");
    }

    @Nullable
    public Runnable release() {
        PendingFrame frame;

        synchronized (this) {
            released = true;
            frame = pendingFrame;
            pendingFrame = null;
        }
        return frame == null ? null : frame.closeWithoutSampling();
    }

    public void releaseGlResources() {
        synchronized (resourceLock) {
            discardCachedBuffers(true);
            discardStaleImages();
            deleteTexture(legacyTextureId);
            legacyTextureId = -1;
            if (program != 0) {
                GLES20.glDeleteProgram(program);
                program = 0;
            }
            positionLocation = -1;
            texCoordLocation = -1;
            textureLocation = -1;
        }
    }

    public void invalidateHardwareBufferCache() {
        synchronized (resourceLock) {
            discardCachedBuffers(true);
        }
    }

    private static native long nativeBindHardwareBuffer(
            @NonNull HardwareBuffer buffer, int textureId, boolean allowUpload);

    private static native boolean nativeReleaseHardwareBufferImage(long image);

    private static native boolean nativeHardwareBufferImageIsEglImage(long image);

    private static native boolean nativeUpdateHardwareBuffer(
            @NonNull HardwareBuffer buffer, int textureId);

    private static native void nativeDiscardHardwareBufferImage(long image);

    private static native int nativeCreateReleaseFence();
}
