package com.winfusion.core.wayland;

import android.hardware.HardwareBuffer;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class PixmanBufferRenderer implements GLSurfaceView.Renderer {

    static {
        System.loadLibrary("winfusion");
    }

    private HardwareBuffer hardwareBuffer;
    private int pixmanWidth;
    private int pixmanHeight;
    private int textureId = -1;
    private int program;
    private FloatBuffer vertexBuffer;
    private FloatBuffer texCoordBuffer;
    private Runnable pixmanRenderDone;
    private final ArrayList<Long> staleImages = new ArrayList<>();
    private boolean released;

    private int surfaceWidth;
    private int surfaceHeight;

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

//    long lastTime;

    @Override
    public void onDrawFrame(GL10 gl) {
        HardwareBuffer buffer;
        Runnable renderDone;
        int width;
        int height;
        long image = 0;

        synchronized (this) {
            buffer = hardwareBuffer;
            width = pixmanWidth;
            height = pixmanHeight;
            renderDone = pixmanRenderDone;
            hardwareBuffer = null;
            pixmanWidth = 0;
            pixmanHeight = 0;
            pixmanRenderDone = null;
        }

        try {
            releaseStaleImages();
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            if (buffer != null && width > 0 && height > 0) {
                image = nativeBindHardwareBuffer(buffer, textureId);
                if (image != 0)
                    drawLetterboxedQuad(width, height);
            }
        } finally {
            try {
                if (image != 0)
                    GLES20.glFinish();
            } finally {
                if (image != 0 && !nativeReleaseHardwareBufferImage(image))
                    retainStaleImage(image);
                if (buffer != null)
                    buffer.close();
                if (renderDone != null)
                    renderDone.run();
            }
        }
    }

//        long currentTime = System.currentTimeMillis();
//        Log.e("test", "time: " + (currentTime - lastTime) / 1000f + "s");
//        lastTime = currentTime;

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        surfaceWidth = width;
        surfaceHeight = height;
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        releaseStaleImages();
        textureId = createTexture();
        initShaders();
        initQuad();
        GLES20.glClearColor(0f, 0f, 0f, 1f);
    }

    public synchronized boolean updateHardwareBuffer(@NonNull HardwareBuffer buffer, int width,
                                                      int height,
                                                      @NonNull Runnable pixmanRenderDone) {
        if (this.pixmanRenderDone != null)
            return false;

        hardwareBuffer = buffer;
        pixmanWidth = width;
        pixmanHeight = height;
        this.pixmanRenderDone = pixmanRenderDone;
        return true;
    }

    public synchronized boolean cancelPixmanBufferUpdate() {
        boolean pending = pixmanRenderDone != null;
        if (hardwareBuffer != null)
            hardwareBuffer.close();
        hardwareBuffer = null;
        pixmanWidth = 0;
        pixmanHeight = 0;
        pixmanRenderDone = null;
        return pending;
    }

    private int createTexture() {
        int[] textureIds = new int[1];
        GLES20.glGenTextures(1, textureIds, 0);
        int textureId = textureIds[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return textureId;
    }

    private void initShaders() {
        int vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexShaderCode);
        int fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderCode);

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertexShader);
        GLES20.glAttachShader(program, fragmentShader);
        GLES20.glLinkProgram(program);
    }

    private int loadShader(int type, String code) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, code);
        GLES20.glCompileShader(shader);
        return shader;
    }

    private void initQuad() {
        float[] vertices = {
                -1.0f, 1.0f,    // left-top
                -1.0f, -1.0f,   // left-bottom
                1.0f, 1.0f,     // right-top
                1.0f, -1.0f     // right-bottom
        };

        float[] texCoords = {
                0.0f, 1.0f,  // left-top
                0.0f, 0.0f,  // left-bottom
                1.0f, 1.0f,  // right-top
                1.0f, 0.0f   // right-bottom
        };

        vertexBuffer = ByteBuffer.allocateDirect(vertices.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        vertexBuffer.put(vertices).position(0);

        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        texCoordBuffer.put(texCoords).position(0);
    }

    private void drawFullScreenQuad() {
        GLES20.glUseProgram(program);

        int aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        int aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord");
        int uTexture = GLES20.glGetUniformLocation(program, "uTexture");

        GLES20.glEnableVertexAttribArray(aPosition);
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer);

        GLES20.glEnableVertexAttribArray(aTexCoord);
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1i(uTexture, 0);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glDisableVertexAttribArray(aPosition);
        GLES20.glDisableVertexAttribArray(aTexCoord);
    }

    private void drawLetterboxedQuad(int contentWidth, int contentHeight) {
        if (surfaceWidth <= 0 || surfaceHeight <= 0)
            return;

        float contentAspect = (float) contentWidth / contentHeight;
        float screenAspect = (float) surfaceWidth / surfaceHeight;

        float scaledWidth, scaledHeight;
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

        // 屏幕坐标转NDC: Y轴翻转 (屏幕y向下, NDC y向上)
        float leftNdc = (left / surfaceWidth) * 2f - 1f;
        float rightNdc = (right / surfaceWidth) * 2f - 1f;
        float topNdc = 1f - (top / surfaceHeight) * 2f;
        float bottomNdc = 1f - (bottom / surfaceHeight) * 2f;

        float[] vertices = {
                leftNdc, topNdc,      // left-top
                leftNdc, bottomNdc,   // left-bottom
                rightNdc, topNdc,     // right-top
                rightNdc, bottomNdc   // right-bottom
        };

        FloatBuffer letterboxVertexBuffer = ByteBuffer.allocateDirect(vertices.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        letterboxVertexBuffer.put(vertices).position(0);

        GLES20.glUseProgram(program);

        int aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        int aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord");
        int uTexture = GLES20.glGetUniformLocation(program, "uTexture");

        GLES20.glEnableVertexAttribArray(aPosition);
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, letterboxVertexBuffer);

        GLES20.glEnableVertexAttribArray(aTexCoord);
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        GLES20.glUniform1i(uTexture, 0);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glDisableVertexAttribArray(aPosition);
        GLES20.glDisableVertexAttribArray(aTexCoord);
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

    public synchronized void release() {
        released = true;
        for (long image : staleImages)
            nativeDiscardHardwareBufferImage(image);
        staleImages.clear();
    }

    public void releaseGlResources() {
        releaseStaleImages();
        if (textureId > 0) {
            int[] textureIds = { textureId };
            GLES20.glDeleteTextures(1, textureIds, 0);
            textureId = -1;
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program);
            program = 0;
        }
    }

    private static native long nativeBindHardwareBuffer(@NonNull HardwareBuffer buffer,
                                                         int textureId);

    private static native boolean nativeReleaseHardwareBufferImage(long image);

    private static native void nativeDiscardHardwareBufferImage(long image);
}
