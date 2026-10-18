package com.winfusion.fragment;

import androidx.annotation.NonNull;

import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.provider.GlobalSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;

/**
 * 全局「通用设置」页。
 * <p>
 * 总设置（与容器无关、对所有容器生效），入口在设置主页的卡片里，配置落在
 * {@link GlobalSettingsConfig}（settings.json）。
 * </p>
 */
public class GlobalSettingsFragment extends SettingsFragment {

    private SettingsProvider provider;

    @NonNull
    @Override
    protected SettingsProvider getProvider() {
        if (provider == null)
            provider = new GlobalSettingsProvider();
        return provider;
    }

    @NonNull
    @Override
    protected String getUUID() {
        return "";
    }

    @NonNull
    @Override
    protected LaunchMode getMode() {
        return LaunchMode.Standalone;
    }

    @Override
    protected boolean isSaveOnDetached() {
        return false;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        // 总设置不挂在任何容器上：基类 onDetach 的 Standalone 分支没有可保存的 config，
        // 所以这里自己存（与 DebugSettingsFragment 同一个做法，改完就落盘）。
        GlobalSettingsConfig.getInstance().save();
    }
}
