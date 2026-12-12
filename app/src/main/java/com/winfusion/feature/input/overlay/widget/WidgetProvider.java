package com.winfusion.feature.input.overlay.widget;

import android.graphics.Paint;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.overlay.WidgetStateProvider;

/**
 * 控件提供器接口，用于提供全局状态和控件参数等信息。
 */
public interface WidgetProvider extends WidgetStateProvider {

    /**
     * 全局状态枚举。
     */
    enum Status {
        Edit,
        Control,
        Preview
    }

    /**
     * 获取基准宽度。
     *
     * @return 基准宽度
     */
    int getBaseWidth();

    /**
     * 获取基准高度。
     *
     * @return 基准高度
     */
    int getBaseHeight();

    /**
     * 获取基准大小。
     *
     * @return 基准大小
     */
    int getBaseSize();

    /**
     * 整套方案的总透明度，控件的实际透明度 = 自己的透明度 × 它。
     *
     * @return 0~1
     */
    float getGlobalOpacity();

    /**
     * 获取编辑网格的像素间距。
     *
     * @return 网格间距（像素）
     */
    int getGridSizePx();

    /**
     * 判断吸附是否启用。
     *
     * @return 启用则返回 true
     */
    boolean isSnapEnabled();

    /**
     * 获取当前状态。
     *
     * @return 状态
     */
    @NonNull
    Status getStatus();

    /**
     * 获取边框画笔。
     *
     * @return 画笔对象
     */
    @NonNull
    Paint getBoundsPaint();

    /**
     * 获取当前输入接口。
     *
     * @return 输入接口对象
     */
    @NonNull
    InputInterface getInputInterface();

    /**
     * 设定控件发生了变更。
     */
    void setWidgetChanged();

    /**
     * 写一行诊断日志。
     *
     * <p>实现方要把内容送到**用户能看到的地方**（覆盖层所在容器的日志缓冲器 / 日志弹窗），而不只是
     * logcat：不少设备会把 DEBUG 级别的 logcat 输出整个丢掉，"查日志"时一条都看不到。
     *
     * @param message 日志内容
     */
    void log(@NonNull String message);
}
