package com.winfusion.feature.setting.model.action;

import androidx.annotation.NonNull;

/**
 * 就地执行一段逻辑的动作类。
 * <p>
 * 与另外三种动作（{@link ActivityAction} / {@link FragmentAction} / {@link DirectionAction}）
 * 不同，本动作不发生页面跳转：点击即在当前设置页执行 {@link #getCommand()}，
 * 因此调用方不需要重排设置页的返回栈（{@link com.winfusion.feature.setting.adapter.SettingAdapter}
 * 已按此约定处理）。
 * </p>
 * <p>
 * 适合“重装 Rootfs”这类不涉及新页面的操作。需要弹窗、进度或异步任务时，
 * 把交互逻辑写进传入的 Runnable 即可，动作类本身不关心内容。
 * </p>
 */
public class ExecuteAction extends BaseAction {

    private final Runnable command;

    /**
     * 构造函数。
     *
     * @param command 点击时执行的逻辑
     */
    public ExecuteAction(@NonNull Runnable command) {
        this.command = command;
    }

    /**
     * 获取待执行的逻辑。
     *
     * @return 待执行的逻辑
     */
    @NonNull
    public Runnable getCommand() {
        return command;
    }
}
