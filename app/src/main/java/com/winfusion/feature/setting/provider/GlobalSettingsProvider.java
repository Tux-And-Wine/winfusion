package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;

import java.util.HashMap;
import java.util.Map;

/**
 * 全局「通用设置」项提供器。
 * <p>
 * 总设置页（不是容器设置）：这里的项与具体容器无关，对所有容器生效，落在
 * {@link GlobalSettingsConfig}（settings.json）里。目前只有「打开链接」。
 * </p>
 */
public class GlobalSettingsProvider implements SettingsProvider {

    /** 行内带上当前选中的那个选项名（由 CommonSavableViewHolder 按选项数组解出来）。 */
    private static final int FLAG_DETAIL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE
            | FLAG_SHOW_DESCRIPTION | FLAG_SHOW_DETAILS;

    private GroupModel root;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    public GlobalSettingsProvider() {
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
        root = new GroupModel.Builder(SettingKeys.Global.key())
                .setTitle(R.string.general_settings)
                .setChildrenKeys(
                        SettingKeys.GlobalOpenLink.key()
                )
                .create();
        add(root);

        // global -> open link
        // 容器里点开的链接怎么处理：winebrowser -> rootfs 的 usr/bin/open -> 共享内存 -> OpenDriver。
        // 读在 Launcher 的链接回调里（见 GlobalSettingsConfig.getOpenLinkAction）。
        BaseModel openLinkModel = new SingleChoiceModel.Builder(SettingKeys.GlobalOpenLink.key(),
                GlobalSettingsConfig.getInstance().getConfig())
                .setIcon(R.drawable.ic_open_in_new)
                .setTitle(R.string.open_link)
                .setDescription(R.string.open_link_description)
                .setFlags(FLAG_DETAIL)
                .setChoiceNamesId(R.array.openLinkActionNames)
                .setChoiceValuesId(R.array.openLinkActionValues)
                .create();
        openLinkModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(openLinkModel);
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }
}
