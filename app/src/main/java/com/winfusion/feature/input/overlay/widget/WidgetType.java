package com.winfusion.feature.input.overlay.widget;

public enum WidgetType {
    /** 单个按钮：只绑一个输入。 */
    Button,
    /** 组合键：按下时同时触发多个输入，最多 {@link ButtonWidget#MaxBindingCount} 个。 */
    Combo,
    DPad,
    ThumbStick
}
