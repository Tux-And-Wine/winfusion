package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.activity.Box64PresetEditorActivity;
import com.winfusion.activity.Box64RcManagerActivity;
import com.winfusion.activity.FEXPresetEditorActivity;
import com.winfusion.activity.RegistryEditorActivity;
import com.winfusion.core.adrenotools.AdrenoToolsDriver;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.Box64RcManager;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.core.fex.FEXPreset;
import com.winfusion.core.fex.FEXPresetManager;
import com.winfusion.core.fex.exception.FEXProfileBadFormatException;
import com.winfusion.core.gpu.WfGpuPreset;
import com.winfusion.core.time.VirtualClock;
import com.winfusion.dialog.Box64PresetEditDialogFragment;
import com.winfusion.dialog.Box64PresetNameDialog;
import com.winfusion.dialog.FEXPresetEditDialogFragment;
import com.winfusion.dialog.FEXPresetNameDialog;
import com.winfusion.feature.content.ContentManagerActivity;
import com.winfusion.feature.content.ContentManagerViewModel;
import com.winfusion.feature.content.ContentManagerActivityArgs;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.WineBinaryUtils;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.dialog.ColorPickerDialogFragment;
import com.winfusion.feature.setting.DrivesActivity;
import com.winfusion.feature.setting.WallpaperActivity;
import com.winfusion.feature.setting.EnvVarsActivity;
import com.winfusion.feature.setting.WinComponentsActivity;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.AutoTextModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.HudPreviewModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SliderModel;
import com.winfusion.feature.setting.model.SubModel;
import com.winfusion.feature.setting.model.SwitchModel;
import com.winfusion.feature.setting.model.TextModel;
import com.winfusion.feature.setting.model.action.ActivityAction;
import com.winfusion.feature.setting.model.action.ExecuteAction;
import com.winfusion.feature.setting.model.action.FragmentAction;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.IntegerElementCreator;
import com.winfusion.feature.setting.value.ConfigElement;
import com.winfusion.feature.setting.value.ConfigPrimitive;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.TextChecker;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

// 内置音色库名在 manager 的 Constants 里，而上面已 import 了 launcher 那个同名类
// （Constants.BUILTIN_DX_WRAPPER 等在用），类型 import 只能二选一，所以按 ContentManager /
// SettingKeys 的既有写法静态导入这一个字段。
import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;

/**
 * 容器设置项提供器，用于提供专用于容器和快照的设置项。
 */
public class ContainerSettingsProvider implements SettingsProvider {

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE | FLAG_SHOW_DESCRIPTION;
    private static final int FLAG_DETAIL = FLAG_NORMAL | FLAG_SHOW_DETAILS;

    /** 安卓 HUD 显示项的勾选名（显示顺序固定，与数组顺序一致）。 */
    private static final String[] ANDROID_HUD_ITEM_NAMES = {
            "CPU", "GPU", "RAM", "Battery", "Temp", "FPS", "API", "Time"
    };
    /** 对应的存储值，与 {@code AndroidHudView} 支持的行名一一对应。 */
    private static final String[] ANDROID_HUD_ITEM_VALUES = {
            "cpu", "gpu", "ram", "battery", "temp", "fps", "api", "time"
    };

    private GroupModel root;
    private final Context context;
    private final Config config;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();
    private final LaunchMode buildType;
    private final String uuid;
    private final Config.SourceType sourceType;
    private boolean winePrefixInitialized;
    private final boolean arm64ec;
    private final DetailsFormatter dxWrapperFormatter;
    private final DetailsFormatter vulkanDriverFormatter;
    private final DetailsFormatter adrenoToolsFormatter;
    private final DetailsFormatter openglDriverFormatter;
    private final DetailsFormatter soundfontListFormatter;
    private final DetailsFormatter virtualTimeFormatter;
    private final Runnable soundfontSelectRequest;
    private final Runnable timePickRequest;
    private Container container;
    private Runnable modelRefreshListener;
    private final List<SingleChoiceModel> dynamicModels = new ArrayList<>();

