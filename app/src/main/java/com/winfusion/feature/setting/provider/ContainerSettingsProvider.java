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
import com.winfusion.activity.FEXPresetEditorActivity;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.core.fex.FEXPreset;
import com.winfusion.core.fex.FEXPresetManager;
import com.winfusion.core.fex.exception.FEXProfileBadFormatException;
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
import com.winfusion.feature.setting.DrivesActivity;
import com.winfusion.feature.setting.WallpaperActivity;
import com.winfusion.feature.setting.EnvVarsActivity;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.AutoTextModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SliderModel;
import com.winfusion.feature.setting.model.SubModel;
import com.winfusion.feature.setting.model.action.ActivityAction;
import com.winfusion.feature.setting.model.common.DetailsFormatter;
import com.winfusion.feature.setting.model.common.IntegerElementCreator;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.TextChecker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 容器设置项提供器，用于提供专用于容器和快照的设置项。
 */
public class ContainerSettingsProvider implements SettingsProvider {

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE | FLAG_SHOW_DESCRIPTION;
    private static final int FLAG_DETAIL = FLAG_NORMAL | FLAG_SHOW_DETAILS;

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
    private Container container;
    private Runnable modelRefreshListener;
    private final List<SingleChoiceModel> dynamicModels = new ArrayList<>();

