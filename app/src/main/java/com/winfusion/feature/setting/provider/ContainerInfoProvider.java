package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_NON_RESETTABLE;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.TextModel;

import java.util.HashMap;
import java.util.Map;

/**
 * 容器信息项提供器。
 */
public class ContainerInfoProvider implements SettingsProvider {

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE | FLAG_SHOW_DESCRIPTION |
            FLAG_SHOW_DETAILS;
    private static final int FLAG_TEXT =  FLAG_NORMAL | FLAG_NON_RESETTABLE;

    private final HashMap<String, BaseModel> modelMap = new HashMap<>();
    private final Config config;
    /** 用于格式化需要本地化文案的字段（如「未创建 Wine 前缀」）。 */
    private final Context context;
    private GroupModel root;

    public ContainerInfoProvider(@NonNull Context context, @NonNull Config config) {
        this.context = context;
        this.config = config;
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
        // root
        root = new GroupModel.Builder(SettingKeys.ContainerInfo.key())
                .setTitle(R.string.info)
                .setChildrenKeys(
                        SettingKeys.ContainerInfoName.key(),
                        SettingKeys.ContainerInfoRegion.key(),
                        SettingKeys.ContainerInfoCreatedTime.key(),
                        SettingKeys.ContainerInfoWineVersionAtCreation.key()
                )
                .create();
        add(root);

        // info -> name
        add(
                new TextModel.Builder(SettingKeys.ContainerInfoName.key(), config)
                        .setTitle(R.string.container_name)
                        .setDescription(R.string.container_name_description)
                        .setFlags(FLAG_TEXT)
                        .setEditable(true)
                        .create()
        );

        // info -> region
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerInfoRegion.key(), config)
                        .setTitle(R.string.region)
                        .setFlags(FLAG_NORMAL)
                        .setChoiceNamesId(R.array.infoRegionNamesAndValues)
                        .setChoiceValuesId(R.array.infoRegionNamesAndValues)
                        .create()
        );

        // info -> created time
        add(
                new TextModel.Builder(SettingKeys.ContainerInfoCreatedTime.key(), config)
                        .setTitle(R.string.creation_date)
                        .setDescription(R.string.container_creation_time_description)
                        .setFlags(FLAG_TEXT)
                        .setEditable(false)
                        .create()
        );

        // info -> wine version at creation
        //
        // 这个字段的取值有两态（见 ContainerManager 建容器时写空串、首次启动时写版本）：
        //   空串   → 还没启动过，Wine 前缀尚未创建
        //   有版本 → 已创建，显示当时用的 Wine 版本
        // 空串直接原样显示会是一行空白，所以用 formatter 换成一句明确的状态说明。
        add(
                new TextModel.Builder(SettingKeys.ContainerInfoWineVersionAtCreation.key(), config)
                        .setTitle(R.string.wine_version_at_creation)
                        .setDescription(R.string.container_wine_version_at_creation_description)
                        .setFlags(FLAG_TEXT)
                        .setEditable(false)
                        .setDetailsFormatter(element -> {
                            String value = element.getAsString();
                            return value.isEmpty()
                                    ? context.getString(R.string.wine_prefix_not_created)
                                    : value;
                        })
                        .create()
        );

        // UUID 不在这里展示：它是内部标识，对用户没有可读意义，
        // 只用于日志与数据目录定位。模型仍需注册（见上方的键列表），否则
        // 「键存在但没有模型」的关系会反掉。
        add(
                new TextModel.Builder(SettingKeys.ContainerInfoUUID.key(), config)
                        .setTitle(R.string.uuid)
                        .setFlags(FLAG_TEXT)
                        .setEditable(false)
                        .create()
        );
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }
}