    /**
     * 构造函数。
     *
     * @param context                上下文
     * @param config                 配置对象
     * @param buildType              构造目标
     * @param soundfontSelectRequest 点击「要加载的音色库」时打开多选对话框的逻辑，
     *                               由界面层提供（对话框要用 FragmentManager，提供器拿不到）
     * @param timePickRequest        点击「虚拟时间」时打开日期时间选择的逻辑，同上
     * @throws IllegalArgumentException 如果 buildType 是 {@link LaunchMode#Standalone}
     */
    public ContainerSettingsProvider(@NonNull Context context, @NonNull Config config,
                                     @NonNull LaunchMode buildType,
                                     @NonNull Runnable soundfontSelectRequest,
                                     @NonNull Runnable timePickRequest) {
        this.context = context;
        this.config = config;
        this.buildType = buildType;
        this.soundfontSelectRequest = soundfontSelectRequest;
        this.timePickRequest = timePickRequest;
        // DirectX 包装器值的显示格式化：{@code builtin} 显示为「Wine 自带实现」，
        // 其它值（dxvk / vkd3d 版本）原样显示。
        this.dxWrapperFormatter = element -> {
            String value = element.getAsString();
            return Constants.BUILTIN_DX_WRAPPER.equals(value)
                    ? context.getString(R.string.wined3d) : value;
        };
        // Vulkan 驱动值的显示格式化：{@code vulkan-wrapper} 是内置项（不是驱动包），
        // 原样显示会看到内部标识；其它值（mesa 驱动包版本）照原样显示。
        this.vulkanDriverFormatter = element -> {
            String value = element.getAsString();
            return Constants.BUILTIN_VULKAN_WRAPPER.equals(value)
                    ? context.getString(R.string.vulkan_wrapper) : value;
        };
        // adrenotools 驱动：配置里存的是驱动 id，显示时换成包内 meta.json 的 name；
        // 空串表示不 hook，直接走系统 vulkan。驱动的目录被删掉时 meta 读不出来，
        // 这时照原样显示 id —— 比显示「未选择」更接近现场，用户知道配的是哪一个。
        this.adrenoToolsFormatter = element -> {
            String id = element.getAsString();
            if (id == null || id.isEmpty())
                return context.getString(R.string.vulkan_adrenotools_none);
            AdrenoToolsDriver.Meta meta = AdrenoToolsDriver.readMeta(id);
            return meta != null ? meta.name : id;
        };
        // mesa 类型下的 OpenGL 只读行：OpenGL 固定是 zink，版本跟随所选 Mesa 包。
        // wrapper 类型不走这条格式化，它的 OpenGL 后端是一个独立的可选项。
        this.openglDriverFormatter = element ->
                context.getString(R.string.opengl_driver_zink_mesa, element.getAsString());
        // 音色库那一行显示的是勾中的一组文件名（配置里逗号分隔）；一个都没有时
        // 实际会落到内置音色库（见 SettingWrapper#setContainerAudioMIDISoundFonts）。
        this.soundfontListFormatter = element -> {
            String value = element.getAsString();
            List<String> names = new ArrayList<>();
            for (String item : value.split(",")) {
                String name = item.trim();
                if (!name.isEmpty() && !names.contains(name))
                    names.add(name);
            }
            return names.isEmpty() ? BuiltinSoundfont : String.join(", ", names);
        };
        // 「虚拟时间」那一行：显示选定的目标时刻，后面跟上它离现在多远（正数=往前拨，
        // 负数=回到过去）。没设就显示「真实时间」，让人一眼看出这一项是关着的。
        // 差值按当下算，仅供显示；真正写给 wine 的偏移在启动时另算一次。
        this.virtualTimeFormatter = element -> {
            LocalDateTime target = VirtualClock.parse(element.getAsString());
            if (target == null)
                return context.getString(R.string.virtual_time_real);
            long seconds = VirtualClock.offsetSeconds(target, System.currentTimeMillis());
            String shift = Math.abs(seconds) >= 86400
                    ? context.getString(R.string.virtual_time_shift_days, seconds / 86400.0)
                    : context.getString(R.string.virtual_time_shift_hours, seconds / 3600.0);
            return VirtualClock.format(target) + " · " + shift;
        };
        SettingWrapper wrapper = new SettingWrapper(config);
        switch (buildType) {
            case Container -> {
                uuid = wrapper.getContainerInfoUUID();
                sourceType = Config.SourceType.Global;
                container = ContainerManager.getInstance().getContainerByUUID(uuid);
            }
            case Shortcut -> {
                uuid = wrapper.getShortcutInfoUUID();
                sourceType = Config.SourceType.Local;
                Shortcut shortcut = ShortcutManager.getInstance().getShortcutByUUID(uuid);
                container = shortcut != null ? shortcut.getContainer() : null;
            }
            default -> throw new IllegalArgumentException("Unsupported type: " + buildType);
        };
        winePrefixInitialized = !wrapper.getContainerInfoWineVersionAtCreation().isEmpty();
        // 读的是这份 wine 二进制本身（而不是版本号标签）：换过包、或包名与内容不符时，
        // 设置页显示的分组要和实际启动走的那条路一致。二进制还没装出来才退回标签。
        arm64ec = WineBinaryUtils.isArm64ECVersion(wrapper.getContainerWineVersion());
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
        root = new GroupModel.Builder(SettingKeys.Container.key())
                .setTitle(R.string.container_settings)
                .setChildrenKeys(
                        SettingKeys.ContainerDisplay.key(),
                        SettingKeys.ContainerGraphics.key(),
                        // 这一组是「容器跑什么」：图形栈（驱动/封装）、Wine 本体、CPU 转译层、音频栈，
                        // 四项都是运行组件，放在一起。
                        SettingKeys.ContainerWine.key(),
                        arm64ec ? SettingKeys.ContainerFEX.key() : SettingKeys.ContainerBox64.key(),
                        SettingKeys.ContainerAudio.key(),
                        SettingKeys.ContainerInput.key(),
                        // 与上面并列：那组是「装什么组件」，这一组是「往注册表里写什么」，
                        // 混在一起会让人以为改了 DXVK 也会跟着变。
                        SettingKeys.ContainerRegistry.key(),
                        SettingKeys.ContainerNetwork.key(),
                        SettingKeys.LabelWinComponents.key(),
                        SettingKeys.LabelDrives.key(),
                        // 注册表编辑器不再是根级卡片，收进「注册表设置」组内 ——
                        // 它改的就是同一个 user.reg，和组里的开关是同一件事的两面。
                        SettingKeys.LabelWallpaper.key(),
                        SettingKeys.LabelEnvVars.key()
                )
                .create();
        add(root);

        // container -> display
        GroupModel displayModel = new GroupModel.Builder(SettingKeys.ContainerDisplay.key())
                .setIcon(R.drawable.ic_monitor)
                .setTitle(R.string.display)
                .setDescription(R.string.container_display_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.ContainerDisplayResolution.key(),
                        SettingKeys.ContainerDisplayRefreshRate.key(),
                        SettingKeys.ContainerDisplayScalingMode.key(),
                        SettingKeys.ContainerDisplayOrientation.key(),
                        SettingKeys.ContainerDisplayRendererBackend.key(),
                        SettingKeys.ContainerDisplayKeepScreenOn.key(),
                        SettingKeys.ContainerDisplayAndroidHudPage.key()
                )
                .create();
        displayModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(displayModel);

        // container -> display -> resolution
        add(
                new AutoTextModel.Builder(SettingKeys.ContainerDisplayResolution.key(), config)
                        .setTitle(R.string.resolution)
                        .setDescription(R.string.display_resolution_description)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(resolutionTextChecker)
                        .setAutoNamesId(R.array.displayResolutionNames)
                        .setAutoValuesId(R.array.displayResolutionValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> refresh rate
        add(
                new AutoTextModel.Builder(SettingKeys.ContainerDisplayRefreshRate.key(), config)
                        .setTitle(R.string.refresh_rate)
                        .setDescription(R.string.display_refresh_rate_description)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(refreshRateTextChecker)
                        .setAutoNamesId(R.array.displayRefreshRateNames)
                        .setAutoValuesId(R.array.displayRefreshRateValues)
                        .setAutoMaxValue(
                                UiUtils.clampToDisplayRefreshRate(context, Integer.MAX_VALUE))
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        /* 值存的是 int，直接显示就是「0」「1000」这种。自动档与
                         * 「无限制」都按名字显示，其余补上单位。 */
                        .setDetailsFormatter(element -> {
                            ConfigPrimitive primitive = element.getAsConfigPrimitive();
                            if (!primitive.isInt())
                                return primitive.toString();
                            int hz = primitive.getAsInt();
                            if (hz == UiUtils.REFRESH_RATE_AUTO)
                                return context.getString(R.string.refresh_rate_auto);
                            // 1000 是预设里表示「无限制」的哨兵值，与数组对应
                            if (hz >= 1000)
                                return context.getString(R.string.unlimited);
                            return hz + "Hz";
                        })
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> scaling mode
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerDisplayScalingMode.key(), config)
                        .setTitle(R.string.scaling_mode)
                        .setDescription(R.string.display_scaling_mode_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.displayScalingModeNames)
                        .setChoiceValuesId(R.array.displayScalingModeValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> display orientation
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerDisplayOrientation.key(), config)
                        .setTitle(R.string.screen_orientation)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.displayOrientationNames)
                        .setChoiceValuesId(R.array.displayOrientationValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> display renderer backend
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerDisplayRendererBackend.key(), config)
                        .setTitle(R.string.renderer_backend)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.displayRendererBackendNames)
                        .setChoiceValuesId(R.array.displayRendererBackendValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> keep screen on
        // 管的是手机屏幕（窗口标志），和虚拟显示器的参数无关，所以就是个普通开关：
        // 没有可显示的值，不挂 FLAG_SHOW_DETAILS。
        add(
                new SwitchModel.Builder(SettingKeys.ContainerDisplayKeepScreenOn.key(), config)
                        .setTitle(R.string.keep_screen_on)
                        .setDescription(R.string.keep_screen_on_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> display -> android hud（二级设置页入口）
        // 点进一个子页面，页内放总开关、显示项多选与预览。这里用 GroupModel 而非
        // SwitchModel：设置从「一个开关」扩展成了「一组设置」，条目本身只负责导航。
        add(
                new GroupModel.Builder(SettingKeys.ContainerDisplayAndroidHudPage.key())
                        .setTitle(R.string.android_hud)
                        .setDescription(R.string.android_hud_description)
                        .setFlags(FLAG_DETAIL)
                        .setChildrenKeys(
                                // 两套叠加层分开放：上面是宿主画在容器画面上的，
                                // 下面是 MangoHud 画在游戏窗口里的。混在一串里时
                                // 三行 MangoHud 卡在总开关与显示项之间，读起来像同一组。
                                SettingKeys.LabelHostHud.key(),
                                SettingKeys.ContainerDisplayAndroidHud.key(),
                                SettingKeys.ContainerDisplayAndroidHudItems.key(),
                                SettingKeys.ContainerDisplayAndroidHudStyle.key(),
                                SettingKeys.ContainerDisplayAndroidHudBgAlpha.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelColors.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueColors.key(),
                                SettingKeys.ContainerDisplayAndroidHudPreview.key(),
                                SettingKeys.LabelMangohudHud.key(),
                                SettingKeys.ContainerDisplayMangohudHud.key(),
                                SettingKeys.ContainerDisplayMangohudWrapper.key(),
                                SettingKeys.ContainerDisplayMangohudConfig.key()
                        )
                        .create()
        );

        // container -> display -> android hud -> 分节标题（宿主画的那一层）
        add(new LabelModel.Builder(SettingKeys.LabelHostHud.key(),
                R.string.section_host_hud).create());

        // container -> display -> android hud -> 总开关
        // 与「屏幕常亮」同理：这是这个容器运行时怎么显示，与虚拟显示器参数无关。打开后
        // LaunchPlan 会给容器下发 WINFUSION_HUD / WINFUSION_HUD_SHM，容器里的
        // MangoHud 节点据此把帧率与图形 API 写进共享映射，宿主这边负责画。
        SwitchModel androidHudModel =
                new SwitchModel.Builder(SettingKeys.ContainerDisplayAndroidHud.key(), config)
                        .setTitle(R.string.android_hud_enable)
                        .setDescription(R.string.android_hud_enable_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        add(androidHudModel);

        // container -> display -> android hud -> 分节标题（MangoHud 画的那一层）
        add(new LabelModel.Builder(SettingKeys.LabelMangohudHud.key(),
                R.string.section_mangohud_hud).create());

        // container -> display -> android hud -> mangohud 自己的 HUD
        // 与安卓侧 HUD 是两套叠加层，可以同时开。配置串那条只在它打开时可编辑；
        // 关掉时 LaunchPlan 下发 no_display=1，包装器只采集不绘制。
        SwitchModel mangohudHudModel =
                new SwitchModel.Builder(SettingKeys.ContainerDisplayMangohudHud.key(), config)
                        .setTitle(R.string.mangohud_hud)
                        .setDescription(R.string.mangohud_hud_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        mangohudHudModel.setDetailId(R.string.mangohud_hud_detail);

        // container -> display -> android hud -> mangohud 包装器
        // 只有走包装器才会预加载 EGL/OpenGL 注入；纯 OpenGL 驱动靠它把帧交给
        // WINFUSION_HUD 节点。画不画 MangoHud 自己的 HUD 由上面那个开关决定。
        SwitchModel mangohudWrapperModel =
                new SwitchModel.Builder(SettingKeys.ContainerDisplayMangohudWrapper.key(), config)
                        .setTitle(R.string.mangohud_wrapper)
                        .setDescription(R.string.mangohud_wrapper_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        // 启动方式与 EGL 注入这套机制不适合铺在列表上，收进详情。
        mangohudWrapperModel.setDetailId(R.string.mangohud_wrapper_detail);
        add(mangohudWrapperModel);

        // 只有标题：这一行就是个配置串输入框，当前值本身就显示在详情位上，
        // 再挂一段说明纯属占用行高。
        TextModel mangohudConfigModel =
                new TextModel.Builder(SettingKeys.ContainerDisplayMangohudConfig.key(), config)
                        .setTitle(R.string.mangohud_config)
                        .setFlags(FLAG_DETAIL)
                        .setEditable(true)
                        .setDefaultSource(sourceType)
                        .create();
        Runnable refreshMangohudConfigEnabled = () ->
                mangohudConfigModel.setDisabled(!mangohudHudModel.getValue().getAsBool());
        mangohudHudModel.setAfterValueChange(refreshMangohudConfigEnabled);
        refreshMangohudConfigEnabled.run();
        add(mangohudHudModel);
        add(mangohudConfigModel);

        // container -> display -> android hud -> 显示哪些项
        MultiSelectModel hudItemsModel =
                new MultiSelectModel.Builder(SettingKeys.ContainerDisplayAndroidHudItems.key(), config)
                        .setTitle(R.string.android_hud_items)
                        .setDescription(R.string.android_hud_items_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNames(ANDROID_HUD_ITEM_NAMES)
                        .setChoiceValues(ANDROID_HUD_ITEM_VALUES)
                        .setSimpleMode(true)
                        .setDefaultSource(sourceType)
                        .create();
        add(hudItemsModel);

        // container -> display -> android hud -> 布局样式
        SingleChoiceModel hudStyleModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerDisplayAndroidHudStyle.key(), config)
                        .setTitle(R.string.android_hud_style)
                        .setDescription(R.string.android_hud_style_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.androidHudStyleNames)
                        .setChoiceValuesId(R.array.androidHudStyleValues)
                        .setDefaultSource(sourceType)
                        .create();
        add(hudStyleModel);

        // container -> display -> android hud -> 背景不透明度
        SliderModel hudBgAlphaModel =
                new SliderModel.Builder(SettingKeys.ContainerDisplayAndroidHudBgAlpha.key(), config)
                        .setTitle(R.string.android_hud_bg_alpha)
                        .setDescription(R.string.android_hud_bg_alpha_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(0)
                        .setValueTo(100)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .setDefaultSource(sourceType)
                        .create();
        add(hudBgAlphaModel);

        // container -> display -> android hud -> 标签颜色（三级页入口）
        GroupModel hudLabelColorsModel =
                new GroupModel.Builder(SettingKeys.ContainerDisplayAndroidHudLabelColors.key())
                        .setTitle(R.string.android_hud_label_colors)
                        .setDescription(R.string.android_hud_label_colors_description)
                        .setFlags(FLAG_DETAIL)
                        .setChildrenKeys(
                                SettingKeys.ContainerDisplayAndroidHudLabelCpuColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelGpuColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelRamColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelFpsColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelApiColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelBatteryColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelTempColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudLabelTimeColor.key()
                        )
                        .create();
        add(hudLabelColorsModel);

        // container -> display -> android hud -> 内容颜色（三级页入口）
        GroupModel hudValueColorsModel =
                new GroupModel.Builder(SettingKeys.ContainerDisplayAndroidHudValueColors.key())
                        .setTitle(R.string.android_hud_value_colors)
                        .setDescription(R.string.android_hud_value_colors_description)
                        .setFlags(FLAG_DETAIL)
                        .setChildrenKeys(
                                SettingKeys.ContainerDisplayAndroidHudValueCpuColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueGpuColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueRamColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueFpsColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueApiColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueBatteryColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueTempColor.key(),
                                SettingKeys.ContainerDisplayAndroidHudValueTimeColor.key()
                        )
                        .create();
        add(hudValueColorsModel);

        // 总开关统管这一组：关掉时把显示项 / 样式 / 背景 / 两组颜色入口全部置灰。
        // 用置灰而不是隐藏 —— 隐藏会让人以为设置被清掉了（AGENTS §7.2）。
        // 预览不参与：它本身就是调参数时对着看的，关掉总开关看不出配色也没意义。
        BaseModel[] hostHudDetails = {hudItemsModel, hudStyleModel, hudBgAlphaModel,
                hudLabelColorsModel, hudValueColorsModel};
        Runnable refreshHostHudEnabled = () -> {
            boolean enabled = androidHudModel.getValue().getAsBool();
            for (BaseModel detail : hostHudDetails)
                detail.setDisabled(!enabled);
        };
        androidHudModel.setAfterValueChange(refreshHostHudEnabled);
        refreshHostHudEnabled.run();

        // 两个三级页里的具体颜色项（放在这里，不进二级页的 children）
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelCpuColor, R.string.android_hud_color_cpu_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelGpuColor, R.string.android_hud_color_gpu_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelRamColor, R.string.android_hud_color_ram_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelFpsColor, R.string.android_hud_color_fps_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelApiColor, R.string.android_hud_color_api_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelBatteryColor, R.string.android_hud_color_battery_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelTempColor, R.string.android_hud_color_temp_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudLabelTimeColor, R.string.android_hud_color_time_label);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueCpuColor, R.string.android_hud_color_cpu_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueGpuColor, R.string.android_hud_color_gpu_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueRamColor, R.string.android_hud_color_ram_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueFpsColor, R.string.android_hud_color_fps_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueApiColor, R.string.android_hud_color_api_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueBatteryColor, R.string.android_hud_color_battery_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueTempColor, R.string.android_hud_color_temp_value);
        addColorItem(SettingKeys.ContainerDisplayAndroidHudValueTimeColor, R.string.android_hud_color_time_value);

        // container -> display -> android hud -> 预览块
        add(
                new HudPreviewModel.Builder(SettingKeys.ContainerDisplayAndroidHudPreview.key(),
                        config, sourceType)
                        .create()
        );

        // container -> input
        GroupModel inputModel = new GroupModel.Builder(SettingKeys.ContainerInput.key())
                .setIcon(R.drawable.ic_gamepad)
                .setTitle(R.string.container_input)
                .setDescription(R.string.container_input_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.LabelOverlayProfiles.key(),
                        SettingKeys.ContainerInputRumble.key(),
                        SettingKeys.ContainerInputGamepadApi.key(),
                        SettingKeys.ContainerInputStickCalibration.key(),
                        SettingKeys.ActionResetStickCalibration.key()
                )
                .create();
        inputModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(inputModel);

        // container -> input -> custom overlay profiles (编辑虚拟控件)
        Bundle overlayArgs = new Bundle();
        overlayArgs.putString("mode", buildType.name());
        overlayArgs.putString("uuid", uuid);
        ActionModel overlayModel = new ActionModel.Builder(SettingKeys.LabelOverlayProfiles.key())
                .setIcon(R.drawable.ic_gamepad)
                .setTitle(R.string.controls_overlay)
                .setDescription(R.string.cusom_overlay_description)
                .setFlags(FLAG_NORMAL)
                .setActions(new FragmentAction(R.id.nav_overlay_profiles, overlayArgs))
                .create();
        overlayModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(overlayModel);

        // container -> input -> rumble
        // 管的是手机振动器，与容器内的设备参数无关，所以是个普通开关（同「屏幕常亮」）。
        add(
                new SwitchModel.Builder(SettingKeys.ContainerInputRumble.key(), config)
                        .setTitle(R.string.container_input_rumble)
                        .setDescription(R.string.container_input_rumble_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> input -> gamepad api
        // 以前只能改环境变量 WINFUSION_GAMEPAD_API，藏在一行文本里、还得记住四个合法值。
        // 这里给它一个正常的单选：wine 侧 wf_gamepad_api_enabled() 只认那一个变量名，
        // 启动时由 Launcher 按这个值注入（见 SettingWrapper.getContainerInputGamepadApi）。
        SingleChoiceModel gamepadApiModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerInputGamepadApi.key(), config)
                        .setTitle(R.string.container_input_gamepad_api)
                        .setDescription(R.string.container_input_gamepad_api_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.gamepadApiNames)
                        .setChoiceValuesId(R.array.gamepadApiValues)
                        .setDefaultSource(sourceType)
                        .create();
        gamepadApiModel.setDetailId(R.string.container_input_gamepad_api_detail);
        add(gamepadApiModel);

        // container -> input -> stick calibration
        // 手柄不是每个都能推满量程：机械限位、固件余量、磨损都会让满推只到 0.8~0.95。
        // 默认关（如实转发，joy.cpl 里小球挨不到边是正常现象），打开后按观测到的最大
        // 模长把摇杆拉到满量程 —— 具体学习和上限都在 AndroidGameControllerRouter 里。
        SwitchModel stickCalibrationModel =
                new SwitchModel.Builder(SettingKeys.ContainerInputStickCalibration.key(), config)
                        .setTitle(R.string.container_input_stick_calibration)
                        .setDescription(R.string.container_input_stick_calibration_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        stickCalibrationModel.setDetailId(R.string.container_input_stick_calibration_detail);
        add(stickCalibrationModel);

        // container -> input -> reset stick calibration
        // 纯动作项：校准结果存在 ContainerInputStickRange 里，换手柄或学歪了要能清掉。
        add(
                new ActionModel.Builder(SettingKeys.ActionResetStickCalibration.key())
                        .setTitle(R.string.container_input_stick_reset)
                        .setDescription(R.string.container_input_stick_reset_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(this::resetStickCalibration))
                        .create()
        );

        // container -> network
        // 容器里看到的网卡身份。不做这一层的话，Windows 侧是 wlan0 这种一眼假的接口名，
        // WMI 还会报 QEMU 的 e1000 加 "The Wine Project"。
        GroupModel networkModel = new GroupModel.Builder(SettingKeys.ContainerNetwork.key())
                .setIcon(R.drawable.ic_rss_feed)
                .setTitle(R.string.network)
                .setDescription(R.string.container_network_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.ContainerNetworkSpoof.key(),
                        SettingKeys.ContainerNetworkPreset.key(),
                        SettingKeys.ContainerNetworkMac.key()
                )
                .create();
        networkModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(networkModel);

        // container -> network -> spoof
        add(
                new SwitchModel.Builder(SettingKeys.ContainerNetworkSpoof.key(), config)
                        .setTitle(R.string.nic_spoof)
                        .setDescription(R.string.nic_spoof_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> network -> preset
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerNetworkPreset.key(), config)
                        .setTitle(R.string.nic_preset)
                        .setDescription(R.string.nic_preset_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.nicPresetNames)
                        .setChoiceValuesId(R.array.nicPresetValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> network -> mac
        add(
                new TextModel.Builder(SettingKeys.ContainerNetworkMac.key(), config)
                        .setTitle(R.string.nic_mac)
                        .setDescription(R.string.nic_mac_description)
                        .setFlags(FLAG_DETAIL)
                        .setEditable(true)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> wine -> services level
        //
        // 改的是 system.reg 里整张服务表的 Start 值，真正写入在启动流程里
        // （WineConfigure#applyServicesLevel），这里只存用户的选择。
        //
        // 必须用 FLAG_DETAIL：服务档位是一个没有子项的选项，唯一能看出当前选的是哪一档
        // 就是标题下面那行当前值（同「驱动类型」）。用 FLAG_NORMAL 会少掉
        // FLAG_SHOW_DETAILS，界面只剩标题与描述，看不出选了「正常」还是「精简」。
        SingleChoiceModel servicesLevelModel = new SingleChoiceModel.Builder(
                SettingKeys.ContainerServicesLevel.key(), config)
                .setTitle(R.string.services_level)
                .setDescription(R.string.services_level_description)
                .setFlags(FLAG_DETAIL)
                .setChoiceNamesId(R.array.servicesLevelNames)
                .setChoiceValuesId(R.array.servicesLevelValues)
                .setDefaultSource(sourceType)
                .create();
        // 具体关了哪些服务、代价是什么，收进详情：列表上只留一句「默认一个都不动」。
        servicesLevelModel.setDetailId(R.string.services_level_detail);
        add(servicesLevelModel);

        // container -> wine -> sync
        // 同步方式决定启动时注入 WINEESYNC / WINENTSYNC 还是两者都不写。
        SingleChoiceModel wineSyncModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerWineSync.key(), config)
                        .setTitle(R.string.wine_sync)
                        .setDescription(R.string.wine_sync_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wineSyncNames)
                        .setChoiceValuesId(R.array.wineSyncValues)
                        .setDefaultSource(sourceType)
                        .create();
        wineSyncModel.setDetailId(R.string.wine_sync_detail);
        add(wineSyncModel);

        // container -> audio
        GroupModel audioModel = new GroupModel.Builder(SettingKeys.ContainerAudio.key())
                .setIcon(R.drawable.ic_tune)
                .setTitle(R.string.audio)
                .setDescription(R.string.container_audio_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        // 「声音设置」收 PulseAudio / AAudio 那一组；MIDI 单独一块，
                        // 由 LabelMIDI 自带标题。
                        SettingKeys.LabelAudioSound.key(),
                        SettingKeys.ContainerAudioPath.key(),
                        SettingKeys.ContainerAudioBackend.key(),
                        SettingKeys.ContainerAudioVolumeGain.key(),
                        SettingKeys.ContainerAudioLatency.key(),
                        SettingKeys.LabelMIDI.key(),
                        SettingKeys.LabelMIDISoundfontList.key(),
                        SettingKeys.ContainerAudioMIDIVolumeGain.key(),
                        SettingKeys.ContainerAudioMIDIDriver.key()
                )
                .create();
        audioModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(audioModel);

        // container -> audio -> 分组标题
        add(new LabelModel.Builder(SettingKeys.LabelAudioSound.key(),
                R.string.section_audio_sound).create());

        // container -> audio -> path (PulseAudio 守护进程 / AAudio 直通)
        // 这一项决定"谁去碰设备"：选 pulse 就起守护进程，下面那个后端项才有意义；
        // 选 aaudio 就不起守护进程，Wine 走 wineaaudio.drv，缓冲直接交给设备。
        SingleChoiceModel containerAudioPathModel = new SingleChoiceModel.Builder(SettingKeys.ContainerAudioPath.key(), config)
                        .setTitle(R.string.audio_path)
                        .setDescription(R.string.audio_path_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.audioPathNames)
                        .setChoiceValuesId(R.array.audioPathValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioPathModel.setDetailId(R.string.audio_path_detail);
        add(containerAudioPathModel);

        // container -> audio -> backend
        SingleChoiceModel containerAudioBackendModel = new SingleChoiceModel.Builder(SettingKeys.ContainerAudioBackend.key(), config)
                        .setTitle(R.string.audio_backend)
                        .setDescription(R.string.audio_backend_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.audioBackendNames)
                        .setChoiceValuesId(R.array.audioBackendValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioBackendModel.setDetailId(R.string.audio_backend_detail);
        add(containerAudioBackendModel);

        // container -> audio -> volume gain
        SliderModel containerAudioVolumeGainModel = new SliderModel.Builder(SettingKeys.ContainerAudioVolumeGain.key(), config)
                        .setTitle(R.string.audio_volume_gain)
                        .setDescription(R.string.audio_volume_gain_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(0)
                        .setValueTo(100)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioVolumeGainModel.setDetailId(R.string.audio_volume_gain_detail);
        add(containerAudioVolumeGainModel);

        // container -> audio -> pulse latency
        // PULSE_LATENCY_MSEC：libpulse 客户端侧的缓冲时长，直接决定 winepulse 那次流
        // 请求的 tlength。这个参数历来只能靠环境变量设，现在给个滑块。
        // 下限 4ms：再小 libpulse 会把它抬回守护进程的最小请求量，调了也白调；
        // 上限 200ms 足够压住最挑剔的设备，步长 1ms 便于对着听感微调。
        SliderModel containerAudioLatencyModel = new SliderModel.Builder(SettingKeys.ContainerAudioLatency.key(), config)
                        .setTitle(R.string.audio_latency)
                        .setDescription(R.string.audio_latency_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(4)
                        .setValueTo(200)
                        .setValueStep(1)
                        .setDetailsFormatter(millisFormatter)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioLatencyModel.setDetailId(R.string.audio_latency_detail);
        add(containerAudioLatencyModel);

        // container -> audio -> label midi
        add(
                new LabelModel.Builder(SettingKeys.LabelMIDI.key(), R.string.midi)
                        .create()
        );

        // container -> audio -> which midi soundfonts to load
        // 容器只决定「加载哪几个」：勾一个＝只用它（隔离），勾几个＝一起加载
        // （GM 主库 + GS 变体包这类组合要用）。音色库文件本身的导入/删除在设置主页的
        // 「MIDI 音色库管理」里 —— 那是全局的事，跟具体容器无关，没必要在这里再来一份。
        ActionModel soundfontListModel =
                new ActionModel.Builder(SettingKeys.LabelMIDISoundfontList.key())
                        .setTitle(R.string.midi_soundfonts)
                        .setDescription(R.string.midi_soundfonts_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerAudioMIDISoundFont.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(soundfontListFormatter)
                        .setActions(new ExecuteAction(soundfontSelectRequest))
                        .create();
        soundfontListModel.setDetailId(R.string.midi_soundfonts_detail);
        add(soundfontListModel);

        // container -> audio -> midi volume gain
        SliderModel containerAudioMIDIVolumeGainModel = new SliderModel.Builder(SettingKeys.ContainerAudioMIDIVolumeGain.key(), config)
                        .setTitle(R.string.midi_volume_gain)
                        .setDescription(R.string.audio_midi_volume_gain_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(0)
                        .setValueTo(100)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioMIDIVolumeGainModel.setDetailId(R.string.audio_midi_volume_gain_detail);
        add(containerAudioMIDIVolumeGainModel);

        // container -> audio -> midi synthesizer audio driver
        // auto 表示不注入 WINE_MIDI_AUDIO_DRIVER，交给 Wine 侧按内置候选链挑；
        // 选了某个驱动就只用它，建不出来时合成器端口不出现（不回落到别的驱动）。
        AutoTextModel containerAudioMIDIDriverModel = new AutoTextModel.Builder(SettingKeys.ContainerAudioMIDIDriver.key(), config)
                        .setTitle(R.string.midi_audio_driver)
                        .setDescription(R.string.midi_audio_driver_description)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(midiDriverTextChecker)
                        .setAutoNamesId(R.array.midiDriverNames)
                        .setAutoValuesId(R.array.midiDriverValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerAudioMIDIDriverModel.setDetailId(R.string.midi_audio_driver_detail);
        add(containerAudioMIDIDriverModel);

        // container -> graphics
        //
        // 驱动相关的前几行按「驱动类型」成套替换，所以交给动态提供者（切换驱动类型后
        // 当场重新组装，不必等设置页 resume）：
        //   mesa        驱动类型 + 整包版本（turnip 与 zink 同包，拆不开）+ OpenGL（只读 zink）
        //   wrapper     驱动类型 + Vulkan（锁定）+ OpenGL（zink / kgsl 可选）
        //   adrenotools 驱动类型 + Adrenotools 驱动（可选）+ OpenGL（zink / kgsl 可选）
        // DirectX 封装与显卡伪装与驱动类型无关，三种界面都跟在后面。
        //
        // 注意：三种界面的行都是 modelMap 里的同一个模型，所以每一项都必须无条件 add。
        // 例如 adrenotools 那一项在 mesa 界面下不出现，但模型仍要在 modelMap 里，
        // 否则用户切到 adrenotools 类型时会直接抛 Model not found。
        GroupModel graphicsModel = new GroupModel.Builder(SettingKeys.ContainerGraphics.key())
                .setIcon(R.drawable.ic_gpu)
                .setTitle(R.string.graphics)
                .setDescription(R.string.container_graphics_description)
                .setFlags(FLAG_NORMAL)
                .create();
        graphicsModel.setChildrenKeysProvider(() -> {
            SettingWrapper wrapper = new SettingWrapper(config);
            return buildGraphicsChildren(
                    wrapper.getContainerGraphicsDriverType(),
                    wrapper.getContainerGraphicsDirectXType());
        });
        graphicsModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(graphicsModel);

        // container -> graphics -> driver type（三种界面共有的一行）
        // 先把类型落盘：这个键是后加的，老容器里没有它，读出来是空串。空串在
        // 「单选摘要」里匹配不到任何选项名，那一行就只剩标题、看不到当前选的是哪个
        // （选择框里的勾选也会错位到第一项）。按 Vulkan 现值推导一次并写回，
        // 以后都走正常取值。
        ensureGraphicsDriverTypeStored(config, sourceType);
        SingleChoiceModel driverTypeModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsDriverType.key(), config)
                        .setTitle(R.string.driver_type)
                        .setDescription(R.string.driver_type_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.driverTypeNames)
                        .setChoiceValuesId(R.array.driverTypeValues)
                        .setDefaultSource(sourceType)
                        .setRebuildPageOnChange(true)
                        .create();
        // 换类型后 Vulkan 字段必须落在该类型的合法取值上，否则下一页会显示错：
        //   mesa        需要是一个真实的 Mesa 包版本，否则「整包版本」那行会显示成
        //               包装层 / adrenotools 一类的内部标记；
        //   wrapper     固定写包装层标记；
        //   adrenotools 驱动 id 单独存，Vulkan 字段保持包装层标记（走同一条加载链路）。
        driverTypeModel.setAfterValueChange(
                () -> normalizeGraphicsDriverFields(config, sourceType));
        add(driverTypeModel);

        // container -> graphics -> 分组标题
        //
        // 图形页由「图形驱动」「DirectX」「设备伪装」三块组成，每块一行标题。
        // 标题行不是卡片，夹在两块卡片之间，卡片靠圆角收口自然分成三段。
        add(new LabelModel.Builder(SettingKeys.LabelGraphicsDriver.key(),
                R.string.section_graphics_driver).create());
        add(new LabelModel.Builder(SettingKeys.LabelGraphicsVulkanPlugins.key(),
                R.string.section_graphics_vulkan_plugins).create());
        add(new LabelModel.Builder(SettingKeys.LabelGraphicsDirectX.key(),
                R.string.section_graphics_directx).create());
        add(new LabelModel.Builder(SettingKeys.LabelGraphicsSpoof.key(),
                R.string.section_graphics_spoof).create());

        // 保留这个模型是因为 SettingKeys 里还在用它，删掉会让「键存在但没有模型」
        // 的关系反过来。它不出现在图形页的行列表里。
        add(
                new LabelModel.Builder(SettingKeys.LabelVulkan.key(), R.string.mesa)
                        .create()
        );

        // mesa 类型下的「整包版本」入口：列的本来就是 Mesa 驱动包，复用这一行。
        add(
                new ActionModel.Builder(SettingKeys.LabelVulkanChoose.key())
                        .setTitle(R.string.choose_mesa_version)
                        .setDescription(R.string.graphics_mesa_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerGraphicsDriverVulkan.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(vulkanDriverFormatter)
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.Vulkan_Driver.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> graphics -> Adrenotools 驱动（wrapper 类型下的 Vulkan 入口）
        // 包装层不生成 ICD，底层驱动由它自己 dlopen：这一项为空时直接调用系统的
        // libvulkan.so（「不使用」），非空则 hook 指定的 adrenotools 驱动。
        // 所以它占的就是 wrapper 界面里「Vulkan 驱动」那一行的位置，两种状态都在这行表达。
        //
        // 「加不加」由 buildGraphicsChildren 按类型决定；模型本身必须无条件注册，
        // 否则切到 wrapper 类型时 modelMap 里找不到这个键。
        add(
                new ActionModel.Builder(SettingKeys.LabelVulkanAdrenoToolsChoose.key())
                        .setTitle(R.string.vulkan_adrenotools_driver)
                        .setDescription(R.string.vulkan_adrenotools_driver_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(
                                        SettingKeys.ContainerGraphicsAdrenoToolsDriver.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(adrenoToolsFormatter)
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.AdrenoTools.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> graphics -> opengl driver
        //
        // 两种类型下这一行的含义不同，由 buildGraphicsChildren 决定显示哪一个：
        //   wrapper 单选 zink / kgsl。rootfs 自带的 Mesa 两个后端都有，用户按需选；
        //   mesa    只读展示。OpenGL 固定 zink，版本跟随整包。
        // 两个模型都要无条件注册，否则切类型时 modelMap 里找不到对应的键。
        add(
                new LabelModel.Builder(SettingKeys.LabelOpenGL.key(), R.string.opengl_driver)
                        .create()
        );

        add(
                new SingleChoiceModel.Builder(SettingKeys.LabelOpenGLChoose.key(),
                        SettingKeys.ContainerGraphicsDriverOpenGLBackend.key(), config)
                        .setTitle(R.string.opengl_driver)
                        .setDescription(R.string.opengl_driver_wrapper_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.openglBackendNames)
                        .setChoiceValuesId(R.array.openglBackendValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        ActionModel openglInfoModel = new ActionModel.Builder(SettingKeys.LabelOpenGLInfo.key())
                .setTitle(R.string.opengl_driver)
                .setDescription(R.string.opengl_driver_mesa_description)
                .setFlags(FLAG_DETAIL)
                .setSubModel(
                        new SubModel.Builder(
                                SettingKeys.ContainerGraphicsDriverVulkan.key(), config)
                                .setDefaultSource(sourceType)
                                .create()
                )
                .setDetailsFormatter(openglDriverFormatter)
                .create();
        // 只读行：OpenGL 固定 zink，摘要已经说明用的是哪一份 Mesa，点击不做事。
        openglInfoModel.setOnClickInterceptor(() -> {
        });
        add(openglInfoModel);

        // container -> graphics -> Vulkan 插件（不稳定，仅 wrapper 驱动显示）
        // 三组开关对应 rootfs 里 leegao 的三个隐式层；行只在 wrapper 界面出现，
        // 启动时也只在 wrapper 驱动下注入启用变量。
        SwitchModel bcnLayerModel =
                new SwitchModel.Builder(SettingKeys.ContainerGraphicsDriverBcnLayer.key(), config)
                        .setTitle(R.string.graphics_bcn_layer)
                        .setDescription(R.string.graphics_bcn_layer_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        bcnLayerModel.setDetailId(R.string.graphics_bcn_layer_detail);
        add(bcnLayerModel);

        SwitchModel maliCompatLayerModel =
                new SwitchModel.Builder(
                        SettingKeys.ContainerGraphicsDriverMaliCompatLayer.key(), config)
                        .setTitle(R.string.graphics_mali_compat_layer)
                        .setDescription(R.string.graphics_mali_compat_layer_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        maliCompatLayerModel.setDetailId(R.string.graphics_mali_compat_layer_detail);
        add(maliCompatLayerModel);

        SwitchModel descriptorBufferLayerModel =
                new SwitchModel.Builder(
                        SettingKeys.ContainerGraphicsDriverDescriptorBufferLayer.key(), config)
                        .setTitle(R.string.graphics_descriptor_buffer_layer)
                        .setDescription(R.string.graphics_descriptor_buffer_layer_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        descriptorBufferLayerModel.setDetailId(R.string.graphics_descriptor_buffer_layer_detail);
        add(descriptorBufferLayerModel);

        // container -> graphics -> DirectX 封装类型
        //
        // 与「驱动类型」平行的第二组选择：决定 DirectX 侧出现哪些行。
        //   dxvk    → 下面两行（DX 8-11 / DX 12）各有一个版本入口
        //   wined3d → 不出现任何封装行
        // 切换后重建页面（和驱动类型一样），行数会随之变化。
        SingleChoiceModel directXTypeModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsDirectXType.key(), config)
                        .setTitle(R.string.directx_type)
                        .setDescription(R.string.directx_type_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.directXTypeNames)
                        .setChoiceValuesId(R.array.directXTypeValues)
                        .setDefaultSource(sourceType)
                        .setRebuildPageOnChange(true)
                        .create();
        add(directXTypeModel);

        // container -> graphics -> choose directx8_11 wrapper
        add(
                new ActionModel.Builder(SettingKeys.LabelDirectXWrapper8_11Choose.key())
                        .setTitle(R.string.choose_directx_8_11_wrapper)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerGraphicsDirectXWrapper8_11.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(dxWrapperFormatter)
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.DirectX_8_to_11.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> graphics -> choose directx12 wrapper
        add(
                new ActionModel.Builder(SettingKeys.LabelDirectXWrapper12Choose.key())
                        .setTitle(R.string.choose_directx_12_wrapper)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerGraphicsDirectXWrapper12.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(dxWrapperFormatter)
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.DirectX_12.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> graphics -> 三个「设置」入口（点进去是各自的设置页）
        // 版本行只负责选包；这里是那一层自己的次要运行时选项。DirectDraw 封装是
        // 独立的主设置，放在 DirectX 分组顶层，不塞进这些子页。
        GroupModel dxvkSettingsModel =
                new GroupModel.Builder(SettingKeys.LabelDirectXWrapper8_11Settings.key())
                        .setTitle(R.string.dxvk_settings)
                        .setFlags(FLAG_DETAIL)
                        .create();
        dxvkSettingsModel.setChildrenKeysProvider(() -> new String[]{
                SettingKeys.ContainerGraphicsDxvkFrameRate.key(),
                SettingKeys.ContainerGraphicsDxvkMaxDeviceMemory.key(),
                SettingKeys.ContainerGraphicsDxvkMaxFrameLatency.key(),
                SettingKeys.ContainerGraphicsDxvkHideGpu.key()
        });
        add(dxvkSettingsModel);

        GroupModel vkd3dSettingsModel =
                new GroupModel.Builder(SettingKeys.LabelDirectXWrapper12Settings.key())
                        .setTitle(R.string.vkd3d_settings)
                        .setFlags(FLAG_DETAIL)
                        .create();
        vkd3dSettingsModel.setChildrenKeysProvider(() -> new String[]{
                SettingKeys.ContainerGraphicsVkd3dFeatureLevel.key(),
                SettingKeys.ContainerGraphicsVkd3dFrameRate.key(),
                SettingKeys.ContainerGraphicsVkd3dPresentMode.key()
        });
        add(vkd3dSettingsModel);

        GroupModel wined3dSettingsModel =
                new GroupModel.Builder(SettingKeys.LabelWined3dSettings.key())
                        .setTitle(R.string.wined3d_settings)
                        .setFlags(FLAG_DETAIL)
                        .create();
        wined3dSettingsModel.setChildrenKeysProvider(() -> new String[]{
                SettingKeys.ContainerGraphicsWined3dMaxShaderModel.key(),
                SettingKeys.ContainerGraphicsWined3dSampleCount.key(),
                SettingKeys.ContainerGraphicsWined3dFfpHlsl.key()
        });
        add(wined3dSettingsModel);

        // 子页里的实际设置项与 DirectX 分组顶层的 DirectDraw 封装。无论当前是哪个主体
        // 都要在 modelMap 里，否则切到另一个主体再进子页会抛 Model not found。
        SingleChoiceModel ddrawWrapperModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsDdrawWrapper.key(), config)
                        .setTitle(R.string.ddraw_wrapper)
                        .setDescription(R.string.ddraw_wrapper_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.ddrawWrapperNames)
                        .setChoiceValuesId(R.array.ddrawWrapperValues)
                        .setDefaultSource(sourceType)
                        .create();
        ddrawWrapperModel.setDetailId(R.string.ddraw_wrapper_detail);
        add(ddrawWrapperModel);

        SingleChoiceModel vkd3dFeatureLevelModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsVkd3dFeatureLevel.key(), config)
                        .setTitle(R.string.vkd3d_feature_level)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.vkd3dFeatureLevelNames)
                        .setChoiceValuesId(R.array.vkd3dFeatureLevelValues)
                        .setDefaultSource(sourceType)
                        .create();
        vkd3dFeatureLevelModel.setDetailId(R.string.vkd3d_feature_level_detail);
        add(vkd3dFeatureLevelModel);

        // 帧率上限：形态与「显示 -> 刷新率」一致（预设 + 可手输），0 表示不限制。
        AutoTextModel vkd3dFrameRateModel =
                new AutoTextModel.Builder(SettingKeys.ContainerGraphicsVkd3dFrameRate.key(), config)
                        .setTitle(R.string.vkd3d_frame_rate)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(vkd3dFrameRateTextChecker)
                        .setAutoNamesId(R.array.vkd3dFrameRateNames)
                        .setAutoValuesId(R.array.vkd3dFrameRateValues)
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        .setDetailsFormatter(element -> {
                            ConfigPrimitive primitive = element.getAsConfigPrimitive();
                            if (!primitive.isInt())
                                return primitive.toString();
                            int fps = primitive.getAsInt();
                            return fps == 0
                                    ? context.getString(R.string.vkd3d_frame_rate_unlimited)
                                    : fps + " fps";
                        })
                        .setDefaultSource(sourceType)
                        .create();
        vkd3dFrameRateModel.setDetailId(R.string.vkd3d_frame_rate_detail);
        add(vkd3dFrameRateModel);

        // 以下四项写进前缀的 dxvk.conf，由 DxvkConfig 统一生成，与伪装共用同一个文件。
        AutoTextModel dxvkFrameRateModel =
                new AutoTextModel.Builder(SettingKeys.ContainerGraphicsDxvkFrameRate.key(), config)
                        .setTitle(R.string.dxvk_frame_rate)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(rangeTextChecker(1, 240))
                        .setAutoNamesId(R.array.vkd3dFrameRateNames)
                        .setAutoValuesId(R.array.vkd3dFrameRateValues)
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        .setDetailsFormatter(element -> numberDetail(element,
                                R.string.vkd3d_frame_rate_unlimited, " fps"))
                        .setDefaultSource(sourceType)
                        .create();
        dxvkFrameRateModel.setDetailId(R.string.dxvk_frame_rate_detail);
        add(dxvkFrameRateModel);

        AutoTextModel dxvkDeviceMemoryModel =
                new AutoTextModel.Builder(SettingKeys.ContainerGraphicsDxvkMaxDeviceMemory.key(), config)
                        .setTitle(R.string.dxvk_device_memory)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(rangeTextChecker(128, 16384))
                        .setAutoNamesId(R.array.dxvkDeviceMemoryNames)
                        .setAutoValuesId(R.array.dxvkDeviceMemoryValues)
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        .setDetailsFormatter(element -> numberDetail(element,
                                R.string.unlimited, " MiB"))
                        .setDefaultSource(sourceType)
                        .create();
        dxvkDeviceMemoryModel.setDetailId(R.string.dxvk_device_memory_detail);
        add(dxvkDeviceMemoryModel);

        AutoTextModel dxvkFrameLatencyModel =
                new AutoTextModel.Builder(SettingKeys.ContainerGraphicsDxvkMaxFrameLatency.key(), config)
                        .setTitle(R.string.dxvk_frame_latency)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(rangeTextChecker(1, 16))
                        .setAutoNamesId(R.array.dxvkFrameLatencyNames)
                        .setAutoValuesId(R.array.dxvkFrameLatencyValues)
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        .setDetailsFormatter(element -> numberDetail(element,
                                R.string.unlimited, ""))
                        .setDefaultSource(sourceType)
                        .create();
        dxvkFrameLatencyModel.setDetailId(R.string.dxvk_frame_latency_detail);
        add(dxvkFrameLatencyModel);

        SingleChoiceModel dxvkHideGpuModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsDxvkHideGpu.key(), config)
                        .setTitle(R.string.dxvk_hide_gpu)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.dxvkHideGpuNames)
                        .setChoiceValuesId(R.array.dxvkHideGpuValues)
                        .setDefaultSource(sourceType)
                        .create();
        dxvkHideGpuModel.setDetailId(R.string.dxvk_hide_gpu_detail);
        add(dxvkHideGpuModel);

        // 以下三项写注册表 SoftwareWineDirect3D，只对 wined3d 生效。
        SingleChoiceModel wined3dShaderModel =
                new SingleChoiceModel.Builder(
                        SettingKeys.ContainerGraphicsWined3dMaxShaderModel.key(), config)
                        .setTitle(R.string.wined3d_shader_model)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dShaderModelNames)
                        .setChoiceValuesId(R.array.wined3dShaderModelValues)
                        .setDefaultSource(sourceType)
                        .create();
        wined3dShaderModel.setDetailId(R.string.wined3d_shader_model_detail);
        add(wined3dShaderModel);

        SingleChoiceModel wined3dSampleCount =
                new SingleChoiceModel.Builder(
                        SettingKeys.ContainerGraphicsWined3dSampleCount.key(), config)
                        .setTitle(R.string.wined3d_sample_count)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dSampleCountNames)
                        .setChoiceValuesId(R.array.wined3dSampleCountValues)
                        .setDefaultSource(sourceType)
                        .create();
        wined3dSampleCount.setDetailId(R.string.wined3d_sample_count_detail);
        add(wined3dSampleCount);

        SwitchModel wined3dFfpHlsl =
                new SwitchModel.Builder(SettingKeys.ContainerGraphicsWined3dFfpHlsl.key(), config)
                        .setTitle(R.string.wined3d_ffp_hlsl)
                        .setFlags(FLAG_DETAIL)
                        .setDefaultSource(sourceType)
                        .create();
        wined3dFfpHlsl.setDetailId(R.string.wined3d_ffp_hlsl_detail);
        add(wined3dFfpHlsl);

        SingleChoiceModel vkd3dPresentModeModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsVkd3dPresentMode.key(), config)
                        .setTitle(R.string.vkd3d_present_mode)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.vkd3dPresentModeNames)
                        .setChoiceValuesId(R.array.vkd3dPresentModeValues)
                        .setDefaultSource(sourceType)
                        .create();
        vkd3dPresentModeModel.setDetailId(R.string.vkd3d_present_mode_detail);
        add(vkd3dPresentModeModel);

        // container -> graphics -> gpu spoof
        // 容器里是移动 GPU，不少程序会因此按最低画质或兼容路径走；装成一块桌面卡就是为了让
        // 它们按正常设备对待。关掉这档时如实报真实设备，排查图形问题时需要它。
        SwitchModel gpuSpoofModel =
                new SwitchModel.Builder(SettingKeys.ContainerGraphicsGpuSpoof.key(), config)
                        .setTitle(R.string.gpu_spoof)
                        .setDescription(R.string.gpu_spoof_description)
                        .setFlags(FLAG_NORMAL)
                        .setDefaultSource(sourceType)
                        .create();
        // 型号卡跟着总开关的启用状态走；setValue 与 resetToDefault 都会触发这里。
        gpuSpoofModel.setAfterValueChange(() -> {
            BaseModel preset = modelMap.get(SettingKeys.ContainerGraphicsGpuPreset.key());
            if (preset != null)
                preset.setDisabled(!gpuSpoofModel.getValue().getAsBool());
        });
        add(gpuSpoofModel);

        // container -> graphics -> gpu preset
        // 型号表就是 wine 自己的显卡表（assets/builtin/gpu_presets.json），名称是表里的设备
        // 描述，值是 vid:did。必须是表里真实存在的一对，wined3d 查不到会忽略这次覆盖。
        List<WfGpuPreset> gpuPresets = WfGpuPreset.all(context);
        String[] gpuNames = new String[gpuPresets.size()];
        String[] gpuCodes = new String[gpuPresets.size()];
        for (int i = 0; i < gpuPresets.size(); i++) {
            gpuNames[i] = gpuPresets.get(i).name();
            gpuCodes[i] = gpuPresets.get(i).code();
        }
        SingleChoiceModel gpuPresetModel =
                new SingleChoiceModel.Builder(SettingKeys.ContainerGraphicsGpuPreset.key(), config)
                        .setTitle(R.string.gpu_preset)
                        .setDescription(R.string.gpu_preset_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNames(gpuNames)
                        .setChoiceValues(gpuCodes)
                        .setDefaultSource(sourceType)
                        .create();
        // 关掉伪装时型号卡置灰但保留：隐藏会让人以为型号被清掉，重开时还得重选。
        gpuPresetModel.setDisabled(!new SettingWrapper(config).getContainerGraphicsGpuSpoof());
        add(gpuPresetModel);

        // container -> registry
        // 凡是直接写进前缀 user.reg 的开关都收在这一组，启动时由 WineConfigure 统一同步
        // （见 applyRuntimeSettings）。以前这些项散在「图形」「Wine」「输入」三处，看着像分别改
        // 图形栈、Wine 本体和输入栈，实际改的全是注册表里的几行。
        GroupModel registryModel = new GroupModel.Builder(SettingKeys.ContainerRegistry.key())
                .setIcon(R.drawable.ic_registry)
                .setTitle(R.string.registry_settings)
                .setDescription(R.string.registry_settings_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.ContainerRegistryCsmt.key(),
                        SettingKeys.ContainerRegistryRenderer.key(),
                        SettingKeys.ContainerRegistryShaderBackend.key(),
                        SettingKeys.ContainerRegistryVideoMemory.key(),
                        SettingKeys.ContainerRegistryStrictShaderMath.key(),
                        SettingKeys.ContainerRegistryWindowsVersion.key(),
                        SettingKeys.ContainerRegistryMouseWarp.key(),
                        // 直接打开注册表编辑器：上面几项只是常用的几个键，
                        // 这里给个入口进完整编辑器改剩下的。
                        SettingKeys.LabelRegistryEditor.key()
                )
                .create();
        registryModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(registryModel);

        // container -> registry -> csmt
        SingleChoiceModel containerRegistryCsmtModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryCsmt.key(), config)
                        .setTitle(R.string.wined3d_csmt)
                        .setDescription(R.string.wined3d_csmt_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dCsmtNames)
                        .setChoiceValuesId(R.array.wined3dCsmtValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryCsmtModel.setDetailId(R.string.wined3d_csmt_detail);
        add(containerRegistryCsmtModel);

        // container -> registry -> renderer
        SingleChoiceModel containerRegistryRendererModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryRenderer.key(), config)
                        .setTitle(R.string.wined3d_renderer)
                        .setDescription(R.string.wined3d_renderer_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dRendererNames)
                        .setChoiceValuesId(R.array.wined3dRendererValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryRendererModel.setDetailId(R.string.wined3d_renderer_detail);
        add(containerRegistryRendererModel);

        // container -> registry -> shader backend
        SingleChoiceModel containerRegistryShaderBackendModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryShaderBackend.key(), config)
                        .setTitle(R.string.wined3d_shader_backend)
                        .setDescription(R.string.wined3d_shader_backend_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dShaderBackendNames)
                        .setChoiceValuesId(R.array.wined3dShaderBackendValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryShaderBackendModel.setDetailId(R.string.wined3d_shader_backend_detail);
        add(containerRegistryShaderBackendModel);

        // container -> registry -> video memory
        // 决定程序在 DXGI / D3D9 里看到的显存数字，不改变真实可用显存。
        AutoTextModel containerRegistryVideoMemoryModel = new AutoTextModel.Builder(SettingKeys.ContainerRegistryVideoMemory.key(), config)
                        .setTitle(R.string.wined3d_video_memory)
                        .setDescription(R.string.wined3d_video_memory_description)
                        .setFlags(FLAG_DETAIL)
                        .setTextChecker(videoMemoryTextChecker)
                        .setAutoNamesId(R.array.wined3dVideoMemoryNames)
                        .setAutoValuesId(R.array.wined3dVideoMemoryValues)
                        .setElementCreator(IntegerElementCreator.INSTANCE)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryVideoMemoryModel.setDetailId(R.string.wined3d_video_memory_detail);
        add(containerRegistryVideoMemoryModel);

        // container -> registry -> strict shader math
        SingleChoiceModel containerRegistryStrictShaderMathModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryStrictShaderMath.key(), config)
                        .setTitle(R.string.wined3d_strict_shader_math)
                        .setDescription(R.string.wined3d_strict_shader_math_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.wined3dStrictShaderMathNames)
                        .setChoiceValuesId(R.array.wined3dStrictShaderMathValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryStrictShaderMathModel.setDetailId(R.string.wined3d_strict_shader_math_detail);
        add(containerRegistryStrictShaderMathModel);

        // container -> registry -> windows version
        // 改的是程序看到的 Windows 版本，不是 Wine 本身的版本。
        SingleChoiceModel containerRegistryWindowsVersionModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryWindowsVersion.key(), config)
                        .setTitle(R.string.windows_version)
                        .setDescription(R.string.windows_version_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.windowsVersionNames)
                        .setChoiceValuesId(R.array.windowsVersionValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryWindowsVersionModel.setDetailId(R.string.windows_version_detail);
        add(containerRegistryWindowsVersionModel);

        // container -> registry -> mouse warp
        // 全屏程序里光标能不能跑出去，由 DirectInput 的 MouseWarpOverride 决定。
        SingleChoiceModel containerRegistryMouseWarpModel = new SingleChoiceModel.Builder(SettingKeys.ContainerRegistryMouseWarp.key(), config)
                        .setTitle(R.string.mouse_warp)
                        .setDescription(R.string.mouse_warp_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.mouseWarpNames)
                        .setChoiceValuesId(R.array.mouseWarpValues)
                        .setDefaultSource(sourceType)
                        .create();
        containerRegistryMouseWarpModel.setDetailId(R.string.mouse_warp_detail);
        add(containerRegistryMouseWarpModel);

        // container -> wine
        add(
                new GroupModel.Builder(SettingKeys.ContainerWine.key())
                        .setIcon(R.drawable.ic_winehq)
                        .setTitle(R.string.wine)
                        // 组卡片的描述要点名里面有哪些项：以前借的是「选择 Wine 版本」那句，
                        // 服务档位与虚拟时间从外面完全看不出来，等于藏起来了
                        .setDescription(R.string.container_wine_description)
                        .setFlags(FLAG_NORMAL)
                        .setChildrenKeys(
                                SettingKeys.LabelWineChoose.key(),
                                // 服务档位改的是 system.reg 里整张服务表的 Start 值，属于
                                // Wine 本体。放在根级时它是一行没有子项的单选，看不出当前
                                // 选的是哪一档；收进这一组后与 Wine 版本并列，语义也更准确。
                                SettingKeys.ContainerServicesLevel.key(),
                                // 虚拟时间同属 Wine 本体对外的时间，与服务档位并列。
                                SettingKeys.LabelWineTimeChoose.key(),
                                // 同步方式：WINEESYNC / WINENTSYNC 由这里统一选择。
                                SettingKeys.ContainerWineSync.key()
                        )
                        .create()
        );

        // container -> wine -> choose wine
        ActionModel wineChooseModel = new ActionModel.Builder(SettingKeys.LabelWineChoose.key())
                .setTitle(R.string.choose_wine)
                .setDescription(R.string.wine_version_description)
                .setFlags(FLAG_DETAIL)
                .setSubModel(
                        new SubModel.Builder(SettingKeys.ContainerWineVersion.key(), config)
                                .setDefaultSource(Config.SourceType.Global)
                                .create()
                )
                .create();
        wineChooseModel.setOnClickInterceptor(this::onWineChooseClick);
        add(wineChooseModel);

        // container -> wine -> virtual time
        //
        // 这里只存用户选的「目标时刻」，真正写 system.reg 在启动流程里
        // （WineConfigure#applyClockOffset）：注册表必须在 wineserver 停了之后才改，
        // 否则会被它内存里那份盖回去。行上显示的是目标时刻与它离现在多远。
        // 默认空串（不伪造）—— 这项改变程序看到的环境，与显卡伪装同规矩，不替用户开。
        ActionModel virtualTimeModel =
                new ActionModel.Builder(SettingKeys.LabelWineTimeChoose.key())
                        .setTitle(R.string.virtual_time)
                        .setDescription(R.string.virtual_time_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerTimeOffset.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setDetailsFormatter(virtualTimeFormatter)
                        .setActions(new ExecuteAction(timePickRequest))
                        .create();
        virtualTimeModel.setDetailId(R.string.virtual_time_detail);
        add(virtualTimeModel);

        // container -> box64（仅 x86_64，ARM64EC 不需要 Box64）
        if (!arm64ec) {
            add(
                    new GroupModel.Builder(SettingKeys.ContainerBox64.key())
                            .setIcon(R.drawable.ic_box64)
                            .setTitle(R.string.box64)
                            .setDescription(R.string.box64_version_description)
                            .setFlags(FLAG_NORMAL)
                            .setChildrenKeys(
                                    SettingKeys.LabelBox64Choose.key(),
                                    SettingKeys.ContainerBox64Preset.key(),
                                    SettingKeys.LabelBox64ManagePresets.key(),
                                    SettingKeys.ContainerBox64RunControlFile.key(),
                                    SettingKeys.LabelBox64ManageRunControlFiles.key()
                            )
                            .create()
            );

            // container -> box64 -> manage presets
            add(
                    new ActionModel.Builder(SettingKeys.LabelBox64ManagePresets.key())
                            .setTitle(R.string.manage_box64_presets)
                            .setDescription(R.string.manage_box64_presets_description)
                            .setFlags(FLAG_DETAIL)
                            .setActions(
                                    new ActivityAction(
                                            new Bundle(),
                                            Box64PresetEditorActivity.class
                                    )
                            )
                            .create()
            );

            // container -> box64 -> choose box64 preset
            add(createBox64PresetModel(sourceType));

            // container -> box64 -> choose box64 config file + manage entry
            add(createBox64RcModel(sourceType));
            add(createManageBox64RcModel());

            // container -> box64 -> choose box64
            add(
                    new ActionModel.Builder(SettingKeys.LabelBox64Choose.key())
                            .setTitle(R.string.choose_box64)
                            .setDescription(R.string.box64_version_description)
                            .setFlags(FLAG_DETAIL)
                            .setSubModel(
                                    new SubModel.Builder(SettingKeys.ContainerBox64Version.key(), config)
                                            .setDefaultSource(sourceType)
                                            .create()
                            )
                            .setActions(
                                    new ActivityAction(
                                            new ContentManagerActivityArgs.Builder(
                                                    getContentMode().name(),
                                                    uuid,
                                                    ContentManagerViewModel.Filter.Box64.name()
                                            ).build().toBundle(),
                                            ContentManagerActivity.class
                                    )
                            )
                            .create()
            );
        }

        // container -> 模拟设置（仅 ARM64EC）
        //
        // 一张卡、一页：两个后端开关（64 位、32 位）各自后面跟它选中那一方的行。
        // FEX 一个包同时供两层，所以它的版本/预设行整页只出现一次 —— 跟着用到它的那层走；
        // box64ec 与 wowbox64 共用同一套 Box64 预设，管理入口也只留一个，放在页尾。
        if (arm64ec) {
            GroupModel emulatorGroup = new GroupModel.Builder(SettingKeys.ContainerFEX.key())
                    .setIcon(R.drawable.ic_add_to_drive)
                    .setTitle(R.string.simulation_settings)
                    .setDescription(R.string.fex_description)
                    .setFlags(FLAG_NORMAL)
                    .create();
            emulatorGroup.setIconTintAttr(
                    com.google.android.material.R.attr.colorOnSurfaceVariant);
            emulatorGroup.setChildrenKeysProvider(() -> buildEmulatorChildren(config));
            add(emulatorGroup);

            // container -> emulator -> 分节标题
            //
            // 与图形页同一套：标题不是卡片，夹在两段之间，卡片靠圆角收口自然分段。
            add(new LabelModel.Builder(SettingKeys.LabelEmulator64.key(),
                    R.string.section_emulator_64).create());
            add(new LabelModel.Builder(SettingKeys.LabelEmulator32.key(),
                    R.string.section_emulator_32).create());
            add(new LabelModel.Builder(SettingKeys.LabelEmulatorPresets.key(),
                    R.string.section_emulator_presets).create());

            // container -> fex -> manage presets
            add(
                    new ActionModel.Builder(SettingKeys.LabelFEXManagePresets.key())
                            .setTitle(R.string.manage_fex_presets)
                            .setDescription(R.string.manage_fex_presets_description)
                            .setFlags(FLAG_DETAIL)
                            .setActions(
                                    new ActivityAction(
                                            new Bundle(),
                                            FEXPresetEditorActivity.class
                                    )
                            )
                            .create()
            );

            // container -> fex -> choose fex preset
            add(createFexPresetModel(sourceType));

            // container -> fex -> choose fex
            ActionModel fexChooseModel =
                    new ActionModel.Builder(SettingKeys.LabelFEXChoose.key())
                            .setIcon(R.drawable.ic_fex)
                            .setTitle(R.string.choose_fex)
                            .setDescription(R.string.fex_version_description)
                            .setFlags(FLAG_DETAIL)
                            .setSubModel(
                                    new SubModel.Builder(SettingKeys.ContainerFEXVersion.key(), config)
                                            .setDefaultSource(sourceType)
                                            .create()
                            )
                            .setActions(
                                    new ActivityAction(
                                            new ContentManagerActivityArgs.Builder(
                                                    getContentMode().name(),
                                                    uuid,
                                                    ContentManagerViewModel.Filter.FEX.name()
                                            ).build().toBundle(),
                                            ContentManagerActivity.class
                                    )
                            )
                            .create();
            add(fexChooseModel);

            // container -> fex -> hodll64（64 位后端二选一）
            SingleChoiceModel hodll64Model =
                    new SingleChoiceModel.Builder(SettingKeys.ContainerFEXHodll64.key(), config)
                            .setTitle(R.string.fex_hodll64)
                            .setDescription(R.string.fex_hodll64_description)
                            .setFlags(FLAG_DETAIL)
                            .setChoiceNamesId(R.array.fexHodll64Names)
                            .setChoiceValuesId(R.array.fexHodll64Values)
                            .setDefaultSource(sourceType)
                            // 换 64 位后端就是换下面这一整块行：选 box64ec 才展开它自己的版本与预设
                            .setRebuildPageOnChange(true)
                            .create();
            add(hodll64Model);

            // ---- box64ec：64 位后端选它时才出现的增量项 ----
            // 与 wowbox64 同构：模型无条件注册，是否出现在行列表由 buildEmulatorChildren 决定。

            // 管理 Box64 预设：box64ec 与 wowbox64 读的是同一套 BOX64_* 变量、同一个预设文件，
            // 所以整页只留这一个入口（x86_64 那边用的是同一个键，两种架构不会同时出现）
            add(
                    new ActionModel.Builder(SettingKeys.LabelBox64ManagePresets.key())
                            .setTitle(R.string.manage_box64_presets)
                            .setDescription(R.string.manage_box64_presets_description)
                            .setFlags(FLAG_DETAIL)
                            .setActions(
                                    new ActivityAction(
                                            new Bundle(),
                                            Box64PresetEditorActivity.class
                                    )
                            )
                            .create()
            );

            // 选择 box64ec 版本
            add(
                    new ActionModel.Builder(SettingKeys.LabelBox64EcChoose.key())
                            .setTitle(R.string.box64ec)
                            .setDescription(R.string.box64ec_version_description)
                            .setFlags(FLAG_DETAIL)
                            .setSubModel(
                                    new SubModel.Builder(SettingKeys.ContainerBox64EcVersion.key(), config)
                                            .setDefaultSource(sourceType)
                                            .create()
                            )
                            .setActions(
                                    new ActivityAction(
                                            new ContentManagerActivityArgs.Builder(
                                                    getContentMode().name(),
                                                    uuid,
                                                    ContentManagerViewModel.Filter.Box64EC.name()
                                            ).build().toBundle(),
                                            ContentManagerActivity.class
                                    )
                            )
                            .create()
            );

            // Box64 预设：box64ec 与 wowbox64 在同一个进程环境里跑，读的是同一批 BOX64_*
            // 变量 —— 注入只能有一份，所以这里也只给一行，复用 x86_64 那套预设与编辑器
            add(createBox64PresetModel(sourceType));

            // Box64 配置文件：box64ec 与 wowbox64 都读 %USERPROFILE%\.box64rc，同样只有一份
            add(createBox64RcModel(sourceType));
            add(createManageBox64RcModel());

            // container -> fex -> hodll（32 位后端二选一）
            SingleChoiceModel hodllModel =
                    new SingleChoiceModel.Builder(SettingKeys.ContainerFEXHodll.key(), config)
                            .setTitle(R.string.fex_hodll)
                            .setDescription(R.string.fex_hodll_description)
                            .setFlags(FLAG_DETAIL)
                            .setChoiceNamesId(R.array.fexHodllNames)
                            .setChoiceValuesId(R.array.fexHodllValues)
                            .setDefaultSource(sourceType)
                            // 换后端就是换这一整块的行：选 wowbox64 才展开它自己的版本与预设
                            .setRebuildPageOnChange(true)
                            .create();
            add(hodllModel);

            // ---- wowbox64：HODLL 选它时才出现的增量项 ----
            // 无条件注册模型（modelMap 里必须有），是否出现在行列表由
            // buildEmulatorChildren 决定 —— 与图形页「模型必须无条件 add」同一条约定。

            // 选择 wowbox64 版本
            add(
                    new ActionModel.Builder(SettingKeys.LabelWowBox64Choose.key())
                            .setTitle(R.string.wowbox64)
                            .setDescription(R.string.wowbox64_version_description)
                            .setFlags(FLAG_DETAIL)
                            .setSubModel(
                                    new SubModel.Builder(SettingKeys.ContainerWowBox64Version.key(), config)
                                            .setDefaultSource(sourceType)
                                            .create()
                            )
                            .setActions(
                                    new ActivityAction(
                                            new ContentManagerActivityArgs.Builder(
                                                    getContentMode().name(),
                                                    uuid,
                                                    ContentManagerViewModel.Filter.WowBox64.name()
                                            ).build().toBundle(),
                                            ContentManagerActivity.class
                                    )
                            )
                            .create()
            );

        }

        // container -> wine libraries
        Bundle winComponentsArgs = new Bundle();
        winComponentsArgs.putString(WinComponentsActivity.EXTRA_MODE, buildType.name());
        winComponentsArgs.putString(WinComponentsActivity.EXTRA_UUID, uuid);
        ActionModel winComponentsModel = new ActionModel.Builder(SettingKeys.LabelWinComponents.key())
                .setIcon(R.drawable.ic_add_notes)
                .setTitle(R.string.win_components)
                .setDescription(R.string.container_win_components_description)
                .setFlags(FLAG_NORMAL)
                .setActions(
                        new ActivityAction(winComponentsArgs, WinComponentsActivity.class)
                )
                .create();
        winComponentsModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(winComponentsModel);

        // container -> drives
        Bundle drivesArgs = new Bundle();
        drivesArgs.putString(DrivesActivity.EXTRA_MODE, buildType.name());
        drivesArgs.putString(DrivesActivity.EXTRA_UUID, uuid);
        ActionModel drivesModel = new ActionModel.Builder(SettingKeys.LabelDrives.key())
                .setIcon(R.drawable.ic_drive)
                .setTitle(R.string.drives)
                .setDescription(R.string.container_drives_description)
                .setFlags(FLAG_NORMAL)
                .setActions(
                        new ActivityAction(drivesArgs, DrivesActivity.class)
                )
                .create();
        drivesModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(drivesModel);

        // container -> registry editor (注册表编辑器)
        Bundle registryArgs = new Bundle();
        registryArgs.putString("container_uuid", uuid);
        ActionModel registryEditorModel = new ActionModel.Builder(SettingKeys.LabelRegistryEditor.key())
                .setIcon(R.drawable.ic_registry)
                .setTitle(R.string.registry_editor)
                .setDescription(R.string.registry_editor_description)
                .setFlags(FLAG_NORMAL)
                .setActions(
                        new ActivityAction(registryArgs, RegistryEditorActivity.class)
                )
                .create();
        registryEditorModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(registryEditorModel);

        // container -> wallpaper
        Bundle wallpaperArgs = new Bundle();
        wallpaperArgs.putString(WallpaperActivity.EXTRA_MODE, buildType.name());
        wallpaperArgs.putString(WallpaperActivity.EXTRA_UUID, uuid);
        ActionModel wallpaperModel = new ActionModel.Builder(SettingKeys.LabelWallpaper.key())
                .setIcon(R.drawable.ic_photo_library)
                .setTitle(R.string.wallpaper)
                .setDescription(R.string.container_wallpaper_description)
                .setFlags(FLAG_NORMAL)
                .setActions(
                        new ActivityAction(wallpaperArgs, WallpaperActivity.class)
                )
                .create();
        wallpaperModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(wallpaperModel);

        // container -> environment variables
        Bundle envVarsArgs = new Bundle();
        envVarsArgs.putString(EnvVarsActivity.EXTRA_MODE, buildType.name());
        envVarsArgs.putString(EnvVarsActivity.EXTRA_UUID, uuid);
        ActionModel envVarsModel = new ActionModel.Builder(SettingKeys.LabelEnvVars.key())
                .setIcon(R.drawable.ic_settings_outlined)
                .setTitle(R.string.env_vars)
                .setDescription(R.string.container_env_vars_description)
                .setFlags(FLAG_NORMAL)
                .setActions(
                        new ActivityAction(envVarsArgs, EnvVarsActivity.class)
                )
                .create();
        envVarsModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(envVarsModel);
    }

    /**
     * 设置模型数据变更后的刷新回调（由设置页注入，用于重绘列表）。
     */
    public void setModelRefreshListener(@NonNull Runnable listener) {
        this.modelRefreshListener = listener;
    }

    /**
     * 通知设置页重绘列表。数据变更（如预设增删改）后必须调用。
     */
    private void notifyModelsChanged() {
        if (modelRefreshListener != null)
            modelRefreshListener.run();
    }

    /**
     * Wine 版本项点击处理：未初始化前缀时直接进入版本选择页；
     * 已初始化前缀时需经两次确认，删除 Wine 前缀后重新配置。
     */
    private void onWineChooseClick() {
        if (winePrefixInitialized)
            showSwitchWineConfirm();
        else
            launchWineChoose();
    }

    private void showSwitchWineConfirm() {
        if (!(context instanceof FragmentActivity activity))
            return;
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.switch_wine_prefix_title)
                .setMessage(R.string.switch_wine_prefix_description)
                .setPositiveButton(R.string.switch_wine_prefix_continue, (dialog, which) ->
                        showSwitchWineFinalConfirm(activity))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showSwitchWineFinalConfirm(@NonNull FragmentActivity activity) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.switch_wine_prefix_warning_title)
                .setMessage(R.string.switch_wine_prefix_warning_description)
                .setPositiveButton(R.string.switch_wine_prefix_delete, (dialog, which) -> {
                    if (resetWinePrefix()) {
                        winePrefixInitialized = false;
                        launchWineChoose();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 把摇杆满量程校准清回"未校准"。
     *
     * <p>校准值是运行期由 {@code AndroidGameControllerRouter} 写进配置的，所以点了之后要
     * 立刻存一次——否则用户关掉设置页之前若进程被回收，旧值又会回来。快捷方式模式下没有
     * 容器可存，交给设置页离开时的那次保存。
     * </p>
     */
    private void resetStickCalibration() {
        new SettingWrapper(config).resetContainerInputStickCalibration();
        if (container != null)
            container.saveConfig();
    }

    /**
     * 删除容器的 Wine 前缀目录并清空首次启动时的 Wine 版本记录。
     *
     * @return 是否成功
     */
    private boolean resetWinePrefix() {
        if (container == null)
            return false;
        Path prefixDir = container.getWinePrefixDir();
        try {
            if (Files.isDirectory(prefixDir))
                FileUtils.deleteDirectories(prefixDir);
        } catch (IOException e) {
            showToast(R.string.switch_wine_prefix_failed);
            return false;
        }
        new SettingWrapper(config).setContainerInfoWineVersionAtCreation("");
        container.saveConfig();
        return true;
    }

    private void launchWineChoose() {
        if (!(context instanceof FragmentActivity activity))
            return;
        Intent intent = new Intent(activity, ContentManagerActivity.class);
        intent.putExtras(new ContentManagerActivityArgs.Builder(
                getContentMode().name(),
                uuid,
                ContentManagerViewModel.Filter.Wine.name()
        ).build().toBundle());
        activity.startActivity(intent);
    }

    /**
     * 刷新全部动态选项模型并重绘列表。
     * 用于从外部页面（如管理页导入预设）返回后同步下拉选项。
     */
    public void refreshDynamicModels() {
        for (SingleChoiceModel model : dynamicModels) {
            String key = model.getDataKey();
            if (SettingKeys.ContainerBox64Preset.key().equals(key))
                refreshBox64PresetChoices(model);
            else if (SettingKeys.ContainerBox64RunControlFile.key().equals(key))
                refreshBox64RcChoices(model);
            else if (SettingKeys.ContainerFEXPreset.key().equals(key))
                refreshFexPresetChoices(model);

        }
        notifyModelsChanged();
    }

    @NonNull
    private SingleChoiceModel createBox64PresetModel(@NonNull Config.SourceType sourceType) {
        SingleChoiceModel model = new SingleChoiceModel.Builder(SettingKeys.ContainerBox64Preset.key(), config)
                .setTitle(R.string.box64_preset)
                .setDescription(R.string.box64_preset_description)
                .setFlags(FLAG_DETAIL)
                .setDefaultSource(sourceType)
                .create();
        model.getTrailingButtons().addAll(createPresetTrailingButtons(model));
        refreshBox64PresetChoices(model);
        dynamicModels.add(model);
        return model;
    }

    @NonNull
    private List<SingleChoiceModel.TrailingButton> createPresetTrailingButtons(
            @NonNull SingleChoiceModel model) {
        List<SingleChoiceModel.TrailingButton> buttons = new ArrayList<>();
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_add,
                () -> showPresetEditDialog(model, null, false)));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_edit,
                () -> {
                    Box64Preset selected = getSelectedPreset(model);
                    if (selected == null)
                        return;
                    if (selected.isBuiltin()) {
                        showMessageDialog(R.string.builtin_preset_edit_hint);
                        return;
                    }
                    showPresetEditDialog(model, selected, false);
                }));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_content_copy,
                () -> {
                    Box64Preset selected = getSelectedPreset(model);
                    if (selected == null)
                        return;
                    String baseName = selected.isBuiltin()
                            ? getLocalizedPresetName(selected.getName()) : selected.getName();
                    String defaultName = baseName + context.getString(R.string.preset_copy_suffix);
                    Box64PresetNameDialog.confirmAndRenameIfConflict(context, defaultName,
                            finalName -> {
                                try {
                                    Box64PresetManager.duplicatePreset(context,
                                            selected.getName(), finalName);
                                    refreshBox64PresetChoices(model);
                                    notifyModelsChanged();
                                    showToast(R.string.preset_duplicated);
                                } catch (IOException | Box64ProfileBadFormatException e) {
                                    showToast(R.string.preset_import_failed);
                                }
                            });
                }));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_delete,
                () -> {
                    Box64Preset selected = getSelectedPreset(model);
                    if (selected == null)
                        return;
                    if (selected.isBuiltin()) {
                        showMessageDialog(R.string.builtin_preset_delete_hint);
                        return;
                    }
                    confirmDeletePreset(model, selected);
                }));
        return buttons;
    }

    private void showPresetEditDialog(@NonNull SingleChoiceModel model,
                                      @Nullable Box64Preset preset, boolean readonly) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        Box64Preset editTarget = preset != null ? preset : createEmptyPreset();
        Box64PresetEditDialogFragment dialog = new Box64PresetEditDialogFragment(editTarget,
                readonly, saved -> {
            try {
                Box64PresetManager.updatePreset(context, saved);
                refreshBox64PresetChoices(model);
                model.setValue(model.getElementCreator().create(saved.getName()));
                notifyModelsChanged();
            } catch (IOException e) {
                showToast(R.string.preset_import_failed);
            }
        });
        dialog.show(activity.getSupportFragmentManager(), "box64_preset_edit");
    }

    private void confirmDeletePreset(@NonNull SingleChoiceModel model,
                                     @NonNull Box64Preset preset) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        new MaterialAlertDialogBuilder(activity)
                .setMessage(R.string.delete_preset_confirm)
                .setPositiveButton(R.string.delete_preset, (dialog, which) -> {
                    try {
                        Box64PresetManager.removeCustomPreset(context, preset.getName());
                        refreshBox64PresetChoices(model);
                        // 当前选中已删除，回归默认值
                        model.resetToDefault();
                        notifyModelsChanged();
                    } catch (IOException e) {
                        showToast(R.string.preset_import_failed);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showToast(@StringRes int resId) {
        if (context instanceof androidx.fragment.app.FragmentActivity activity)
            Toast.makeText(activity, resId, Toast.LENGTH_SHORT).show();
    }

    private void showMessageDialog(@StringRes int resId) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        new MaterialAlertDialogBuilder(activity)
                .setMessage(resId)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Nullable
    private Box64Preset getSelectedPreset(@NonNull SingleChoiceModel model) {
        String selected = model.getValue().getAsString();
        try {
            Box64Preset preset = Box64PresetManager.findPreset(context, selected);
            if (preset == null) {
                List<Box64Preset> all = Box64PresetManager.getAllPresets(context);
                return all.isEmpty() ? null : all.get(0);
            }
            return preset;
        } catch (IOException | Box64ProfileBadFormatException e) {
            return null;
        }
    }

    @NonNull
    private Box64Preset createEmptyPreset() {
        Box64Preset preset = new Box64Preset();
        preset.setName(getDefaultPresetName());
        return preset;
    }

    @NonNull
    private String getDefaultPresetName() {
        return context.getString(R.string.preset_name) + "-" +
                (Box64PresetManager.getCustomPresets(context).size() + 1);
    }

    /**
     * 将预设下拉选项刷新为 内置 + 自定义 列表。
     * 内置档显示本地化名称，自定义档显示用户命名。
     */
    private void refreshBox64PresetChoices(@NonNull SingleChoiceModel model) {
        try {
            List<Box64Preset> presets = Box64PresetManager.getAllPresets(context);
            String[] names = new String[presets.size()];
            String[] values = new String[presets.size()];
            for (int i = 0; i < presets.size(); i++) {
                Box64Preset preset = presets.get(i);
                values[i] = preset.getName();
                names[i] = preset.isBuiltin() ? getLocalizedPresetName(preset.getName()) : preset.getName();
            }
            model.setDynamicChoices(names, values);
        } catch (IOException | Box64ProfileBadFormatException e) {
            model.setDynamicChoices(new String[0], new String[0]);
        }
    }

    // ---- Box64 配置文件（box64rc）----

    @NonNull
    private SingleChoiceModel createBox64RcModel(@NonNull Config.SourceType sourceType) {
        SingleChoiceModel model = new SingleChoiceModel.Builder(
                SettingKeys.ContainerBox64RunControlFile.key(), config)
                .setTitle(R.string.box64_rc)
                .setDescription(R.string.box64_rc_description)
                .setFlags(FLAG_DETAIL)
                .setDefaultSource(sourceType)
                .create();
        model.setDetailId(R.string.box64_rc_detail);
        refreshBox64RcChoices(model);
        dynamicModels.add(model);
        return model;
    }

    @NonNull
    private ActionModel createManageBox64RcModel() {
        return new ActionModel.Builder(SettingKeys.LabelBox64ManageRunControlFiles.key())
                .setTitle(R.string.manage_box64_rc)
                .setDescription(R.string.manage_box64_rc_description)
                .setFlags(FLAG_DETAIL)
                .setActions(new ActivityAction(new Bundle(), Box64RcManagerActivity.class))
                .create();
    }

    /**
     * 配置文件下拉选项：内置 + 全部自定义文件名。
     */
    private void refreshBox64RcChoices(@NonNull SingleChoiceModel model) {
        List<Box64RcManager.Entry> entries = Box64RcManager.list(context);
        String[] names = new String[entries.size() + 1];
        String[] values = new String[entries.size() + 1];
        names[0] = context.getString(R.string.box64_rc_builtin);
        values[0] = Box64RcManager.BUILTIN;
        for (int i = 0; i < entries.size(); i++) {
            names[i + 1] = entries.get(i).name();
            values[i + 1] = entries.get(i).name();
        }
        model.setDynamicChoices(names, values);
    }

    /**
     * 将内置预设名映射为本地化名称，未知名称原样返回。
     */
    @NonNull
    private String getLocalizedPresetName(@NonNull String presetName) {
        return Box64PresetManager.getLocalizedPresetName(context, presetName);
    }

    // ---- FEX 预设（结构与 Box64 预设一致）----

    @NonNull
    private SingleChoiceModel createFexPresetModel(@NonNull Config.SourceType sourceType) {
        SingleChoiceModel model = new SingleChoiceModel.Builder(SettingKeys.ContainerFEXPreset.key(), config)
                .setTitle(R.string.fex_preset)
                .setDescription(R.string.fex_preset_description)
                .setFlags(FLAG_DETAIL)
                .setDefaultSource(sourceType)
                .create();
        model.getTrailingButtons().addAll(createFexPresetTrailingButtons(model));
        refreshFexPresetChoices(model);
        dynamicModels.add(model);
        return model;
    }

    private void refreshFexPresetChoices(@NonNull SingleChoiceModel model) {
        try {
            List<FEXPreset> presets = FEXPresetManager.getAllPresets(context);
            String[] names = new String[presets.size()];
            String[] values = new String[presets.size()];
            for (int i = 0; i < presets.size(); i++) {
                FEXPreset preset = presets.get(i);
                values[i] = preset.getName();
                names[i] = preset.isBuiltin()
                        ? getLocalizedFexPresetName(preset.getName()) : preset.getName();
            }
            model.setDynamicChoices(names, values);
        } catch (IOException | FEXProfileBadFormatException e) {
            model.setDynamicChoices(new String[0], new String[0]);
        }
    }

    private List<SingleChoiceModel.TrailingButton> createFexPresetTrailingButtons(
            @NonNull SingleChoiceModel model) {
        List<SingleChoiceModel.TrailingButton> buttons = new ArrayList<>();
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_add,
                () -> showFexPresetEditDialog(model, null, false)));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_edit,
                () -> {
                    FEXPreset selected = getSelectedFexPreset(model);
                    if (selected == null)
                        return;
                    if (selected.isBuiltin()) {
                        showMessageDialog(R.string.builtin_preset_edit_hint);
                        return;
                    }
                    showFexPresetEditDialog(model, selected, false);
                }));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_content_copy,
                () -> {
                    FEXPreset selected = getSelectedFexPreset(model);
                    if (selected == null)
                        return;
                    String baseName = selected.isBuiltin()
                            ? getLocalizedFexPresetName(selected.getName()) : selected.getName();
                    String defaultName = baseName + context.getString(R.string.preset_copy_suffix);
                    FEXPresetNameDialog.confirmAndRenameIfConflict(context, defaultName,
                            finalName -> {
                                try {
                                    FEXPresetManager.duplicatePreset(context,
                                            selected.getName(), finalName);
                                    refreshFexPresetChoices(model);
                                    notifyModelsChanged();
                                    showToast(R.string.preset_duplicated);
                                } catch (IOException | FEXProfileBadFormatException e) {
                                    showToast(R.string.preset_import_failed);
                                }
                            });
                }));
        buttons.add(new SingleChoiceModel.TrailingButton(R.drawable.ic_delete,
                () -> {
                    FEXPreset selected = getSelectedFexPreset(model);
                    if (selected == null)
                        return;
                    if (selected.isBuiltin()) {
                        showMessageDialog(R.string.builtin_preset_delete_hint);
                        return;
                    }
                    confirmDeleteFexPreset(model, selected);
                }));
        return buttons;
    }

    private void showFexPresetEditDialog(@NonNull SingleChoiceModel model,
                                         @Nullable FEXPreset preset, boolean readonly) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        FEXPreset editTarget = preset != null ? preset : createEmptyFexPreset();
        FEXPresetEditDialogFragment dialog = new FEXPresetEditDialogFragment(editTarget,
                readonly, saved -> {
            try {
                FEXPresetManager.updatePreset(context, saved);
                refreshFexPresetChoices(model);
                model.setValue(model.getElementCreator().create(saved.getName()));
                notifyModelsChanged();
            } catch (IOException e) {
                showToast(R.string.preset_import_failed);
            }
        });
        dialog.show(activity.getSupportFragmentManager(), "fex_preset_edit");
    }

    private void confirmDeleteFexPreset(@NonNull SingleChoiceModel model,
                                        @NonNull FEXPreset preset) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        new MaterialAlertDialogBuilder(activity)
                .setMessage(R.string.delete_preset_confirm)
                .setPositiveButton(R.string.delete_preset, (dialog, which) -> {
                    try {
                        FEXPresetManager.removeCustomPreset(context, preset.getName());
                        refreshFexPresetChoices(model);
                        model.resetToDefault();
                        notifyModelsChanged();
                    } catch (IOException e) {
                        showToast(R.string.preset_import_failed);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Nullable
    private FEXPreset getSelectedFexPreset(@NonNull SingleChoiceModel model) {
        String selected = model.getValue().getAsString();
        try {
            FEXPreset preset = FEXPresetManager.findPreset(context, selected);
            if (preset == null) {
                List<FEXPreset> all = FEXPresetManager.getAllPresets(context);
                return all.isEmpty() ? null : all.get(0);
            }
            return preset;
        } catch (IOException | FEXProfileBadFormatException e) {
            return null;
        }
    }

    @NonNull
    private FEXPreset createEmptyFexPreset() {
        FEXPreset preset = new FEXPreset();
        preset.setName(getDefaultFexPresetName());
        return preset;
    }

    @NonNull
    private String getDefaultFexPresetName() {
        return context.getString(R.string.preset_name) + "-" +
                (FEXPresetManager.getCustomPresets(context).size() + 1);
    }

    @NonNull
    private String getLocalizedFexPresetName(@NonNull String presetName) {
        return FEXPresetManager.getLocalizedPresetName(context, presetName);
    }

    /**
     * 添加一个 HUD 颜色设置项：点击打开颜色选择对话框，确认后写配置并刷新列表。
     *
     * @param key       设置键（Label*Color / Value*Color 之一）
     * @param titleRes  标题资源（「标签颜色」或「内容颜色」）
     * @param itemName  项名（CPU / GPU / RAM / FPS / API），拼成标题与描述
     */
    private void addColorItem(@NonNull SettingKeys key, @StringRes int titleRes) {
        String labelKey = key.key();
        // 描述：显示当前色值（#RRGGBB）。
        DetailsFormatter colorFormatter = element -> {
            String value = element.getAsString();
            return value.isEmpty() ? "—" : value;
        };
        add(
                new ActionModel.Builder(labelKey)
                        .setTitle(titleRes)
                        .setDescription(R.string.android_hud_color_picker_title)
                        .setFlags(FLAG_DETAIL)
                        .setDetailsFormatter(colorFormatter)
                        .setSubModel(
                                new SubModel.Builder(labelKey, config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setActions(new ExecuteAction(() -> openColorPicker(key)))
                        .create()
        );
    }

    /**
     * 打开颜色选择对话框；确认后把 #RRGGBB 写进配置，并刷新整个列表（预览块会跟着变色）。
     */
    private void openColorPicker(@NonNull SettingKeys key) {
        if (!(context instanceof androidx.fragment.app.FragmentActivity activity))
            return;
        SettingWrapper wrapper = new SettingWrapper(config);
        String current = wrapper.getContainerDisplayAndroidHudColor(key);
        int initial = parseColor(current);
        new ColorPickerDialogFragment(initial, color -> {
            String hex = String.format(java.util.Locale.US, "#%06X", 0xFFFFFF & color);
            wrapper.setContainerDisplayAndroidHudColor(key, hex);
            notifyModelsChanged();
        }, () -> notifyModelsChanged())
                .show(activity.getSupportFragmentManager(), "hud_color_picker");
    }

    /** 解析 #RRGGBB 字符串；非法值回退默认灰色。 */
    private int parseColor(@NonNull String text) {
        if (text.isEmpty())
            text = "#808080";
        if (!text.startsWith("#"))
            text = "#" + text;
        try {
            return android.graphics.Color.parseColor(text);
        } catch (IllegalArgumentException e) {
            return 0xFF808080;
        }
    }

    /**
     * 模拟设置页的行列表。
     * <p>
     * 两个后端开关各带自己那一方的版本与预设行；两种管理入口整页各出现一次 ——
     * box64ec 与 wowbox64 用的是同一套 Box64 预设，重复摆两个入口等于同一件事挂两处。
     * </p>
     *
     * @param config 容器配置
     * @return 该页当前应显示的行键
     */
    @NonNull
    private static String[] buildEmulatorChildren(@NonNull Config config) {
        SettingWrapper wrapper = new SettingWrapper(config);
        boolean box64ec = wrapper.isContainerBox64EcSelected();
        boolean wowBox64 = wrapper.isContainerWowBox64Selected();

        List<String> keys = new ArrayList<>();

        // ---- 64 位：只有后端开关与它自己的版本 ----
        keys.add(SettingKeys.LabelEmulator64.key());
        keys.add(SettingKeys.ContainerFEXHodll64.key());
        if (box64ec)
            keys.add(SettingKeys.LabelBox64EcChoose.key());
        else
            keys.add(SettingKeys.LabelFEXChoose.key());

        // ---- 32 位：同上。FEX 的版本行整页只出现一次，跟着真正用它的那一层 ----
        keys.add(SettingKeys.LabelEmulator32.key());
        keys.add(SettingKeys.ContainerFEXHodll.key());
        if (wowBox64)
            keys.add(SettingKeys.LabelWowBox64Choose.key());
        else if (box64ec)
            keys.add(SettingKeys.LabelFEXChoose.key());

        // ---- 预设：两种后端各一份，用到哪个显示哪个 ----
        // FEX 的变量与 Box64 的变量是两个互不相干的命名空间，各注入一份；
        // 两层都用同一种后端时，另一份预设连同它的管理入口一起收起来。
        // 管理入口跟预设走，不跟层走：预设是按后端存的，不是按 64/32 存的。
        keys.add(SettingKeys.LabelEmulatorPresets.key());
        if (!box64ec || !wowBox64) {
            keys.add(SettingKeys.ContainerFEXPreset.key());
            keys.add(SettingKeys.LabelFEXManagePresets.key());
        }
        if (box64ec || wowBox64) {
            keys.add(SettingKeys.ContainerBox64Preset.key());
            keys.add(SettingKeys.LabelBox64ManagePresets.key());
            keys.add(SettingKeys.ContainerBox64RunControlFile.key());
            keys.add(SettingKeys.LabelBox64ManageRunControlFiles.key());
        }

        return keys.toArray(new String[0]);
    }

    /**
     * 按驱动类型组装图形页的驱动段。
     * <p>
     * 两类共用同一个页面键（标题仍是「图形」），但驱动相关的行不同：
     * <ul>
     *   <li>mesa：驱动类型 + 整包版本 + OpenGL（只读 zink）。turnip 与 zink 是一次构建的产物，拆不开；</li>
     *   <li>wrapper：驱动类型 + Adrenotools 驱动 + OpenGL（zink / kgsl）。</li>
     * </ul>
     * Adrenotools 不是独立的类型，而是 wrapper 的 Vulkan 子选项：不选就是包装层直接
     * 调用系统 Vulkan，选了就 dlopen 导入的 zip 驱动。所以 wrapper 界面里它占的正是
     * 「Vulkan 驱动」那一行的位置。
     * </p>
     * <p>
     * DirectX 封装与显卡伪装与驱动类型无关，两类界面都跟在后面。
     * </p>
     *
     * @param type 当前驱动类型
     * @return 该类型对应的行键
     */
    @NonNull
    private static String[] buildGraphicsChildren(@NonNull String type,
                                                  @NonNull String directXType) {
        String[] driverRows = switch (type) {
            // wrapper：Vulkan 侧分「不使用」与「用导入的驱动包」两种，都在这一行里表达；
            // OpenGL 侧在 zink / kgsl 之间选（rootfs 自带 Mesa 的两个后端）。
            case SettingWrapper.DRIVER_TYPE_WRAPPER -> new String[]{
                    SettingKeys.LabelVulkanAdrenoToolsChoose.key(),
                    SettingKeys.LabelOpenGLChoose.key(),
                    // 以下三个插件层只在 wrapper 驱动下可用，切回 mesa 包时整段隐藏。
                    SettingKeys.LabelGraphicsVulkanPlugins.key(),
                    SettingKeys.ContainerGraphicsDriverBcnLayer.key(),
                    SettingKeys.ContainerGraphicsDriverMaliCompatLayer.key(),
                    SettingKeys.ContainerGraphicsDriverDescriptorBufferLayer.key()
            };
            // mesa：turnip 与 zink 同包，只有「整包版本」这一个入口；OpenGL 固定 zink，
            // 用只读行把版本信息展示出来。
            default -> new String[]{
                    SettingKeys.LabelVulkanChoose.key(),
                    SettingKeys.LabelOpenGLInfo.key()
            };
        };

        // DirectX 侧：先是「封装类型」选择，再跟一项独立的 DirectDraw 封装主设置，
        // 最后按类型决定下面出现哪些版本入口。DXVK 没有 ddraw.dll 实现，DirectDraw 与
        // D3D7 及更早版本本来就不归它管，所以这一项不放进 DXVK 子页。
        //   dxvk    → DX 8-11（DXVK）+ DX 12（VKD3D）两个版本行及各自的次要设置入口
        //   wined3d → 只有 WineD3D 的次要设置入口
        String[] directXRows = SettingWrapper.DIRECTX_TYPE_WINED3D.equals(directXType)
                ? new String[]{
                        SettingKeys.ContainerGraphicsDdrawWrapper.key(),
                        SettingKeys.LabelWined3dSettings.key()
                }
                : new String[]{
                        SettingKeys.ContainerGraphicsDdrawWrapper.key(),
                        SettingKeys.LabelDirectXWrapper8_11Choose.key(),
                        SettingKeys.LabelDirectXWrapper8_11Settings.key(),
                        SettingKeys.LabelDirectXWrapper12Choose.key(),
                        SettingKeys.LabelDirectXWrapper12Settings.key()
                };

        // DXVK 伪装不在这里：它是「DXVK 那一侧要不要跟着伪装」，属于 DXVK 自己的设置，
        // 摆在这一组里会被当成与「伪装显卡」并列的第二件事。
        String[] tail = {
                SettingKeys.ContainerGraphicsGpuSpoof.key(),
                SettingKeys.ContainerGraphicsGpuPreset.key()
        };

        // 三个板块各带一个分组标题。标题不是卡片，夹在两块卡片之间，
        // 靠圆角收口把「图形驱动」「DirectX」「设备伪装」自然分成三块 —— 不需要额外间距。
        int size = 5 + driverRows.length + directXRows.length + tail.length;
        String[] keys = new String[size];
        int i = 0;
        keys[i++] = SettingKeys.LabelGraphicsDriver.key();
        keys[i++] = SettingKeys.ContainerGraphicsDriverType.key();
        System.arraycopy(driverRows, 0, keys, i, driverRows.length);
        i += driverRows.length;
        keys[i++] = SettingKeys.LabelGraphicsDirectX.key();
        keys[i++] = SettingKeys.ContainerGraphicsDirectXType.key();
        System.arraycopy(directXRows, 0, keys, i, directXRows.length);
        i += directXRows.length;
        keys[i++] = SettingKeys.LabelGraphicsSpoof.key();
        System.arraycopy(tail, 0, keys, i, tail.length);
        return keys;
    }

    /**
     * 确保驱动类型已经落盘。
     * <p>
     * {@code ContainerGraphicsDriverType} 是后加的键，老容器里没有它，读出来是空串。
     * 空串本身能靠 {@code SettingWrapper#getContainerGraphicsDriverType()} 推导出正确的
     * 类型，但那是 getter 内部的事：设置行显示摘要时读的是配置里的原始值，空串匹配不到
     * 任何选项名，于是「驱动类型」那一行只有标题、看不到当前值；选择框里的勾选也会错位。
     * </p>
     * <p>
     * 所以进页时按推导结果补写一次。只写一次：写完下次读到就是显式值。
     * </p>
     *
     * @param config     配置对象
     * @param sourceType 写入的配置来源
     */
    private static void ensureGraphicsDriverTypeStored(@NonNull Config config,
                                                       @NonNull Config.SourceType sourceType) {
        Config.Source source = config.get(sourceType);
        // 未加载的源不能写（Source#set 会抛 IllegalStateException）
        if (!source.isLoaded())
            return;
        ConfigElement stored = source.get(SettingKeys.ContainerGraphicsDriverType.key());
        if (stored != null && !stored.getAsString().isEmpty())
            return;
        String type = new SettingWrapper(config).getContainerGraphicsDriverType();
        source.set(SettingKeys.ContainerGraphicsDriverType.key(), new ConfigPrimitive(type));
        // 类型落盘后顺手把 Vulkan / OpenGL 字段归位：老容器可能是「类型被推导成 mesa，
        // 但 Vulkan 字段还停在 vulkan-wrapper」这种不一致状态，那样「选择 Mesa 版本」
        // 那一行的摘要会显示成包装层标记。
        normalizeGraphicsDriverFields(config, sourceType);
    }

    /**
     * 切换驱动类型后，把 Vulkan 字段归到该类型的合法取值上。
     * <p>
     * 三个类型共用 {@code ContainerGraphicsDriverVulkan} 这一个字段来表示「Vulkan 侧用哪套」，
     * 但合法取值各不相同：mesa 是包版本号、wrapper 是包装层标记、adrenotools 是包装层标记
     * （驱动 id 另存在 {@code AdrenoToolsDriver} 项里）。从一种类型切到另一种时若不清掉旧值，
     * 「整包版本」那行就会把 {@code vulkan-wrapper} 当成版本号显示出来。
     * </p>
     * <p>
     * 这里只做「不合法的值落回该类型的默认」，用户在同一类型里选过的版本不动。
     * </p>
     *
     * @param config     配置对象
     * @param sourceType 写入的配置来源（容器是 Global，快捷方式是 Local），
     *                   与设置项本身写入的位置保持一致
     */
    private static void normalizeGraphicsDriverFields(@NonNull Config config,
                                                      @NonNull Config.SourceType sourceType) {
        Config.Source source = config.get(sourceType);
        if (!source.isLoaded())
            return;

        String type = getString(config, sourceType, SettingKeys.ContainerGraphicsDriverType,
                SettingWrapper.DRIVER_TYPE_MESA);
        String vulkan = getString(config, sourceType, SettingKeys.ContainerGraphicsDriverVulkan,
                Constants.BUILTIN_MESA_VERSION);

        boolean isPackageVersion = !vulkan.isEmpty()
                && !Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkan)
                && !vulkan.startsWith(Constants.ADRENOTOOLS_DRIVER_PREFIX);

        switch (type) {
            case SettingWrapper.DRIVER_TYPE_MESA -> {
                // 要求一个真实的包版本；原值是包装层一类标记时落回内置 Mesa。
                if (!isPackageVersion)
                    vulkan = Constants.BUILTIN_MESA_VERSION;
                source.set(SettingKeys.ContainerGraphicsDriverVulkan.key(),
                        new ConfigPrimitive(vulkan));
                // Mesa 包里 zink 与 turnip 同版本，OpenGL 字段跟着走。
                source.set(SettingKeys.ContainerGraphicsDriverOpenGL.key(),
                        new ConfigPrimitive(vulkan));
            }
            case SettingWrapper.DRIVER_TYPE_WRAPPER -> {
                // 包装层（含 adrenotools 子选项）经包装层加载，Vulkan 字段存包装层标记；
                // 具体用哪个 adrenotools 驱动 id 另存于 AdrenoToolsDriver 项，不受这里影响。
                if (!Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkan))
                    source.set(SettingKeys.ContainerGraphicsDriverVulkan.key(),
                            new ConfigPrimitive(Constants.BUILTIN_VULKAN_WRAPPER));
            }
            default -> {
            }
        }
    }

    /**
     * 读一个字符串设置项，缺失时返回给定默认值（不抛异常）。
     */
    @NonNull
    private static String getString(@NonNull Config config, @NonNull Config.SourceType sourceType,
                                    @NonNull SettingKeys key, @NonNull String fallback) {
        ConfigElement element = config.get(sourceType).get(key.key());
        if (element == null)
            element = config.getDefault().get(key.key());
        return element == null ? fallback : element.getAsString();
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }

    private final TextChecker resolutionTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            String regex = "^\\d+x\\d+$";
            return Pattern.matches(regex, textStr);
        }

        @Override
        public int getTipsId() {
            // TODO: 改为正确提示
            return R.string.resolution;
        }
    };

    /**
     * VKD3D 帧率上限的输入检查：0 是不限制，其余接受 1~240。
     *
     * <p>与显示刷新率那个检查器的区别在于上限不同——那个卡的是屏幕能兑现的刷新率，
     * 这里卡的是翻译层自己的渲染节拍，与屏幕无关。</p>
     */
    private final TextChecker vkd3dFrameRateTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            int fps;
            try {
                fps = Integer.parseInt(textStr);
            } catch (NumberFormatException e) {
                return false;
            }
            return fps == 0 || (fps >= 1 && fps <= 240);
        }

        @Override
        public int getTipsId() {
            return R.string.vkd3d_frame_rate_tips;
        }
    };

    /**
     * 生成一个「0 表示不限制、其余必须落在 min~max」的输入检查器。
     *
     * @param min 允许的最小值（0 之外）
     * @param max 允许的最大值
     */
    @NonNull
    private TextChecker rangeTextChecker(int min, int max) {
        return new TextChecker() {

            @Override
            public boolean check(@NonNull String textStr) {
                int value;
                try {
                    value = Integer.parseInt(textStr);
                } catch (NumberFormatException e) {
                    return false;
                }
                return value == 0 || (value >= min && value <= max);
            }

            @Override
            public int getTipsId() {
                return R.string.dxvk_number_tips;
            }
        };
    }

    /** 数值项的详情位：0 显示「不限制」，其余补上单位。 */
    @NonNull
    private String numberDetail(@NonNull ConfigElement element, int zeroResId,
                                @NonNull String unit) {
        ConfigPrimitive primitive = element.getAsConfigPrimitive();
        if (!primitive.isInt())
            return primitive.toString();
        int value = primitive.getAsInt();
        return value == 0 ? context.getString(zeroResId) : value + unit;
    }

    private final TextChecker refreshRateTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            int rate;

            try {
                rate = Integer.parseInt(textStr);
            } catch (NumberFormatException e) {
                return false;
            }

            if (rate < 0)
                return false;

            /* 0 是「自动」：实际值由 UiUtils.resolveRefreshRate() 在启动时按屏幕能力算，
             * 这里不参与范围检查。预设里它排第一项，手打 0 也认。 */
            if (rate == UiUtils.REFRESH_RATE_AUTO)
                return true;

            if (rate < 30)
                return false;

            /* 上限是这块屏当前分辨率下能兑现的最高刷新率。容器里的 weston 用它排
             * repaint 节拍，配得比面板高时每个节拍都兑现不了，合成器的采样时刻会散掉，
             * 表现为画面抽搐。读不到显示屏能力时 clamp 会原样返回 Integer.MAX_VALUE，
             * 等于不做这项限制。 */
            int limit = UiUtils.clampToDisplayRefreshRate(context, Integer.MAX_VALUE);
            return rate <= limit;
        }

        @Override
        public int getTipsId() {
            return R.string.refresh_rate_warning_description;
        }
    };

    /**
     * 显存大小校验（单位 MiB）。
     * <p>
     * 0 是合法值，表示「不写注册表、按显卡表里那条记录走」。正数上限给到 32 GiB ——
     * 再大对 wined3d 也只是一个数字，但打错一位变成本机装不下的量就没意义了。
     * </p>
     */
    private final TextChecker videoMemoryTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            int megabytes;

            try {
                megabytes = Integer.parseInt(textStr);
            } catch (NumberFormatException e) {
                return false;
            }

            return megabytes >= 0 && megabytes <= 32768;
        }

        @Override
        public int getTipsId() {
            return R.string.wined3d_video_memory_warning;
        }
    };

    /**
     * MIDI 合成器的音频驱动名校验。
     * <p>
     * 空串是合法的（Auto，不注入变量）。非空时必须形如驱动程序名：小写字母、数字、
     * 下划线或连字符。这里刻意<b>不</b>限定成某一个白名单 —— rootfs 里的 libfluidsynth.so
     * 编进了哪些驱动随构建变化（见 bionic-rootfs 的 fluidsynth/build.sh），写死白名单会在
     * 重编后把合法值挡在外面；真正不存在的驱动由 Wine 侧一条 WARN 说明。
     * </p>
     */
    private final TextChecker midiDriverTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            return textStr.isEmpty() || Pattern.matches("^[a-z0-9_-]+$", textStr);
        }

        @Override
        public int getTipsId() {
            return R.string.midi_audio_driver_description;
        }
    };

    private final DetailsFormatter percentageFormatter = element -> element.getAsInt() + "%";

    private final DetailsFormatter millisFormatter = element -> element.getAsInt() + " ms";

    @NonNull
    private LaunchMode getContentMode() {
        return switch (buildType) {
            case Container -> LaunchMode.Container;
            case Shortcut -> LaunchMode.Shortcut;
            case Standalone -> throw new IllegalArgumentException("Not support standalone.");
        };
    }
}
