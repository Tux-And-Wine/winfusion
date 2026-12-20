package com.winfusion.feature.input.overlay.widget;

import androidx.annotation.NonNull;

/**
 * 组合键控件。
 *
 * <p>外观、按下/抬起与开关式行为和 {@link ButtonWidget} 完全一致，区别只在绑定数量：
 * 按下时同时触发最多 {@link ButtonWidget#MaxBindingCount} 个输入（例如一个键发
 * {@code Shift} + {@code W}）。</p>
 *
 * <p>单独成一个类型是为了把「一个按钮」和「一次按下一串键」分开：按钮就只有一个绑定，
 * 组合键才一次摆多个槽位，编辑界面上不会再有"按钮为什么有四个绑定"这种歧义。</p>
 */
public class ComboWidget extends ButtonWidget {

    /**
     * @param widgetProvider 控件提供器
     * @param config         组合键配置（也接受 {@link ButtonWidget.Config}：
     *                       从按钮切换类型时构造的就是父类型，字段完全一致）
     */
    public ComboWidget(@NonNull WidgetProvider widgetProvider,
                       @NonNull ButtonWidget.Config config) {
        super(widgetProvider, config);
    }

    @Override
    public int getBindingCount() {
        return MaxBindingCount;
    }

    /**
     * 默认文字：把各槽位的键位按按下顺序拼起来（修饰键在前），如 {@code LCtrl+A}。
     *
     * <p>只取第一个槽位的话，绑了 A + Ctrl 的控件看着像普通 A 键。</p>
     */
    @NonNull
    @Override
    protected String getDefaultText() {
        StringBuilder text = new StringBuilder();
        for (int index : getOrderedBindingIndices()) {
            if (text.length() > 0)
                text.append('+');
            text.append(config.bindings[index].getItem().getSymbol());
        }
        return text.toString();
    }

    public static class Config extends ButtonWidget.Config {

        @NonNull
        @Override
        protected ButtonWidget.Config createConfig() {
            return new Config();
        }
    }
}
