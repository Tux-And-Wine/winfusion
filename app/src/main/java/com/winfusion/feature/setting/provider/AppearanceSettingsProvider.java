package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.os.Build;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.application.WinfusionApplication;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SwitchModel;

import java.util.HashMap;
import java.util.Map;

/**
 * 「外观」设置页的项提供器。
 * <p>
 * 单独一页而不是并进「通用设置」：深浅色与动态取色管的是整个界面的观感，改完立刻
 * 整页重建，和通用设置里那些「改完下次启动才生效」的项不是一回事。
 * </p>
 * <p>
 * 配置仍归 {@link GlobalSettingsConfig}（settings.json）：与容器无关、对所有容器生效，
 * 读的地方在 {@link WinfusionApplication}，要在任何 Activity 创建之前就能拿到。
 * </p>
 */
public class AppearanceSettingsProvider implements SettingsProvider {

    /** 行内带上当前档位名（由 CommonSavableViewHolder 按选项数组解出来）。 */
    private static final int FLAG_DETAIL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE
            | FLAG_SHOW_DESCRIPTION | FLAG_SHOW_DETAILS;

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE
            | FLAG_SHOW_DESCRIPTION;

    private GroupModel root;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    public AppearanceSettingsProvider() {
        build();
    }

    @NonNull
    @Override
    public GroupModel root() {
        return root;
    }

    @NonNull
    @Override
    public Map<String, BaseModel> models() {
        return modelMap;
    }

    private void build() {
        // 根页沿用 Global 这个键：这一页装的确实都是全局设置，只是换了张页面展示，
        // 键的命名空间没必要另起一套。
        root = new GroupModel.Builder(SettingKeys.Global.key())
                .setTitle(R.string.appearance)
                .setChildrenKeys(
                        SettingKeys.GlobalDarkMode.key(),
                        SettingKeys.GlobalDynamicColor.key()
                )
                .create();
        add(root);

        // appearance -> 应用主题
        // 三档（跟随系统 / 浅色 / 深色），改完由 AppCompat 重建已打开的页面。
        // 叫「应用主题」而不是「主题」：容器那侧已经有一个「主题」（Windows 桌面配色），
        // 两者不是一回事。
        // 不写描述：详情位上显示的就是当前档位名，再补一句解释是重复的
        // （参考项目 AppManager 也是这么做的）。
        SingleChoiceModel darkModeModel = new SingleChoiceModel.Builder(
                SettingKeys.GlobalDarkMode.key(),
                GlobalSettingsConfig.getInstance().getConfig())
                .setIcon(R.drawable.ic_contrast)
                .setTitle(R.string.appearance_dark_mode)
                .setFlags(FLAG_DETAIL)
                .setChoiceNamesId(R.array.darkModeNames)
                .setChoiceValuesId(R.array.darkModeValues)
                .create();
        darkModeModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        darkModeModel.setAfterValueChange(() ->
                WinfusionApplication.getInstance().applyAppearanceChange());
        add(darkModeModel);

        // appearance -> 动态取色
        // 关掉时不再给新 Activity 套壁纸配色，回落到 Theme.Material3 的基线色板。
        // Android 12 以下系统没有壁纸取色，置灰而不是隐藏：值留着，换台机器还能用。
        SwitchModel dynamicColorModel = new SwitchModel.Builder(
                SettingKeys.GlobalDynamicColor.key(),
                GlobalSettingsConfig.getInstance().getConfig())
                .setIcon(R.drawable.ic_palette)
                .setTitle(R.string.appearance_dynamic_color)
                .setDescription(R.string.appearance_dynamic_color_description)
                .setFlags(FLAG_NORMAL)
                .create();
        dynamicColorModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        dynamicColorModel.setAfterValueChange(() ->
                WinfusionApplication.getInstance().applyAppearanceChange());
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
            dynamicColorModel.setDisabled(true);
        add(dynamicColorModel);
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }
}
