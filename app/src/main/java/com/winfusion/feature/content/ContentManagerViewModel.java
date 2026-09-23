package com.winfusion.feature.content;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.winfusion.R;
import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.compression.exception.TarEntryNotFoundException;
import com.winfusion.core.wfp.RemoteContent;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.RemoteContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.content.model.WfpModel;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Installable;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UriUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 组件管理页面的任务与状态模型。
 * <p>
 * 后台任务（网络拉取、WFP 解压安装、模型构建等）只引用 ViewModel 与单例 Manager，
 * 不持有任何 View/Activity 引用；结果经 LiveData 下发，页面销毁后任务结果自然丢弃，
 * 页面旋转重建后列表与加载状态自动恢复。
 * </p>
 */
public class ContentManagerViewModel extends ViewModel {

    // 占位：远程组件仓库发布后替换为实际地址（winfusion-packages 仓库的 contents.json）
    private static final String RemoteContentsUrl =
            "https://raw.githubusercontent.com/Tux-And-Wine/winfusion-packages/main/contents.json";

    public enum Filter {
        All,
        Box64,              // for config
        Wine,               // for config
        FEX,                // for config
        DirectX_Wrapper,
        DirectX_8_to_11,    // for config
        DirectX_12,         // for config
        Graphics_Driver,
        Vulkan_Driver,      // for config
        OpenGL_Driver,      // for config
        Soundfont           // for config
    }

    private LaunchMode mode;
    private Filter modeFilter = Filter.All;
    private Filter currentFilter = Filter.All;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;
    private String selectedContentId;
    private boolean initialized;

    private volatile List<BaseContentModel> contentModels = new ArrayList<>();
    private volatile List<BaseContentModel> remoteModels = new ArrayList<>();

    private final MutableLiveData<List<BaseContentModel>> displayModels = new MutableLiveData<>();
    private final MutableLiveData<Boolean> loadingData = new MutableLiveData<>(false);
    private final MutableLiveData<String> errorData = new MutableLiveData<>();
    private final MutableLiveData<Installable> pendingInstallData = new MutableLiveData<>();
    private final MutableLiveData<Integer> toastData = new MutableLiveData<>();

    private final AtomicBoolean remoteFetchRunning = new AtomicBoolean();
    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();
    private final ExecutorService executor = WinfusionApplication.getInstance().getExecutor();

    /**
     * 初始化页面配置；页面旋转重建时 ViewModel 已有状态，不会重复调用。
     */
    public void init(@NonNull LaunchMode mode, @NonNull Filter modeFilter,
                     @Nullable SettingWrapper settingWrapper, @Nullable Container container,
                     @Nullable Shortcut shortcut) {
        if (initialized)
            return;
        this.mode = mode;
        this.modeFilter = modeFilter;
        this.settingWrapper = settingWrapper;
        this.container = container;
        this.shortcut = shortcut;
        this.selectedContentId = getSelectedContentIdFromConfig();
        initialized = true;
    }

    public boolean isInitialized() {
        return initialized;
    }

    // ---- LiveData ----

    @NonNull
    public LiveData<List<BaseContentModel>> getDisplayModels() {
        return displayModels;
    }

    @NonNull
    public LiveData<Boolean> getLoading() {
        return loadingData;
    }

    /**
     * 错误消息（一次性）；页面展示后调用 {@link #consumeError()} 清除。
     */
    @NonNull
    public LiveData<String> getError() {
        return errorData;
    }

    public void consumeError() {
        errorData.setValue(null);
    }

    /**
     * 待确认的安装内容（一次性）；页面弹出确认框后调用 {@link #consumePendingInstall()}。
     */
    @NonNull
    public LiveData<Installable> getPendingInstallConfirm() {
        return pendingInstallData;
    }

    public void consumePendingInstall() {
        pendingInstallData.setValue(null);
    }

    /**
     * 提示消息资源 id（一次性）；页面展示后调用 {@link #consumeToast()}。
     */
    @NonNull
    public LiveData<Integer> getToastMessage() {
        return toastData;
    }

    public void consumeToast() {
        toastData.setValue(null);
    }

    // ---- 页面状态查询 ----

    @NonNull
    public Filter getCurrentFilter() {
        return currentFilter;
    }

    @Nullable
    public String getSelectedContentId() {
        return selectedContentId;
    }

    @Nullable
    public SettingWrapper getSettingWrapper() {
        return settingWrapper;
    }

    // ---- 同步操作（主线程） ----

    /**
     * 按过滤条件刷新展示列表；过滤为纯内存操作，直接在当前线程完成。
     */
    public void applyFilter(@NonNull Filter filter) {
        currentFilter = filter;
        displayModels.postValue(filterModels(contentModels, filter));
    }

