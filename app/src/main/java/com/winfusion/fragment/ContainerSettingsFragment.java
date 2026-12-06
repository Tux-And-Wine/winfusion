package com.winfusion.fragment;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.timepicker.MaterialTimePicker;
import com.google.android.material.timepicker.TimeFormat;
import com.winfusion.R;
import com.winfusion.core.time.VirtualClock;
import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.dialog.SoundfontSelectDialogFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.provider.ContainerSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

public class ContainerSettingsFragment extends SettingsFragment {

    private ContainerSettingsFragmentArgs args;
    private SettingsProvider provider;
    private LaunchMode mode;
    private boolean builtArm64EC;
    /**
     * 上一次建列表时的驱动类型。
     * <p>
     * 图形页的行集合整段由驱动类型决定（mesa 只有整包版本；另外两类是 Vulkan + OpenGL），
     * 类型一变就是条目的增删，只重绑值不够。
     * </p>
     */
    private String builtDriverType;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        args = ContainerSettingsFragmentArgs.fromBundle(getArguments());
        mode = LaunchMode.valueOf(args.getMode());
        super.onCreate(savedInstanceState);
    }

    @Override
    public void onResume() {
        super.onResume();
        // 从管理页等外部页面返回后，刷新动态下拉（导入/导出可能改变了自定义预设）
        if (provider instanceof ContainerSettingsProvider containerProvider) {
            // 组结构依赖两项配置，任一项变了都要重建列表：
            // Wine 架构决定部分组是否存在；驱动类型决定图形页出现哪几行驱动设置。
            // 只重绑值不够，那是条目的增删。
            boolean arm64EC = WineBinaryUtils.isArm64ECVersion(
                    new SettingWrapper(getConfig()).getContainerWineVersion());
            String driverType = currentDriverType();
            if (arm64EC != builtArm64EC || !driverType.equals(builtDriverType)) {
                provider = null;
                rebuildSettingList();
                return;
            }
            containerProvider.refreshDynamicModels();
        }
    }

    /**
     * 当前驱动类型。
     * <p>
     * 与 {@link com.winfusion.feature.setting.provider.ContainerSettingsProvider} 里
     * 组装图形页时用的判据是同一个方法，否则会出现「列表按旧状态建出来、这里却认为没变」
     * 而不重建。
     * </p>
     */
    @NonNull
    private String currentDriverType() {
        return new SettingWrapper(getConfig()).getContainerGraphicsDriverType();
    }

    @NonNull
    @Override
    protected SettingsProvider getProvider() {
        if (provider == null) {
            provider = new ContainerSettingsProvider(requireContext(), getConfig(), mode,
                    this::showSoundfontSelectDialog, this::showVirtualTimeDialog);
            builtArm64EC = WineBinaryUtils.isArm64ECVersion(
                    new SettingWrapper(getConfig()).getContainerWineVersion());
            builtDriverType = currentDriverType();
        }
        return provider;
    }

    /**
     * 打开「要加载的音色库」多选对话框。
     * <p>
     * 列表每次打开时现读 {@code contents/soundfont}（只列文件名，不解析内容），
     * 所以刚从管理页导入的音色库立刻就能勾上。
     * </p>
     */
    private void showSoundfontSelectDialog() {
        SettingWrapper settingWrapper = new SettingWrapper(getConfig());
        List<String> installed = ContentManager.getInstance().listSoundfontNames();
        List<String> selected = settingWrapper.getContainerAudioMIDISoundFonts();

        new SoundfontSelectDialogFragment(installed, selected,
                settingWrapper::setContainerAudioMIDISoundFonts,
                () -> {
                    // 对话框关了才重绘设置项；旋转等情况下 adapter 已经没了，跳过即可
                    if (getView() != null)
                        getAdapter().notifyAllItemsChanged();
                })
                .show(getParentFragmentManager(), null);
    }

    /**
     * 打开「虚拟时间」的设置。
     * <p>
     * 两个动作二选一：挑一个目标时刻，或者取消伪造回到真实时间。用 {@code setItems}
     * 而不是二级菜单 —— 对话框窗口里子菜单会被对话框自己压住（AGENTS.md §7）。
     * </p>
     */
    private void showVirtualTimeDialog() {
        SettingWrapper settingWrapper = new SettingWrapper(getConfig());
        LocalDateTime current = VirtualClock.parse(settingWrapper.getContainerTimeOffset());

        CharSequence[] items = {
                getString(R.string.virtual_time_pick),
                getString(R.string.virtual_time_reset)};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.virtual_time)
                .setItems(items, (dialog, which) -> {
                    if (which == 1) {
                        settingWrapper.setContainerTimeOffset("");
                        refreshSettingRows();
                        return;
                    }
                    showTimePickFlow(settingWrapper, current);
                })
                .show();
    }

    /**
     * 目标时刻的选择流程：先日期后时间。
     * <p>
     * {@code MaterialDatePicker} 的入参与回值都是「那天的 UTC 零点」，所以进去之前要把
     * 本地日历日编码成 UTC 时间戳（否则在 UTC- 时区会差一天显示），出来后再按 UTC 取回
     * 日历日，时分照常按设备时区拼上去 —— 存的就是用户在本地时区看到的那个时刻。
     * </p>
     * <p>
     * 两个选择器都是 Material 自带的对话框，串起来比自己拼一个混合面板省事，也就不用去
     * 套自定义对话框的尺寸规则。
     * </p>
     *
     * @param settingWrapper 当前配置的设置包装
     * @param current        已经设过的目标时刻，用于预选；没设过传 null
     */
    private void showTimePickFlow(@NonNull SettingWrapper settingWrapper,
                                  @Nullable LocalDateTime current) {
        LocalDate today = current != null ? current.toLocalDate() : LocalDate.now();
        MaterialDatePicker<Long> datePicker = MaterialDatePicker.Builder.datePicker()
                .setTitleText(R.string.virtual_time_pick_date)
                .setSelection(today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                .build();
        datePicker.addOnPositiveButtonClickListener(selection -> {
            // 前一个对话框的回调可能落在页面销毁之后，此时拿不到 FragmentManager
            if (!isAdded())
                return;
            LocalDate day = Instant.ofEpochMilli(selection).atZone(ZoneOffset.UTC).toLocalDate();
            LocalTime time = current != null ? current.toLocalTime() : LocalTime.MIDNIGHT;

            MaterialTimePicker timePicker = new MaterialTimePicker.Builder()
                    .setTimeFormat(TimeFormat.CLOCK_24H)
                    .setHour(time.getHour())
                    .setMinute(time.getMinute())
                    .setTitleText(R.string.virtual_time_pick_time)
                    .build();
            // 这个监听器是 View.OnClickListener（带一个 View 参数），不是无参回调
            timePicker.addOnPositiveButtonClickListener(view -> {
                LocalDateTime target = day.atTime(timePicker.getHour(), timePicker.getMinute());
                settingWrapper.setContainerTimeOffset(VirtualClock.store(target));
                refreshSettingRows();
            });
            timePicker.show(getParentFragmentManager(), "virtualTime");
        });
        datePicker.show(getParentFragmentManager(), "virtualDate");
    }

    /**
     * 值改完重绘设置列表。
     * <p>
     * 「虚拟时间」那一行的当前值挂在它的 subModel 上，重绑就会跟着新值走。
     * 页面已经不在了（旋转的空档、对话框回调迟到）就什么都不做。
     * </p>
     */
    private void refreshSettingRows() {
        if (getView() != null)
            getAdapter().notifyAllItemsChanged();
    }

    /**
     * 为提供器注入模型刷新回调：预设数据变更后重绘列表。
     * 必须在 adapter 创建完成后调用。
     */
    @Override
    protected void onSettingAdapterCreated() {
        if (provider instanceof ContainerSettingsProvider containerProvider) {
            containerProvider.setModelRefreshListener(() ->
                    getAdapter().notifyAllItemsChanged());
        }
    }

    @NonNull
    @Override
    protected String getUUID() {
        return args.getUuid();
    }

    @NonNull
    @Override
    protected LaunchMode getMode() {
        return mode;
    }

    @Nullable
    @Override
    protected String getInitialPageKey() {
        return args.getStartPageKey();
    }

    @Override
    protected boolean isSaveOnDetached() {
        return args.getSaveConfigOnDetach();
    }
}
