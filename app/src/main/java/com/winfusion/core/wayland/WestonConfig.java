package com.winfusion.core.wayland;

import static com.winfusion.core.wayland.Constants.WESTON_RENDERER_GL;

import androidx.annotation.NonNull;

public class WestonConfig {

    private long jniHandle;

    public static final int DefaultRenderRefreshRate = 120;
    public static final int DefaultRendererType = WESTON_RENDERER_GL;
    public static final String DefaultXkbRule = "evdev";
    public static final String DefaultXkbModel = "pc105";
    public static final String DefaultXkbLayout = "us";

    /** 画面缩放：等比缩放进窗口，多余的方向留黑边。 */
    public static final int SCALING_FIT = 0;
    /** 画面缩放：拉伸铺满窗口，容器比例与屏幕不一致时会变形。 */
    public static final int SCALING_STRETCH = 1;
    /** 画面缩放：按容器分辨率的物理像素 1:1 摆放，不缩放，超出屏幕的部分被裁掉。 */
    public static final int SCALING_ORIGINAL = 2;

    protected int rendererType;
    protected int renderRefreshRate;
    protected int scalingMode = SCALING_FIT;
    protected String socketPath;
    protected String xkbConfigRootPath;
    protected String xdgRuntimePath;
    protected String xkbRule;
    protected String xkbModel;
    protected String xkbLayout;
    protected String cursorTheme;
    protected String cursorSize;
    /** 是否把合成器日志另存一份到 weston_logs.txt；默认与改造前一致（写）。 */
    protected boolean logFileEnabled = true;
    protected int screenWidth;
    protected int screenHeight;

    protected WestonConfig(long jniHandle) {
        this.jniHandle = jniHandle;
        setRendererType(DefaultRendererType);
        setRenderRefreshRate(DefaultRenderRefreshRate);
        setXkbRule(DefaultXkbRule);
        setXkbModel(DefaultXkbModel);
        setXkbLayout(DefaultXkbLayout);
    }

    protected void setJniHandle(long jniHandle) {
        this.jniHandle = jniHandle;
    }

    public void setRendererType(int rendererType) {
        this.rendererType = rendererType;
        nativeSetRendererType(jniHandle, rendererType);
    }

    public void setRenderRefreshRate(int renderRefreshRate) {
        this.renderRefreshRate = renderRefreshRate;
        nativeSetRendererRefreshRate(jniHandle, renderRefreshRate);
    }

    public void setSocketPath(@NonNull String socketPath) {
        this.socketPath = socketPath;
        nativeSetSocketPath(jniHandle, socketPath);
    }

    public void setXkbConfigRootPath(@NonNull String xkbConfigRootPath) {
        this.xkbConfigRootPath = xkbConfigRootPath;
        nativeSetXkbConfigRootPath(jniHandle, xkbConfigRootPath);
    }

    public void setXdgRuntimePath(@NonNull String xdgRuntimePath) {
        this.xdgRuntimePath = xdgRuntimePath;
        nativeSetXdgRuntimePath(jniHandle, xdgRuntimePath);
    }

    public void setXkbRule(@NonNull String xkbRule) {
        this.xkbRule = xkbRule;
        nativeSetXkbRule(jniHandle, xkbRule);
    }

    public void setXkbModel(@NonNull String xkbModel) {
        this.xkbModel = xkbModel;
        nativeSetXkbModel(jniHandle, xkbModel);
    }

    public void setXkbLayout(@NonNull String xkbLayout) {
        this.xkbLayout = xkbLayout;
        nativeSetXkbLayout(jniHandle, xkbLayout);
    }

    public void setScreenWidth(int width) {
        screenWidth = width;
        nativeSetScreenWidth(jniHandle, width);
    }

    /** 标准光标用的 Xcursor 主题名；null 表示不指定，按 default 来。 */
    public void setCursorTheme(String cursorTheme) {
        this.cursorTheme = cursorTheme;
        nativeSetCursorTheme(jniHandle, cursorTheme);
    }

