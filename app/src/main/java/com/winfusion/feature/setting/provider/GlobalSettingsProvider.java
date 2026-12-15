package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.manager.CursorThemeInstaller;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.SwitchModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SliderModel;
import com.winfusion.feature.setting.model.action.ExecuteAction;
import com.winfusion.feature.setting.model.common.DetailsFormatter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局「通用设置」项提供器。
 * <p>
 * 总设置页（不是容器设置）：这里的项与具体容器无关，对所有容器生效，落在
 * {@link GlobalSettingsConfig}（settings.json）里。目前有「打开链接」与「杂项」
 * （光标主题导入 / 光标大小 / 鼠标灵敏度 / 触摸板屏幕像素移动）。外观（深浅色 / 动态取色）虽然也存在这里，
 * 但展示在单独的「外观」页，见 {@link AppearanceSettingsProvider}。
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

    /** 点主题行尾的删除按钮时要执行的逻辑：确认、删目录、清配置。由界面层负责。 */
    private final Runnable deleteCursorThemeRequest;

    /** 取选项名（「跟随容器环境变量」这类）用。 */
    private final Context context;

    private GroupModel root;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    /**
     * 构造函数。
     *
     * @param context                  用来取文案的 Context
     * @param importCursorThemeRequest 导入光标主题的入口，界面层实现（需要 Activity 结果回调）
     * @param deleteCursorThemeRequest 删除当前光标主题的入口，界面层实现（需要弹确认框）
     */
    public GlobalSettingsProvider(@NonNull Context context,
                                  @NonNull Runnable importCursorThemeRequest,
                                  @NonNull Runnable deleteCursorThemeRequest) {
        this.context = context.getApplicationContext();
        this.importCursorThemeRequest = importCursorThemeRequest;
        this.deleteCursorThemeRequest = deleteCursorThemeRequest;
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
                        SettingKeys.GlobalCursorTheme.key(),
                        SettingKeys.GlobalCursorSize.key(),
                        SettingKeys.GlobalPointerSpeed.key(),
                        SettingKeys.GlobalPointerScreenPixels.key(),
                        // 会动文件系统的导入放这一组最下面，防误触（AGENTS §7.3）
                        SettingKeys.ActionImportCursorTheme.key(),
                        SettingKeys.LabelGeneralInput.key(),
                        SettingKeys.GlobalAutoIme.key(),
                        SettingKeys.GlobalClipboardShare.key()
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

        // global -> 杂项 -> 光标主题
        // 选项就是 rootfs 里实际装着的那些（判据同 CursorThemeInstaller：一级目录带
        // cursors/ 才算一套），第一项固定是「跟随容器环境变量」。行尾的删除按钮删的是
        // 当前选中的这一套：主题是整套目录，删一半没有意义。
        List<String> installedThemes = CursorThemeInstaller.listThemes();
        String[] themeNames = new String[installedThemes.size() + 1];
        String[] themeValues = new String[installedThemes.size() + 1];
        themeNames[0] = context.getString(R.string.cursor_theme_follow_container);
        themeValues[0] = "";
        for (int i = 0; i < installedThemes.size(); i++) {
            themeNames[i + 1] = installedThemes.get(i);
            themeValues[i + 1] = installedThemes.get(i);
        }

        List<SingleChoiceModel.TrailingButton> themeButtons = new ArrayList<>();
        themeButtons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_delete,
                context.getString(R.string.cursor_theme_delete), deleteCursorThemeRequest));

        SingleChoiceModel cursorThemeModel = new SingleChoiceModel.Builder(
                SettingKeys.GlobalCursorTheme.key(),
                GlobalSettingsConfig.getInstance().getConfig())
                .setIcon(R.drawable.ic_tune)
                .setTitle(R.string.cursor_theme)
                .setDescription(R.string.cursor_theme_description)
                .setFlags(FLAG_DETAIL)
                .setChoiceNames(themeNames)
                .setChoiceValues(themeValues)
                .setTrailingButtons(themeButtons)
                .create();
        cursorThemeModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(cursorThemeModel);

        // global -> 杂项 -> 导入光标主题
        // 纯动作：选一个主题包，解到 rootfs 的 /usr/share/icons，然后把主题名写进
        // GlobalCursorTheme。解压与落配置都在界面层（要 Activity 结果回调）。
        ActionModel importModel =
                new ActionModel.Builder(SettingKeys.ActionImportCursorTheme.key())
                        .setIcon(R.drawable.ic_file_download)
                        .setTitle(R.string.import_cursor_theme)
                        .setDescription(R.string.import_cursor_theme_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(importCursorThemeRequest))
                        .create();
        importModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(importModel);

        // global -> 杂项 -> 光标大小
        // 合成器按这个基准尺寸重采样主题图（见 libweston/cursor-shape.c），
        // 再乘输出缩放。步长 4：光标小，差 1px 看不出来，差 4px 才明显。
        SliderModel cursorSizeModel =
                new SliderModel.Builder(SettingKeys.GlobalCursorSize.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_arrow_selector_tool)
                        .setTitle(R.string.cursor_size)
                        .setDescription(R.string.cursor_size_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(16)
                        .setValueTo(96)
                        .setValueStep(4)
                        .setDetailsFormatter(element -> element.getAsInt() + " px")
                        .create();
        cursorSizeModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(cursorSizeModel);

        // global -> 杂项 -> 鼠标灵敏度
        // 只改安卓这一侧送进合成器的位移量，容器里看到的仍是普通绝对坐标。
        SliderModel pointerSpeedModel =
                new SliderModel.Builder(SettingKeys.GlobalPointerSpeed.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_ads_click)
                        .setTitle(R.string.pointer_speed)
                        .setDescription(R.string.pointer_speed_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(50)
                        .setValueTo(300)
                        .setValueStep(10)
                        .setDetailsFormatter(percentageFormatter)
                        .create();
        pointerSpeedModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(pointerSpeedModel);

        // global -> 杂项 -> 触摸板按屏幕像素移动
        // 关闭时保持旧行为（手指位移直接作为容器输出像素）；打开时按画面 View 与
        // 输出的比例换算，让屏幕上的位移与物理鼠标一样按屏幕像素计算。
        SwitchModel pointerScreenPixelsModel =
                new SwitchModel.Builder(SettingKeys.GlobalPointerScreenPixels.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_ads_click)
                        .setTitle(R.string.pointer_screen_pixels)
                        .setDescription(R.string.pointer_screen_pixels_description)
                        .setFlags(FLAG_NORMAL)
                        .create();
        pointerScreenPixelsModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        pointerScreenPixelsModel.setDetailId(R.string.pointer_screen_pixels_detail);
        add(pointerScreenPixelsModel);

        // global -> 杂项 -> 按键透明度
        // 全局一份，所有按键方案共用；各按键自己的透明度是相对它的倍率。
        SliderModel overlayOpacityModel =
                new SliderModel.Builder(SettingKeys.GlobalOverlayOpacity.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_contrast)
                        .setTitle(R.string.overlay_opacity)
                        .setDescription(R.string.overlay_opacity_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(0)
                        .setValueTo(100)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .create();
        overlayOpacityModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(overlayOpacityModel);


        // global -> 输入与剪贴板（分组标题）
        // 这两条都是"容器运行期跟宿主之间的事"，跟光标外观没关系，单开一组。
        add(new LabelModel.Builder(SettingKeys.LabelGeneralInput.key(),
                R.string.section_general_input).create());

        // global -> 输入与剪贴板 -> 自动弹输入法
        // 读在 WineActivity 的输入法状态回调里（见 GlobalSettingsConfig.isAutoImeEnabled()）。
        // 默认关：开着就是容器里点进任何输入框都会弹键盘盖住画面，需要的人自己打开。
        SwitchModel autoImeModel =
                new SwitchModel.Builder(SettingKeys.GlobalAutoIme.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_keyboard)
                        .setTitle(R.string.global_auto_ime)
                        .setDescription(R.string.global_auto_ime_description)
                        .setFlags(FLAG_NORMAL)
                        .create();
        autoImeModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        autoImeModel.setDetailId(R.string.global_auto_ime_detail);
        add(autoImeModel);

        // global -> 输入与剪贴板 -> 共享剪贴板
        // 决定合成器发不发布 zwlr_data_control_manager_v1，只能在启动前改（下次进容器生效）。
        // 只搬文本：容器里复制什么都往安卓剪贴板塞太吵，图片与富文本没做。
        SwitchModel clipboardModel =
                new SwitchModel.Builder(SettingKeys.GlobalClipboardShare.key(),
                        GlobalSettingsConfig.getInstance().getConfig())
                        .setIcon(R.drawable.ic_content_copy)
                        .setTitle(R.string.global_clipboard_share)
                        .setDescription(R.string.global_clipboard_share_description)
                        .setFlags(FLAG_NORMAL)
                        .create();
        clipboardModel.setIconTintAttr(
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        clipboardModel.setDetailId(R.string.global_clipboard_share_detail);
        add(clipboardModel);
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }
}
