package com.winfusion.fragment;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.dialog.SoundfontSelectDialogFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.provider.ContainerSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;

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
                    this::showSoundfontSelectDialog);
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
