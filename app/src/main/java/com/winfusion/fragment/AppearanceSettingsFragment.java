package com.winfusion.fragment;

import androidx.annotation.NonNull;

import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.provider.AppearanceSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;

/**
 * 「外观」设置页：深浅色模式与动态取色。
 * <p>
 * 入口在设置主页的卡片里；配置落在 {@link GlobalSettingsConfig}（settings.json），
 * 与容器无关，对所有容器生效。
 * </p>
 */
public class AppearanceSettingsFragment extends SettingsFragment {

    private SettingsProvider provider;

    @NonNull
    @Override
    protected SettingsProvider getProvider() {
        if (provider == null)
            provider = new AppearanceSettingsProvider();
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
        // 与通用设置同一个做法：不挂在任何容器上，基类 Standalone 分支没得存，自己存。
        GlobalSettingsConfig.getInstance().save();
    }
}