    /**
     * 把选中的组件写入容器/快捷方式配置并持久化。
     */
    public void selectContent(@Nullable String value) {
        if (value == null || settingWrapper == null)
            return;
        switch (modeFilter) {
            case Box64 -> settingWrapper.setContainerBox64Version(value);
            case Wine -> settingWrapper.setContainerWineVersion(value);
            case FEX -> settingWrapper.setContainerFexVersion(value);
            case DirectX_8_to_11 -> settingWrapper.setContainerGraphicsDirectXWrapper8_11(value);
            case DirectX_12 -> settingWrapper.setContainerGraphicsDirectXWrapper12(value);
            case Vulkan_Driver -> settingWrapper.setContainerGraphicsDriverVulkan(value);
            case OpenGL_Driver -> settingWrapper.setContainerGraphicsDriverOpenGL(value);
            case Soundfont -> settingWrapper.setContainerAudioMIDISoundFont(value);
        }
        selectedContentId = value;
        saveConfig();
    }

    private void saveConfig() {
        switch (mode) {
            case Container -> {
                if (container != null)
                    container.saveConfig();
            }
            case Shortcut -> {
                if (shortcut != null)
                    shortcut.saveConfig();
            }
            case Standalone -> {
                // do nothing
            }
        }
    }

    // ---- 异步操作 ----

    /**
     * 重新扫描本机组件并刷新列表。
     *
     * @param showLoading 是否驱动进度对话框（下拉刷新等场景传 false）
     */
    public void refresh(boolean showLoading) {
        setLoading(showLoading);
        submit(() -> {
            List<BaseContentModel> models =
                    buildContentModels(mode, modeFilter, remoteModels);
            contentModels = models;
            displayModels.postValue(filterModels(models, currentFilter));
            setLoading(false);
        });
    }

    /**
     * 拉取远程组件目录（仅 Standalone 页面使用），完成后自动刷新列表。
     */
    public void fetchRemoteContents() {
        // 去重：上一次远程拉取未完成时跳过，避免并发线程互相覆盖结果
        if (!remoteFetchRunning.compareAndSet(false, true))
            return;
        submit(() -> {
            try {
                List<RemoteContent> contents =
                        ContentManager.getInstance().fetchRemoteContents(RemoteContentsUrl);
                if (contents.isEmpty())
                    return;

                ArrayList<BaseContentModel> models = new ArrayList<>();
                for (RemoteContent content : contents) {
                    RemoteContentModel model = new RemoteContentModel(content);
                    model.setTitle(content.getName());
                    models.add(model);
                }
                remoteModels = models;
                refreshInternal();
            } finally {
                remoteFetchRunning.set(false);
            }
        });
    }

    /**
     * 从系统文件选择器导入 WFP / Soundfont，结果经 pendingInstallData 下发。
     */
    public void installFromUri(@NonNull Uri uri) {
        setLoading(true);
        submit(() -> {
            Installable installable = null;
            String error = null;
            try {
                // 文件名解析只读 content provider，使用 application context 即可
                String fileName = UriUtils.getFileNameFromUri(
                        WinfusionApplication.getInstance(), uri);

                if (fileName == null)
                    return;

                if (fileName.endsWith(".sf2") || fileName.endsWith(".sf3")) {
                    installable = ContentManager.getInstance().installSoundfont(uri);
                    if (installable == null)
                        error = string(R.string.invalid_file_format_description);
                } else if (fileName.endsWith(".wfp") || fileName.endsWith(".tar.xz")
                        || fileName.endsWith(".tar.zst") || fileName.endsWith("tar.gz")
                        || fileName.endsWith(".zip")) {
                    try {
                        installable = ContentManager.getInstance().installWfp(uri);
                    } catch (TarEntryNotFoundException | WfpParser.BadWfpFormatException e) {
                        error = string(R.string.wfp_broken_description);
                    } catch (IOException | CompressorException e) {
                        error = e.toString();
                    } catch (ContentManager.WfpAlreadyExistsException e) {
                        error = string(R.string.wfp_already_exists_description);
                    }
                } else {
                    error = string(R.string.invalid_file_format_description);
                }
            } finally {
                setLoading(false);
            }

            if (error != null)
                errorData.postValue(errorPrefix() + error);
            else if (installable != null)
                pendingInstallData.postValue(installable);
        });
    }