    /** 标准光标的基准尺寸（像素，字符串原样交给 XCURSOR_SIZE）；null 表示不指定。 */
    public void setCursorSize(String cursorSize) {
        this.cursorSize = cursorSize;
        nativeSetCursorSize(jniHandle, cursorSize);
    }

    /**
     * 是否把合成器的日志另存一份到 {@code weston_logs.txt}。
     * <p>
     * 与容器日志共用设置页的「写入日志到文件」：关掉之后合成器只往 logcat 写，
     * 不再生成那个文件。默认开，与加上这个开关之前的行为一致。
     * </p>
     *
     * @param logFileEnabled 是否写文件
     */
    public void setLogFileEnabled(boolean logFileEnabled) {
        this.logFileEnabled = logFileEnabled;
        nativeSetLogFileEnabled(jniHandle, logFileEnabled);
    }

    public boolean isLogFileEnabled() {
        return logFileEnabled;
    }

    /**
     * 是否让容器与安卓共享文本剪贴板。
     *
     * <p>开着时合成器发布 zwlr_data_control_manager_v1，wine 会整体改走这条协议；
     * 关掉就不发布，wine 回到 wl_data_device，与没有这个功能时完全一致。
     * 必须在 {@code Weston.start()} 之前设好——发布哪些全局接口是建合成器时定的。</p>
     *
     * @param clipboardShareEnabled 是否共享
     */
    public void setClipboardShareEnabled(boolean clipboardShareEnabled) {
        nativeSetClipboardShareEnabled(jniHandle, clipboardShareEnabled);
    }

    public void setScreenHeight(int height) {
        screenHeight = height;
        nativeSetScreenHeight(jniHandle, height);
    }

    /**
     * 设定画面缩放方式。
     *
     * <p>只决定宿主侧画面 View 怎么摆（见 {@link WestonSurfaceView#configureForRenderer}），
     * 合成器本身始终按输出分辨率渲染，所以不需要同步到 native。</p>
     *
     * @param scalingMode {@link #SCALING_FIT} / {@link #SCALING_STRETCH} / {@link #SCALING_ORIGINAL}
     */
    public void setScalingMode(int scalingMode) {
        this.scalingMode = scalingMode;
    }

    public int getScalingMode() {
        return scalingMode;
    }

    public int getRendererType() {
        return rendererType;
    }

    public int getRenderRefreshRate() {
        return renderRefreshRate;
    }

    public int getScreenWidth() {
        return screenWidth;
    }

    public int getScreenHeight() {
        return screenHeight;
    }

    public String getSocketPath() {
        return socketPath;
    }

    public String getXkbConfigRootPath() {
        return xkbConfigRootPath;
    }

    public String getXdgRuntimePath() {
        return xdgRuntimePath;
    }

    public String getXkbRule() {
        return xkbRule;
    }

    public String getXkbModel() {
        return xkbModel;
    }

    public String getXkbLayout() {
        return xkbLayout;
    }

    public String getCursorTheme() {
        return cursorTheme;
    }

    public String getCursorSize() {
        return cursorSize;
    }

    private native void nativeSetRendererType(long handle, int rendererType);

    private native void nativeSetRendererRefreshRate(long handle, int renderRefreshRate);

    private native void nativeSetSocketPath(long handle, @NonNull String socketPath);

    private native void nativeSetXkbConfigRootPath(long handle, @NonNull String xkbConfigRootPath);

    private native void nativeSetXdgRuntimePath(long handle, @NonNull String xdgRuntimePath);

    private native void nativeSetXkbRule(long handle, @NonNull String xdgRule);

    private native void nativeSetXkbModel(long handle, @NonNull String xdgModel);

    private native void nativeSetXkbLayout(long handle, @NonNull String xdgLayout);

    private native void nativeSetScreenWidth(long handle, int width);

    private native void nativeSetScreenHeight(long handle, int height);

    private native void nativeSetCursorTheme(long handle, String theme);

    private native void nativeSetCursorSize(long handle, String size);

    private native void nativeSetLogFileEnabled(long handle, boolean enabled);

    private native void nativeSetClipboardShareEnabled(long handle, boolean enabled);
}
