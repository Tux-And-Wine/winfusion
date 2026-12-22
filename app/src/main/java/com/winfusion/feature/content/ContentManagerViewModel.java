package com.winfusion.feature.content;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.winfusion.R;
import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.adrenotools.AdrenoToolsDriver;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.compression.exception.TarEntryNotFoundException;
import com.winfusion.core.wfp.Downloader;
import com.winfusion.core.wfp.RemoteContent;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.content.model.AdrenoToolsDriverModel;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.BuiltinContentModel;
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
import java.util.Locale;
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

    private static final String TAG = "ContentsViewModel";

    // 远程组件目录（wfp 仓库的 contents.json）
    private static final String RemoteContentsUrl =
            "https://raw.githubusercontent.com/Tux-And-Wine/wfp-winfusion/main/contents.json";

    public enum Filter {
        All,
        Box64,              // for config
        Wine,               // for config
        FEX,                // for config
        Box64EC,            // for config：ARM64EC 下的 64 位（x86-64）后端增量包
        WowBox64,           // for config：ARM64EC 下的 32 位（wow64）后端增量包
        DirectX_Wrapper,
        DirectX_8_to_11,    // for config
        DirectX_12,         // for config
        Graphics_Driver,    // 旧的图形驱动聚合页，下拉里已不再提供
        Vulkan_Driver,      // for config
        OpenGL_Driver,      // for config
        /**
         * adrenotools 驱动。它不在 wfp 体系里：没有 info.json、没有 WfpType，
         * 包格式是模拟器用的 zip（meta.json + 驱动 .so），所以单独成页。
         */
        AdrenoTools,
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
    private final MutableLiveData<RemoteDownloadState> downloadStateData = new MutableLiveData<>();

    private final AtomicBoolean remoteFetchRunning = new AtomicBoolean();
    private final AtomicBoolean remoteDownloadRunning = new AtomicBoolean();
    @Nullable
    private volatile Downloader.Cancellation activeDownload;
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
     * 远程组件下载状态；为 null 表示没有下载在进行。
     */
    @NonNull
    public LiveData<RemoteDownloadState> getDownloadState() {
        return downloadStateData;
    }

    /**
     * 远程组件下载进度；percent 小于 0 表示总大小未知，进度不确定。
     */
    public static final class RemoteDownloadState {

        @NonNull
        public final String name;
        public final int percent;

        public RemoteDownloadState(@NonNull String name, int percent) {
            this.name = name;
            this.percent = percent;
        }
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
     * <p>
     * 传模型而不是只传字符串：聚合页（「全部」/「DirectX 包装器」/「图形驱动」）没有对应的
     * 单一设置项，只能按条目自身的类型分派。以前这些页面在 switch 里没有分支，选中只改了
     * {@code selectedContentId}，配置里还是旧值 —— 表现就是「点了 dxvk-1.10.3，刷新后还是
     * dxvk-2.4.1」。
     * </p>
     */
    public void selectContent(@Nullable BaseContentModel model) {
        if (model == null)
            return;
        String value = getContentId(model);
        if (value == null)
            return;
        // 导入的 adrenotools 驱动是「Vulkan 包装层」的子选项：选中它就必须让 Vulkan 驱动
        // 走 wrapper，否则这个选择不生效。所以两项一起写，不走下面的类型分派。
        if (model instanceof AdrenoToolsDriverModel driverModel) {
            if (settingWrapper != null) {
                // 驱动类型一并切到 Wrapper：Adrenotools 是包装层的子选项，不是独立类型。
                // 只改 Vulkan 字段会让类型停在 Mesa，用户回到设置页看到的仍是 Mesa 界面。
                settingWrapper.setContainerGraphicsDriverType(
                        SettingWrapper.DRIVER_TYPE_WRAPPER);
                settingWrapper.setContainerGraphicsDriverVulkan(Constants.BUILTIN_VULKAN_WRAPPER);
                settingWrapper.setContainerGraphicsAdrenoToolsDriver(driverModel.getMeta().id);
            }
            selectedContentId = driverModel.getMeta().id;
            saveConfig();
            return;
        }
        WfpType type = null;
        if (model instanceof WfpModel wfpModel)
            type = wfpModel.getWfp().getWfpType();
        applySelection(value, type, null);
    }

    /**
     * 已知值、不知道类型时的入口（远程组件安装完成后按当前页面语义写入）。
     */
    public void selectContent(@Nullable String value) {
        applySelection(value, null, null);
    }

    /**
     * @param target 明确的目标设置项；为 null 时按当前页 {@link #modeFilter} 判断。
     *               两张聚合页（DirectX 包装器 / 图形驱动）没有一一对应的设置项，
     *               这时才按条目自身的 {@code type} 分派。
     */
    private void applySelection(@Nullable String value, @Nullable WfpType type,
                                @Nullable Filter target) {
        if (value == null || settingWrapper == null)
            return;

        boolean resolved = true;
        switch (target != null ? target : modeFilter) {
            case Box64 -> settingWrapper.setContainerBox64Version(value);
            case Wine -> settingWrapper.setContainerWineVersion(value);
            case FEX -> settingWrapper.setContainerFexVersion(value);
            case Box64EC -> settingWrapper.setContainerBox64EcVersion(value);
            case WowBox64 -> settingWrapper.setContainerWowBox64Version(value);
            case DirectX_8_to_11 -> settingWrapper.setContainerGraphicsDirectXWrapper8_11(value);
            case DirectX_12 -> settingWrapper.setContainerGraphicsDirectXWrapper12(value);
            case Vulkan_Driver -> settingWrapper.setContainerGraphicsDriverVulkan(value);
            case OpenGL_Driver -> settingWrapper.setContainerGraphicsDriverOpenGL(value);
            // Adrenotools 页里的「不使用」项：值是空串，表示由包装层直接调用系统 Vulkan。
            // 导入的 zip 驱动走 selectContent 里的 AdrenoToolsDriverModel 分支，不到这里。
            case AdrenoTools -> settingWrapper.setContainerGraphicsAdrenoToolsDriver(value);
            // 以下三个是聚合过滤，没有一一对应的设置项，下面按条目类型分派
            case All, DirectX_Wrapper, Graphics_Driver -> resolved = false;
            // Soundfont 不走这里：容器加载的是一组音色库，单选表达不了，
            // 管理页里音色库也没有单选圆点（见 buildContentModels）。
            // 导入后自动加入加载列表走 addSoundfontToLoad()。
            case Soundfont -> {
            }
        }

        if (!resolved && type != null) {
            switch (type) {
                case Box64 -> settingWrapper.setContainerBox64Version(value);
                case Wine -> settingWrapper.setContainerWineVersion(value);
                case FEX -> settingWrapper.setContainerFexVersion(value);
                case Box64EC -> settingWrapper.setContainerBox64EcVersion(value);
                case WowBox64 -> settingWrapper.setContainerWowBox64Version(value);
                // wined3d 不再是组件类型，它只是 DirectX 8-11 里的一个取值
                // （BuiltinContentModel，类型记为 DXVK），所以这里只剩 DXVK / VKD3D。
                case DXVK -> settingWrapper.setContainerGraphicsDirectXWrapper8_11(value);
                case VKD3D -> settingWrapper.setContainerGraphicsDirectXWrapper12(value);
                // mesa 的五个子类型已并入 Mesa，聚合页上无从判断这个包该当 OpenGL
                // 还是 Vulkan 驱动（两个设置项互相独立）。沿用收敛前裸 Mesa 的映射
                // 写 OpenGL 项；要指定 Vulkan 驱动请从「Vulkan 驱动」页选，
                // 那条路径由上面按 modeFilter 写对。
                case Mesa -> settingWrapper.setContainerGraphicsDriverOpenGL(value);
                case Unknown -> {
                    return;
                }
            }
        }

        selectedContentId = value;
        saveConfig();
    }

    /**
     * 把刚导入的音色库加入「加载的音色库」列表，追加在最后。
     * <p>
     * 追加而不是替换：容器里加载的是一组音色库，替换会把用户之前勾好的组合悄悄清掉。
     * 排在最后也正好让它最优先 —— FluidSynth 把后加载的库插在最前、查音色时取第一个匹配，
     * 所以后加载的会遮住先加载的同 bank/program 音色，而刚导入的库通常就是想立刻听到的那个。
     * 不想要了在设置页取消勾选即可。
     * </p>
     *
     * @param fileName 音色库文件名，即它在 {@code contents/soundfont} 下的名字
     * @return {@code true} 表示已写进加载列表；{@code false} 表示这个页面没有容器上下文
     *         （音色库管理页是 Standalone 打开的），调用方得提示用户去容器设置里勾选
     */
    public boolean addSoundfontToLoad(@NonNull String fileName) {
        if (settingWrapper == null)
            return false;
        List<String> names = new ArrayList<>(settingWrapper.getContainerAudioMIDISoundFonts());
        if (!names.contains(fileName))
            names.add(fileName);
        settingWrapper.setContainerAudioMIDISoundFonts(names);
        saveConfig();
        return true;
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

                if (fileName == null) {
                    Log.w(TAG, "Cannot resolve the file name of: " + uri);
                    error = string(R.string.invalid_file_format_description);
                } else {
                    String lowerName = fileName.toLowerCase(Locale.ROOT);

                    if (lowerName.endsWith(".sf3")) {
                        // 这份 rootfs 里的 fluidsynth 没编 ogg/vorbis（build.sh 的 deps 只有
                        // alsa-lib 与 pulseaudio，且 -Denable-libsndfile=OFF），SF3 解不开。
                        // 以前它照样能被导入，然后在启动时被 AudioSession 静默跳过 ——
                        // 表现就是「导入成功了，音色却没变」，这里直接说清楚。
                        error = string(R.string.sf3_unsupported_description);
                    } else if (lowerName.endsWith(".sf2")) {
                        installable = ContentManager.getInstance().installSoundfont(uri);
                        if (installable == null)
                            error = string(R.string.invalid_file_format_description);
                    } else if (modeFilter == Filter.AdrenoTools) {
                        // 这个分类只收 adrenotools 驱动包：模拟器格式的 zip（meta.json + 驱动 so）。
                        // 别的格式在这里没有意义，直接说清楚，不要再丢给 wfp 流程去猜。
                        if (!lowerName.endsWith(".zip")) {
                            error = string(R.string.adrenotools_zip_only_description);
                        } else {
                            AdrenoToolsDriver.Meta meta = AdrenoToolsDriver.install(uri);
                            if (meta == null) {
                                error = string(R.string.adrenotools_invalid_description);
                            } else {
                                Log.i(TAG, "Installed adrenotools driver: " + meta.id);
                                toastData.postValue(R.string.install_success_description);
                                refreshInternal();
                            }
                        }
                    } else if (modeFilter != Filter.Soundfont) {
                        // 先按模拟器驱动包试（zip 内 meta.json）。刻意不看后缀：从浏览器/
                        // 聊天软件下载下来的文件名经常被改，按后缀判会把包直接挡在门外。
                        // 不是这种包时 install 返回 null（含「根本不是 zip」），继续走 WFP 判断。
                        AdrenoToolsDriver.Meta adrenoTools = AdrenoToolsDriver.install(uri);
                        if (adrenoTools != null) {
                            Log.i(TAG, "Installed adrenotools driver: " + adrenoTools.id);
                            toastData.postValue(R.string.install_success_description);
                            refreshInternal();
                        } else if (lowerName.endsWith(".wfp") || lowerName.endsWith(".tar.xz")
                                || lowerName.endsWith(".tar.zst") || lowerName.endsWith("tar.gz")
                                || lowerName.endsWith(".zip")) {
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
                    } else {
                        error = string(R.string.invalid_file_format_description);
                    }
                }
            } catch (Throwable t) {
                // 交给线程池的任务抛了异常就再没人回话：进度条消失、确认框永远不来。
                // 全部兜住并显示出来，「导入了却什么都没发生」才有得查。
                Log.e(TAG, "Failed to install content from " + uri, t);
                error = String.valueOf(t);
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
            // 这里有明确的类型，聚合页也能落到正确的设置项上
            applySelection(contentId, type, null);
            toastData.postValue(R.string.switch_content_success);
            refreshInternal();
        });
    }

    /**
     * 下载并安装远程组件，结果经 pendingInstallData 下发；下载期间通过
     * {@link #getDownloadState()} 上报进度，可调用 {@link #cancelRemoteDownload()} 取消。
     */
    public void downloadRemote(@NonNull RemoteContent content) {
        if (!remoteDownloadRunning.compareAndSet(false, true))
            return;

        Downloader.Cancellation cancellation = new Downloader.Cancellation();
        activeDownload = cancellation;
        downloadStateData.postValue(new RemoteDownloadState(content.getName(), -1));

        submit(() -> {
            ContentManager.WfpInstaller installer = null;
            String error = null;
            final int[] lastPercent = {Integer.MIN_VALUE};
            try {
                installer = ContentManager.getInstance().installRemoteContent(content,
                        (total, current) -> {
                            if (cancellation.isCancelled())
                                return;
                            int percent = total > 0
                                    ? (int) Math.min(100, current * 100 / total) : -1;
                            if (percent == lastPercent[0])
                                return;
                            lastPercent[0] = percent;
                            downloadStateData.postValue(
                                    new RemoteDownloadState(content.getName(), percent));
                        },
                        cancellation);
            } catch (ContentManager.WfpAlreadyExistsException e) {
                if (!cancellation.isCancelled())
                    error = string(R.string.wfp_already_exists_description);
            } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                if (!cancellation.isCancelled())
                    error = e.toString();
            } finally {
                if (activeDownload == cancellation)
                    activeDownload = null;
                downloadStateData.postValue(null);
                remoteDownloadRunning.set(false);
            }

            if (cancellation.isCancelled()) {
                ContentManager.getInstance().clearInstallCache();
                return;
            }
            if (error != null)
                errorData.postValue(errorPrefix() + error);
            else if (installer != null)
                pendingInstallData.postValue(installer);
        });
    }

    /** 取消正在进行的远程下载；没有下载时无动作。 */
    public void cancelRemoteDownload() {
        Downloader.Cancellation cancellation = activeDownload;
        if (cancellation != null)
            cancellation.cancel();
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
            case Box64EC -> settingWrapper.getContainerBox64EcVersion();
            case WowBox64 -> settingWrapper.getContainerWowBox64Version();
            case DirectX_8_to_11 -> settingWrapper.getContainerGraphicsDirectXWrapper8_11();
            case DirectX_12 -> settingWrapper.getContainerGraphicsDirectXWrapper12();
            case Vulkan_Driver -> settingWrapper.getContainerGraphicsDriverVulkan();
            case OpenGL_Driver -> settingWrapper.getContainerGraphicsDriverOpenGL();
            case AdrenoTools -> settingWrapper.getContainerGraphicsAdrenoToolsDriver();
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
            // 「全部」那页（设置主页的「组件管理」）只列可安装的 WFP 组件：音色库不是组件，
            // 混在里面点进去也没有「切换版本」的意义。而按 Filter.Soundfont 打开的
            // 「MIDI 音色库管理」要的恰好相反 —— 只列音色库、一个组件都不列。
            boolean soundfontOnly = modeFilter == Filter.Soundfont;
            List<BaseContentModel> kept = new ArrayList<>();
            for (BaseContentModel model : models) {
                if (soundfontOnly ? model instanceof SoundfontModel : model instanceof WfpModel)
                    kept.add(model);
            }
            models = kept;
            // 远程目录里只有组件，音色库页面用不上；已安装的同名同类型组件直接显示本地
            // 的 WfpModel（已安装），不要再追加一份远程条目，否则安装后会多出一行。
            if (!soundfontOnly) {
                for (BaseContentModel remoteModel : remoteModels) {
                    if (remoteModel instanceof RemoteContentModel remoteContentModel
                            && isInstalled(remoteContentModel, models))
                        continue;
                    models.add(remoteModel);
                }
            }
        }
        if (mode == LaunchMode.Shortcut || mode == LaunchMode.Container) {
            // 音色库不设为可选中：容器加载的是<b>一组</b>音色库（配置里存的是逗号分隔的名字），
            // 一个单选圆点表达不了它。选哪几个由设置页的「加载的音色库」对话框负责，
            // 管理页这边只留「导入 / 详情 / 删除」，行点击直接出菜单。
            for (BaseContentModel model : models)
                model.setSelectable(!(model instanceof SoundfontModel));
            addBuiltinCandidates(modeFilter, models);
        }

        // 导入的 adrenotools 驱动：它不在 wfp 体系里，只在「全部」与它自己的分类页里出现。
        // 这里与启动模式无关 —— 容器/快捷方式设置里的「Adrenotools 驱动」项也跳到这里来选，
        // 而那条路径是 Container/Shortcut 模式。
        if (modeFilter == Filter.All || modeFilter == Filter.AdrenoTools) {
            boolean selectable = mode == LaunchMode.Shortcut || mode == LaunchMode.Container;
            for (AdrenoToolsDriver.Meta meta : AdrenoToolsDriver.list()) {
                AdrenoToolsDriverModel driverModel = new AdrenoToolsDriverModel(meta);
                driverModel.setTitle(meta.name);
                driverModel.setSelectable(selectable);
                models.add(driverModel);
            }
        }

        // 按标题倒序：这些页面的标题就是版本号，倒序即新版本在上。
        models.sort((a, b) -> {
            String titleA = a.getTitle() == null ? "" : a.getTitle();
            String titleB = b.getTitle() == null ? "" : b.getTitle();
            return String.CASE_INSENSITIVE_ORDER.compare(titleB, titleA);
        });

        // 「不使用」放在排序之后插到最前：它是 Adrenotools 的默认状态，也是选过某个
        // 驱动之后唯一能退回去的路径（容器下没有清除按钮，清除按钮只在本地配置时有）。
        // 取值是空串，与配置里的默认值一致。只有在能选的地方才加，管理页不加。
        if (modeFilter == Filter.AdrenoTools
                && (mode == LaunchMode.Shortcut || mode == LaunchMode.Container)) {
            BuiltinContentModel noneModel = new BuiltinContentModel("", WfpType.Unknown);
            noneModel.setTitle(string(R.string.vulkan_adrenotools_none));
            noneModel.setBuiltin(true);
            noneModel.setSelectable(true);
            models.add(0, noneModel);
        }
        return models;
    }

    private static boolean isInstalled(@NonNull RemoteContentModel remoteContentModel,
                                       @NonNull List<BaseContentModel> models) {
        RemoteContent content = remoteContentModel.getContent();
        for (BaseContentModel model : models) {
            if (model instanceof WfpModel wfpModel
                    && wfpModel.getWfp().getWfpType() == content.getType()
                    && content.getName().equals(wfpModel.getWfp().toIdentifier()))
                return true;
        }
        return false;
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
            case Box64EC -> "box64ec";
            case WowBox64 -> "wowbox64";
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
            case "box64ec" -> WfpType.Box64EC;
            case "wowbox64" -> WfpType.WowBox64;
            case "dxvk" -> WfpType.DXVK;
            case "vkd3d" -> WfpType.VKD3D;
            default -> WfpType.Mesa;
        };

        for (String version : BuiltinManager.getCandidateVersions(category)) {
            BuiltinContentModel model = new BuiltinContentModel(version, type);
            model.setTitle(version);
            model.setBuiltin(true);
            model.setSelectable(true);
            models.add(model);
        }

        // 这里不再提供「Wine 自带实现（wined3d）」选项。
        //
        // wined3d 已经提升为图形页的「DX 封装类型」这一级选择（与 DXVK & VKD3D 并列）：
        // 在那里选 WineD3D 就完全不使用任何封装。如果这里再列一遍，用户在
        // 「DXVK 版本设置」里也能选到 wined3d，两处各选一次、含义还会打架 ——
        // 和当初把 Vulkan Wrapper 放进 Mesa 版本列表是同一类问题。
        //
        // 这两个列表现在只列真正的封装包：DXVK（DX 8-11）与 VKD3D（DX 12）。

        // 「Vulkan Wrapper」不再作为这里的一个选项：包装层不是驱动包，而是和
        // mesa / adrenotools 平级的一整套驱动类型，由设置页「驱动类型」选择。
        // 放在这个列表里会让用户在「Mesa 版本」里看到包装层，两处各选一次是矛盾的。
        //
        // adrenotools 驱动也不在这里列：它在自己的分类页（Filter.AdrenoTools）与「全部」里，
        // 见 buildContentModels。这一页只列 mesa 驱动包。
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
        } else if (filter == Filter.Box64EC) {
            applyFilterWfp(list, models, Set.of(WfpType.Box64EC));
        } else if (filter == Filter.WowBox64) {
            applyFilterWfp(list, models, Set.of(WfpType.WowBox64));
        } else if (filter == Filter.DirectX_Wrapper) {
            applyFilterWfp(list, models, Set.of(WfpType.DXVK, WfpType.VKD3D));
        } else if (filter == Filter.DirectX_8_to_11) {
            applyFilterWfp(list, models, Set.of(WfpType.DXVK));
        } else if (filter == Filter.DirectX_12) {
            applyFilterWfp(list, models, Set.of(WfpType.VKD3D));
        } else if (filter == Filter.Graphics_Driver || filter == Filter.Vulkan_Driver
                || filter == Filter.OpenGL_Driver) {
            applyFilterWfp(list, models, Set.of(WfpType.Mesa));
        } else if (filter == Filter.AdrenoTools) {
            for (BaseContentModel model : models) {
                // 「不使用」用 BuiltinContentModel（取值为空串）表达，别在这里筛掉。
                if (model instanceof AdrenoToolsDriverModel
                        || model instanceof BuiltinContentModel)
                    list.add(model);
            }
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
            else if (model instanceof BuiltinContentModel builtinContentModel
                    && types.contains(builtinContentModel.getWfpType()))
                list.add(model);
            else if (model instanceof RemoteContentModel remoteContentModel &&
                    types.contains(remoteContentModel.getContent().getType()))
                list.add(model);
            else if (model instanceof AdrenoToolsDriverModel)
                // 驱动包没有 WfpType，图形驱动相关的过滤里一律保留（挂载/卸载都要能选到）
                list.add(model);
        }
    }

    @Nullable
    public static String getContentId(@NonNull BaseContentModel model) {
        if (model instanceof SoundfontModel soundfontModel)
            return soundfontModel.getFileName();
        else if (model instanceof WfpModel wfpModel)
            return wfpModel.getWfp().toIdentifier();
        else if (model instanceof AdrenoToolsDriverModel driverModel)
            // 存的是驱动 id：它与「Vulkan 包装层」是两个独立设置项，不再拼前缀
            return driverModel.getMeta().id;
        else if (model instanceof BuiltinContentModel builtinContentModel)
            return builtinContentModel.getId();
        else
            return null;
    }

    @Override
    protected void onCleared() {
        Downloader.Cancellation cancellation = activeDownload;
        if (cancellation != null)
            cancellation.cancel();
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
    }
}
