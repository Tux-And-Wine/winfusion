package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SliderModel;
import com.winfusion.feature.setting.model.action.ExecuteAction;
import com.winfusion.feature.setting.model.common.DetailsFormatter;

import java.util.HashMap;
import java.util.Map;

/**
 * 全局「通用设置」项提供器。
 * <p>
 * 总设置页（不是容器设置）：这里的项与具体容器无关，对所有容器生效，落在
 * {@link GlobalSettingsConfig}（settings.json）里。目前有「打开链接」与「杂项」
 * （光标主题导入 / 光标大小 / 鼠标灵敏度）。
 * </p>
 */
public class GlobalSettingsProvider implements SettingsProvider {

    /** 行内带上当前选中的那个选项名（由 CommonSavableViewHolder 按选项数组解出来）。 */
    private static final int FLAG_DETAIL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE
            | FLAG_SHOW_DESCRIPTION | FLAG_SHOW_DETAILS;

    /** 纯动作 / 纯显示的行，没有值可复位，也不跟容器走。 */
    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE
            | FLAG_SHOW_DESCRIPTION;

    private final DetailsFormatter percentageFormatter = element -> element.getAsInt() + "%";

    /** 点「导入光标主题」时要执行的逻辑：选文件、解压、落配置。由界面层负责。 */
    private final Runnable importCursorThemeRequest;

    private GroupModel root;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    /**
     * 构造函数。
     *
     * @param importCursorThemeRequest 导入光标主题的入口，界面层实现（需要 Activity 结果回调）
     */
    public GlobalSettingsProvider(@NonNull Runnable importCursorThemeRequest) {
        this.importCursorThemeRequest = importCursorThemeRequest;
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
                        SettingKeys.GlobalOpenLink.key(),
                        SettingKeys.LabelGeneralMisc.key(),
                        SettingKeys.GlobalCursorSize.key(),
                        SettingKeys.GlobalPointerSpeed.key(),
                        // 会动文件系统的导入放这一组最下面，防误触（AGENTS §7.3）
                        SettingKeys.ActionImportCursorTheme.key()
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

        // global -> 杂项（分组标题）
        add(new LabelModel.Builder(SettingKeys.LabelGeneralMisc.key(),
                R.string.section_general_misc).create());

        // global -> 杂项 -> 导入光标主题
        // 纯动作：选一个 zip，解到 rootfs 的 /usr/share/icons，然后把主题名写进
        // GlobalCursorTheme。解压与落配置都在界面层（要 Activity 结果回调）。
        add(
                new ActionModel.Builder(SettingKeys.ActionImportCursorTheme.key())
                        .setIcon(R.drawable.ic_tune)
                        .setTitle(R.string.import_cursor_theme)
                        .setDescription(R.string.import_cursor_theme_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(importCursorThemeRequest))
                        .create()
        );

        // global -> 杂项 -> 光标大小
        // 合成器按这个基准尺寸重采样主题图（见 libweston/cursor-shape.c），
        // 再乘输出缩放。步长 4：光标小，差 1px 看不出来，差 4px 才明显。
        add(
                new SliderModel.Builder(SettingKeys.GlobalCursorSize.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_tune)
                        .setTitle(R.string.cursor_size)
                        .setDescription(R.string.cursor_size_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(16)
                        .setValueTo(96)
                        .setValueStep(4)
                        .setDetailsFormatter(element -> element.getAsInt() + " px")
                        .create()
        );

        // global -> 杂项 -> 鼠标灵敏度
        // 只改安卓这一侧送进合成器的位移量，容器里看到的仍是普通绝对坐标。
        add(
                new SliderModel.Builder(SettingKeys.GlobalPointerSpeed.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_tune)
                        .setTitle(R.string.pointer_speed)
                        .setDescription(R.string.pointer_speed_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(50)
                        .setValueTo(300)
                        .setValueStep(10)
                        .setDetailsFormatter(percentageFormatter)
                        .create()
        );
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }
}
