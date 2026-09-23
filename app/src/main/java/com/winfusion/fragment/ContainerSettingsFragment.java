package com.winfusion.fragment;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.provider.ContainerSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;

public class ContainerSettingsFragment extends SettingsFragment {

    private ContainerSettingsFragmentArgs args;
    private SettingsProvider provider;
    private LaunchMode mode;
    private boolean builtArm64EC;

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
            // Wine 架构（x86_64 / ARM64EC）变化时重建组结构，否则仅刷新动态选项
            boolean current = WineBinaryUtils.isArm64ECVersion(
                    new SettingWrapper(getConfig()).getContainerWineVersion());
            if (current != builtArm64EC) {
                provider = null;
                rebuildSettingList();
                return;
            }
            containerProvider.refreshDynamicModels();
        }
    }

    @NonNull
    @Override
    protected SettingsProvider getProvider() {
        if (provider == null) {
            provider = new ContainerSettingsProvider(requireContext(), getConfig(), mode);
            builtArm64EC = WineBinaryUtils.isArm64ECVersion(
                    new SettingWrapper(getConfig()).getContainerWineVersion());
        }
        return provider;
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

    @Override
    protected boolean isSaveOnDetached() {
        return args.getSaveConfigOnDetach();
    }
}
