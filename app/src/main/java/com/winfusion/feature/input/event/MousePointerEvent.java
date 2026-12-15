package com.winfusion.feature.input.event;

import androidx.annotation.NonNull;

/**
 * 鼠标指针输入事件。
 *
 * <p>{@link Type#Relative} 的 x / y 是安卓这一层屏幕（覆盖层）上的像素位移，
 * 是否按画面尺寸换算成容器输出位移由通用设置里的「触摸板按屏幕像素移动」决定；
 * {@link Type#Absolute} 的 x / y 是容器输出坐标。</p>
 */
public class MousePointerEvent extends AbstractInputEvent {

    public enum Type {
        Relative,
        Absolute
    }

    private final Type type;
    private final float x;
    private final float y;

    public MousePointerEvent(@NonNull Type type, float x, float y) {
        this.type = type;
        this.x = x;
        this.y = y;
    }

    @NonNull
    public Type getType() {
        return type;
    }

    public float getX() {
        return x;
    }

    public float getY() {
        return y;
    }

    @NonNull
    @Override
    public String toString() {
        return "[MousePointerEvent] type:" + type.name() + " x:" + x + " y:" + y;
    }
}
