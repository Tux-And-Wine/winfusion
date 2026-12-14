package com.winfusion.feature.input.overlay.bind;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.ControllerState;
import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.event.MouseButtonEvent;
import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.MouseScrollEvent;
import com.winfusion.feature.input.key.StandardAction;
import com.winfusion.feature.input.key.StandardButton;
import com.winfusion.feature.input.key.StandardKey;

public class BindingHandler {

    private static final int MinMouseMoveInterval = 20; // ms
    private static final int MaxMouseMoverInterval = 60; // ms
    private static final int MouseMoveStep = 1; // px

    private final InputInterface inputInterface;
    private Handler mainLoopHandler;
    private Binding binding;
    private Runnable task;

    public BindingHandler(@NonNull InputInterface inputInterface) {
        this.inputInterface = inputInterface;
    }

    public boolean isRunning() {
        return binding != null;
    }

    public void start(@NonNull Binding binding) {
        // 重复 start 先补一次 stop，不再抛异常：这个调用在 dispatchTouchEvent
        // 的循环里，异常逃出去会把同一次事件里其它手指的处理全部带走，漏掉的
        // 抬起反而制造卡键——比它想防的问题更严重。
        if (isRunning())
            stop();

        this.binding = binding;
        handleBinding(true);
    }

    public void stop() {
        if (binding == null)
            return;

        handleBinding(false);
        binding = null;
    }

    private void handleBinding(boolean start) {
        switch (binding.getType()) {
            case Keyboard -> handleKeyboardBinding(start);
            case MouseButton -> handleMouseButtonBinding(start);
            case MouseAction -> handleMouseActionBinding(start);
            case ControllerButton -> handleControllerButtonBinding(start);
            case ControllerAction -> handleControllerActionBinding(start);
        }
    }

    private void handleKeyboardBinding(boolean start) {
        StandardKey key = (StandardKey) binding.getItem();
        inputInterface.onKeyboardEvent(new KeyboardEvent(start ? KeyState.Pressed :
                KeyState.Released, key));
    }

    private void handleMouseButtonBinding(boolean start) {
        StandardButton button = (StandardButton) binding.getItem();
        inputInterface.onMouseButtonEvent(new MouseButtonEvent(start ? KeyState.Pressed :
                KeyState.Released, button));
    }

    private void handleMouseActionBinding(boolean start) {
        StandardAction action = (StandardAction) binding.getItem();

        /* 滚轮是一次性动作：按下发一格，抬起什么都不做。它不属于下面那条"按住持续移动"
         * 的分支，漏在这里会掉进末尾的 else 抛异常 —— 而这条链在 dispatchTouchEvent 里，
         * 异常逃出去就是闪退。方向与触摸板一致：正值向下滚，负值向上滚。 */
        if (action == StandardAction.MouseScrollUp || action == StandardAction.MouseScrollDown) {
            if (start)
                inputInterface.onMouseScrollEvent(new MouseScrollEvent(
                        MouseScrollEvent.Dir.Vertical,
                        action == StandardAction.MouseScrollUp ? -1 : 1));
            return;
        }

        if (start) {
            float relX, relY;

            if (action == StandardAction.MouseMoveUp) {
                relX = 0;
                relY = -MouseMoveStep;
            } else if (action == StandardAction.MouseMoveDown) {
                relX = 0;
                relY = MouseMoveStep;
            } else if (action == StandardAction.MouseMoveLeft) {
                relX = -MouseMoveStep;
                relY = 0;
            } else if (action == StandardAction.MouseMoveRight) {
                relX = MouseMoveStep;
                relY = 0;
            } else
                throw new IllegalArgumentException("Unsupported action: " + action.name());

            int interval = (int) ((BindingHandler.MaxMouseMoverInterval - BindingHandler.MinMouseMoveInterval) *
                    (1 - binding.getValue()) + BindingHandler.MinMouseMoveInterval);

            task = new Runnable() {
                @Override
                public void run() {
                    inputInterface.onMousePointerEvent(new MousePointerEvent(MousePointerEvent.Type.Relative,
                            relX, relY));
                    getMainLoopHandler().postDelayed(this, interval);
                }
            };

            getMainLoopHandler().postDelayed(task, interval);
        } else {
            getMainLoopHandler().removeCallbacks(task);
        }
    }

    private void handleControllerButtonBinding(boolean start) {
        StandardButton button = (StandardButton) binding.getItem();
        inputInterface.onControllerButtonEvent(new ControllerButtonEvent(
                start ? KeyState.Pressed : KeyState.Released, button));
    }

    private void handleControllerActionBinding(boolean start) {
        StandardAction action = (StandardAction) binding.getItem();
        ControllerState state;
        float value;

        switch (action) {
            case LeftThumbUp -> {
                state = ControllerState.LeftThumbVertical;
                value = -1;
            }
            case LeftThumbDown -> {
                state = ControllerState.LeftThumbVertical;
                value = 1;
            }
            case LeftThumbLeft -> {
                state = ControllerState.LeftThumbHorizontal;
                value = -1;
            }
            case LeftThumbRight -> {
                state = ControllerState.LeftThumbHorizontal;
                value = 1;
            }
            case RightThumbUp -> {
                state = ControllerState.RightThumbVertical;
                value = -1;
            }
            case RightThumbDown -> {
                state = ControllerState.RightThumbVertical;
                value = 1;
            }
            case RightThumbLeft -> {
                state = ControllerState.RightThumbHorizontal;
                value = -1;
            }
            case RightThumbRight -> {
                state = ControllerState.RightThumbHorizontal;
                value = 1;
            }
            default -> throw new IllegalArgumentException("Unsupported controller action: " + action.name());
        }

        inputInterface.onControllerAxisEvent(new ControllerAxisEvent(state, start ? value : 0));
    }

    @NonNull
    private Handler getMainLoopHandler() {
        if (mainLoopHandler == null)
            mainLoopHandler = new Handler(Looper.getMainLooper());
        return mainLoopHandler;
    }
}