    /**
     * 构造函数。
     *
     * @param context   上下文
     * @param config    配置对象
     * @param buildType 构造目标
     * @throws IllegalArgumentException 如果 buildType 是 {@link LaunchMode#Standalone}
     */
    public ContainerSettingsProvider(@NonNull Context context, @NonNull Config config,
                                     @NonNull LaunchMode buildType) {
        this.context = context;
        this.config = config;
        this.buildType = buildType;
        // DirectX 包装器值的显示格式化：{@code builtin} 显示为「Wine 自带实现」，
        // 其它值（dxvk / vkd3d 版本）原样显示。
        this.dxWrapperFormatter = element -> {
            String value = element.getAsString();
            return Constants.BUILTIN_DX_WRAPPER.equals(value)
                    ? context.getString(R.string.wined3d) : value;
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
                        SettingKeys.ContainerAudio.key(),
                        SettingKeys.ContainerGraphics.key(),
                        SettingKeys.ContainerWine.key(),
                        arm64ec ? SettingKeys.ContainerFEX.key() : SettingKeys.ContainerBox64.key(),
                        SettingKeys.LabelDrives.key(),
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
                        SettingKeys.ContainerDisplayRendererBackend.key()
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
                        .setElementCreator(IntegerElementCreator.INSTANCE)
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

        // container -> audio
        GroupModel audioModel = new GroupModel.Builder(SettingKeys.ContainerAudio.key())
                .setIcon(R.drawable.ic_tune)
                .setTitle(R.string.audio)
                .setDescription(R.string.container_audio_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.ContainerAudioBackend.key(),
                        SettingKeys.ContainerAudioVolumeGain.key(),
                        SettingKeys.LabelMIDI.key(),
                        SettingKeys.LabelMIDISoundfont.key(),
                        SettingKeys.ContainerAudioMIDIVolumeGain.key()
                )
                .create();
        audioModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(audioModel);

        // container -> audio -> backend
        add(
                new SingleChoiceModel.Builder(SettingKeys.ContainerAudioBackend.key(), config)
                        .setTitle(R.string.audio_backend)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.audioBackendNames)
                        .setChoiceValuesId(R.array.audioBackendValues)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> audio -> volume gain
        add(
                new SliderModel.Builder(SettingKeys.ContainerAudioVolumeGain.key(), config)
                        .setTitle(R.string.audio_volume_gain)
                        .setDescription(R.string.audio_volume_gain_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(-50)
                        .setValueTo(50)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> audio -> label midi
        add(
                new LabelModel.Builder(SettingKeys.LabelMIDI.key(), R.string.midi)
                        .create()
        );

        // container -> audio -> choose midi soundfont
        add(
                new ActionModel.Builder(SettingKeys.LabelMIDISoundfont.key())
                        .setTitle(R.string.choose_soundfont)
                        .setDescription(R.string.audio_midi_soundfont_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerAudioMIDISoundFont.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.Soundfont.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> audio -> midi volume gain
        add(
                new SliderModel.Builder(SettingKeys.ContainerAudioMIDIVolumeGain.key(), config)
                        .setTitle(R.string.midi_volume_gain)
                        .setDescription(R.string.audio_midi_volume_gain_description)
                        .setFlags(FLAG_DETAIL)
                        .setValueFrom(-50)
                        .setValueTo(50)
                        .setValueStep(1)
                        .setDetailsFormatter(percentageFormatter)
                        .setDefaultSource(sourceType)
                        .create()
        );

        // container -> graphics
        GroupModel graphicsModel = new GroupModel.Builder(SettingKeys.ContainerGraphics.key())
                .setIcon(R.drawable.ic_developer_board)
                .setTitle(R.string.graphics)
                .setDescription(R.string.container_graphics_description)
                .setFlags(FLAG_NORMAL)
                .setChildrenKeys(
                        SettingKeys.LabelOpenGL.key(),
                        SettingKeys.LabelOpenGLChoose.key(),
                        SettingKeys.LabelDirectXWrapper.key(),
                        SettingKeys.LabelDirectXWrapper8_11Choose.key(),
                        SettingKeys.LabelDirectXWrapper12Choose.key()
                )
                .create();
        graphicsModel.setIconTintAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        add(graphicsModel);

        add(
                new LabelModel.Builder(SettingKeys.LabelOpenGL.key(), R.string.graphics_driver)
                        .create()
        );

        add(
                new ActionModel.Builder(SettingKeys.LabelOpenGLChoose.key())
                        .setTitle(R.string.graphics_driver)
                        .setDescription(R.string.graphics_driver_description)
                        .setFlags(FLAG_DETAIL)
                        .setSubModel(
                                new SubModel.Builder(SettingKeys.ContainerGraphicsDriverOpenGL.key(), config)
                                        .setDefaultSource(sourceType)
                                        .create()
                        )
                        .setActions(
                                new ActivityAction(
                                        new ContentManagerActivityArgs.Builder(
                                                getContentMode().name(),
                                                uuid,
                                                ContentManagerViewModel.Filter.OpenGL_Driver.name()
                                        ).build().toBundle(),
                                        ContentManagerActivity.class
                                )
                        )
                        .create()
        );

        // container -> graphics -> label directx wrapper
        add(
                new LabelModel.Builder(SettingKeys.LabelDirectXWrapper.key(), R.string.directx_wrapper)
                        .create()
        );

        // container -> graphics -> choose directx8_11 wrapper
        add(
                new ActionModel.Builder(SettingKeys.LabelDirectXWrapper8_11Choose.key())
                        .setTitle(R.string.choose_directx_8_11_wrapper)
                        .setDescription(R.string.graphics_directx8_11_description)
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
                        .setDescription(R.string.graphics_directx12_description)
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

        // container -> wine
        add(
                new GroupModel.Builder(SettingKeys.ContainerWine.key())
                        .setIcon(R.drawable.ic_winehq)
                        .setTitle(R.string.wine)
                        .setDescription(R.string.wine_version_description)
                        .setFlags(FLAG_NORMAL)
                        .setChildrenKeys(
                                SettingKeys.LabelWineChoose.key()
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
                                    SettingKeys.LabelBox64ManagePresets.key()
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

        // container -> fex（仅 ARM64EC）
        if (arm64ec) {
            add(
                    new GroupModel.Builder(SettingKeys.ContainerFEX.key())
                            .setIcon(R.drawable.ic_fex)
                            .setTitle(R.string.fex)
                            .setDescription(R.string.fex_description)
                            .setFlags(FLAG_NORMAL)
                            .setChildrenKeys(
                                    SettingKeys.LabelFEXChoose.key(),
                                    SettingKeys.ContainerFEXPreset.key(),
                                    SettingKeys.ContainerFEXHodll.key(),
                                    SettingKeys.LabelFEXManagePresets.key()
                            )
                            .create()
            );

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
            add(
                    new ActionModel.Builder(SettingKeys.LabelFEXChoose.key())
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
                            .create()
            );

            // container -> fex -> hodll
            add(
                    new SingleChoiceModel.Builder(SettingKeys.ContainerFEXHodll.key(), config)
                            .setTitle(R.string.fex_hodll)
                            .setDescription(R.string.fex_hodll_description)
                            .setFlags(FLAG_DETAIL)
                            .setChoiceNamesId(R.array.fexHodllNames)
                            .setChoiceValuesId(R.array.fexHodllValues)
                            .setDefaultSource(sourceType)
                            .create()
            );
        }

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

    private final TextChecker refreshRateTextChecker = new TextChecker() {

        @Override
        public boolean check(@NonNull String textStr) {
            int rate;

            try {
                rate = Integer.parseInt(textStr);
            } catch (NumberFormatException e) {
                return false;
            }

            return rate >= 30 && rate <= 1000;
        }

        @Override
        public int getTipsId() {
            return R.string.refresh_rate_warning_description;
        }
    };

    private final DetailsFormatter percentageFormatter = element -> element.getAsInt() + "%";

    @NonNull
    private LaunchMode getContentMode() {
        return switch (buildType) {
            case Container -> LaunchMode.Container;
            case Shortcut -> LaunchMode.Shortcut;
            case Standalone -> throw new IllegalArgumentException("Not support standalone.");
        };
    }
}