    /**
     * 解压选中 WFP 并清理旧版本产物，成功后写入配置并刷新。
     */
    public void switchWfp(@NonNull String contentId, @NonNull WfpType type,
                          @Nullable String oldId) {
        setLoading(true);
        submit(() -> {
            boolean success = false;
            try {
                ContentManager.getInstance().extractWfp(contentId, type);
                ContentManager.getInstance().pruneWfpProducts(contentId, type, oldId);
                success = true;
            } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                errorData.postValue(errorPrefix() + e);
            } finally {
                setLoading(false);
            }

            if (!success)
                return;
            selectContent(contentId);
            toastData.postValue(R.string.switch_content_success);
            refreshInternal();
        });
    }

    /**
     * 下载并安装远程组件，结果经 pendingInstallData 下发。
     */
    public void downloadRemote(@NonNull RemoteContent content) {
        setLoading(true);
        submit(() -> {
            ContentManager.WfpInstaller installer = null;
            String error = null;
            try {
                installer = ContentManager.getInstance().installRemoteContent(content, null);
            } catch (ContentManager.WfpAlreadyExistsException e) {
                error = string(R.string.wfp_already_exists_description);
            } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                error = e.toString();
            } finally {
                setLoading(false);
            }

            if (error != null)
                errorData.postValue(errorPrefix() + error);
            else if (installer != null)
                pendingInstallData.postValue(installer);
        });
    }

    // ---- 内部实现 ----

    /** 远程拉取或切换成功后的内部刷新，不弹进度对话框。 */
    private void refreshInternal() {
        List<BaseContentModel> models = buildContentModels(mode, modeFilter, remoteModels);
        contentModels = models;
        displayModels.postValue(filterModels(models, currentFilter));
    }

    private void setLoading(boolean loading) {
        loadingData.postValue(loading);
    }

    private void submit(@NonNull Runnable task) {
        Future<?>[] holder = new Future<?>[1];
        Future<?> future = executor.submit(() -> {
            try {
                task.run();
            } finally {
                activeTasks.remove(holder[0]);
            }
        });
        holder[0] = future;
        activeTasks.add(future);
    }

    @Nullable
    private String getSelectedContentIdFromConfig() {
        if (settingWrapper == null)
            return null;
        return switch (modeFilter) {
            case All, DirectX_Wrapper, Graphics_Driver -> null;
            case Box64 -> settingWrapper.getContainerBox64Version();
            case Wine -> settingWrapper.getContainerWineVersion();
            case FEX -> settingWrapper.getContainerFexVersion();
            case DirectX_8_to_11 -> settingWrapper.getContainerGraphicsDirectXWrapper8_11();
            case DirectX_12 -> settingWrapper.getContainerGraphicsDirectXWrapper12();
            case Vulkan_Driver -> settingWrapper.getContainerGraphicsDriverVulkan();
            case OpenGL_Driver -> settingWrapper.getContainerGraphicsDriverOpenGL();
            case Soundfont -> settingWrapper.getContainerAudioMIDISoundFont();
        };
    }

    private static String string(int resId) {
        return WinfusionApplication.getInstance().getString(resId);
    }

    private static String errorPrefix() {
        return string(R.string.install_failed) + ": ";
    }

    // ---- 纯数据构建（无 UI 依赖） ----

    @NonNull
    private static List<BaseContentModel> buildContentModels(@NonNull LaunchMode mode,
                                                             @NonNull Filter modeFilter,
                                                             @NonNull List<BaseContentModel> remoteModels) {
        List<BaseContentModel> models = ContentManager.getInstance().generateModels();
        if (mode == LaunchMode.Standalone) {
            List<BaseContentModel> wfpModels = new ArrayList<>();
            for (BaseContentModel model : models) {
                if (model instanceof WfpModel)
                    wfpModels.add(model);
            }
            models = wfpModels;
            models.addAll(remoteModels);
        }
        if (mode == LaunchMode.Shortcut || mode == LaunchMode.Container) {
            for (BaseContentModel model : models)
                model.setSelectable(true);
            addBuiltinCandidates(modeFilter, models);
        }
        models.sort((a, b) -> {
            // Wine 自带实现（wined3d）置顶，其余按标题排序。
            int byWineD3D = Integer.compare(wineD3DRank(a), wineD3DRank(b));
            if (byWineD3D != 0)
                return byWineD3D;
            String titleA = a.getTitle() == null ? "" : a.getTitle();
            String titleB = b.getTitle() == null ? "" : b.getTitle();
            return String.CASE_INSENSITIVE_ORDER.compare(titleA, titleB);
        });
        return models;
    }

    private static int wineD3DRank(@NonNull BaseContentModel model) {
        return model instanceof WfpModel wfpModel
                && wfpModel.getWfp().getWfpType() == WfpType.WineD3D ? 0 : 1;
    }

    /**
     * 把随 APK 内置的组件版本作为可选项加入列表。
     * 内置组件不属于 WFP，仅用于在容器/快捷方式设置中选择版本。
     */
    private static void addBuiltinCandidates(@NonNull Filter modeFilter,
                                             @NonNull List<BaseContentModel> models) {
        String category = switch (modeFilter) {
            case Box64 -> "box64";
            case Wine -> "wine";
            case FEX -> "fex";
            case DirectX_8_to_11 -> "dxvk";
            case DirectX_12 -> "vkd3d";
            case Vulkan_Driver, OpenGL_Driver -> "mesa";
            default -> null;
        };
        if (category == null)
            return;

        WfpType type = switch (category) {
            case "box64" -> WfpType.Box64;
            case "wine" -> WfpType.Wine;
            case "fex" -> WfpType.FEX;
            case "dxvk" -> WfpType.DXVK;
            case "vkd3d" -> WfpType.VKD3D;
            default -> WfpType.Mesa;
        };

        for (String version : BuiltinManager.getCandidateVersions(category)) {
            Wfp wfp = new Wfp();
            wfp.setName(version);
            wfp.setWfpType(type);

            WfpModel model = new WfpModel(wfp);
            model.setTitle(version);
            model.setSelectable(true);
            models.add(model);
        }

        // DirectX 包装器额外提供「Wine 自带实现」选项：不需要任何原生 DLL，
        // 选中后把 Wine 本体的内置 d3d DLL 复制回前缀，由 Wine 使用内置 wined3d。
        if (modeFilter == Filter.DirectX_8_to_11 || modeFilter == Filter.DirectX_12) {
            Wfp wfp = new Wfp();
            wfp.setName(Constants.BUILTIN_DX_WRAPPER);
            wfp.setWfpType(WfpType.WineD3D);

            WfpModel model = new WfpModel(wfp);
            model.setTitle(string(R.string.wined3d));
            model.setSelectable(true);
            models.add(model);
        }
    }

    @NonNull
    private static List<BaseContentModel> filterModels(@NonNull List<BaseContentModel> models,
                                                       @NonNull Filter filter) {
        ArrayList<BaseContentModel> list = new ArrayList<>();
        if (filter == Filter.All) {
            list.addAll(models);
        } else if (filter == Filter.Box64) {
            applyFilterWfp(list, models, Set.of(WfpType.Box64));
        } else if (filter == Filter.Wine) {
            applyFilterWfp(list, models, Set.of(WfpType.Wine));
        } else if (filter == Filter.FEX) {
            applyFilterWfp(list, models, Set.of(WfpType.FEX));
        } else if (filter == Filter.DirectX_Wrapper) {
            applyFilterWfp(list, models, Set.of(WfpType.DXVK, WfpType.VKD3D, WfpType.WineD3D));
        } else if (filter == Filter.DirectX_8_to_11) {
            applyFilterWfp(list, models, Set.of(WfpType.DXVK, WfpType.WineD3D));
        } else if (filter == Filter.DirectX_12) {
            applyFilterWfp(list, models, Set.of(WfpType.VKD3D, WfpType.WineD3D));
        } else if (filter == Filter.Graphics_Driver) {
            applyFilterWfp(list, models, Set.of(WfpType.Mesa, WfpType.MesaTurnip, WfpType.MesaVenus,
                    WfpType.MesaWrapper, WfpType.MesaZink, WfpType.MesaVirGL));
        } else if (filter == Filter.Vulkan_Driver) {
            applyFilterWfp(list, models, Set.of(WfpType.Mesa, WfpType.MesaTurnip,
                    WfpType.MesaVenus, WfpType.MesaWrapper));
        } else if (filter == Filter.OpenGL_Driver) {
            applyFilterWfp(list, models, Set.of(WfpType.Mesa, WfpType.MesaZink, WfpType.MesaVirGL));
        } else if (filter == Filter.Soundfont) {
            for (BaseContentModel model : models) {
                if (model instanceof SoundfontModel)
                    list.add(model);
            }
        }
        return list;
    }

    private static void applyFilterWfp(@NonNull List<BaseContentModel> list,
                                       @NonNull List<BaseContentModel> models,
                                       @NonNull Set<WfpType> types) {
        for (BaseContentModel model : models) {
            if (model instanceof WfpModel wfpModel && types.contains(wfpModel.getWfp().getWfpType()))
                list.add(model);
            else if (model instanceof RemoteContentModel remoteContentModel &&
                    types.contains(remoteContentModel.getContent().getType()))
                list.add(model);
        }
    }

    @Nullable
    public static String getContentId(@NonNull BaseContentModel model) {
        if (model instanceof SoundfontModel soundfontModel)
            return soundfontModel.getFileName();
        else if (model instanceof WfpModel wfpModel)
            return wfpModel.getWfp().toIdentifier();
        else
            return null;
    }

    @Override
    protected void onCleared() {
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
    }
}
