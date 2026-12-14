package com.winfusion.fragment;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.navigation.NavBackStackEntry;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.adapter.CommonPropertyAdapter;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.databinding.FragmentContainerPropertiesBinding;
import com.winfusion.feature.launcher.configure.WineConfigure;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.dialog.MenuDialogFragment;
import com.winfusion.dialog.MenuDialogFragmentArgs;
import com.winfusion.dialog.WrappedDialogFragment;
import com.google.android.material.appbar.AppBarLayout;
import com.winfusion.feature.filemanager.FileManagerFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.adapter.SettingAdapter;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.SavableModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.TextModel;
import com.winfusion.feature.setting.model.action.ActivityAction;
import com.winfusion.feature.setting.model.action.BaseAction;
import com.winfusion.feature.setting.model.action.DirectionAction;
import com.winfusion.feature.setting.model.action.ExecuteAction;
import com.winfusion.feature.setting.model.action.FragmentAction;
import com.winfusion.feature.setting.provider.ContainerInfoProvider;
import com.winfusion.feature.setting.provider.ContainerSettingsProvider;
import com.winfusion.model.CommonPropertyModel;
import com.winfusion.model.MenuModel;
import com.winfusion.utils.FileNameChecker;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class ContainerPropertiesFragment extends Fragment {

    private static final String TAG = "ContainerProperties";
    private static final String PROGRESS_DIALOG_TAG = "ContainerPropertiesProgressDialog";
    private static final String DUPLICATE_PROGRESS_DIALOG_TAG = "ContainerDuplicateProgressDialog";
    /** 底部工具条滑出 / 滑回的时长。 */
    private static final long TOOLBAR_ANIM_DURATION_MS = 200L;

    private FragmentContainerPropertiesBinding binding;

    /**
     * AppBarLayout 的折叠进度回调。
     *
     * <p>必须保存引用并在 {@link #onDestroyView()} 里注销：CollapsingToolbarLayout 的折叠
     * 有惯性，页面退出后仍可能再回调一两次。回调里要读 binding 去改标题透明度，
     * 那时 binding 已经是 null，会直接 NPE 崩在点击卡片进设置页后返回的瞬间。</p>
     */
    private AppBarLayout.OnOffsetChangedListener appBarOffsetListener;
    /** 底部悬浮工具条当前是否已经滑出画面。 */
    private boolean floatingToolbarHidden;
    private ContainerPropertiesFragmentArgs args;
    private CommonPropertyAdapter adapter;
    private ArrayList<CommonPropertyModel> sourceList;
    private MutableLiveData<String> containerName;
    private Container container;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();
    private SavedStateHandle savedStateHandle;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        args = ContainerPropertiesFragmentArgs.fromBundle(getArguments());
        container = ContainerManager.getInstance().getContainerByUUID(args.getContainerUuid());
        /* 容器确实不存在时不能在这里抛异常：这个页面会出现在导航栈的恢复状态里
         * （进程被回收后重新进入 App），抛出去就是 MainActivity 起不来、每次冷启动
         * 都崩一次。界面怎么收场交给 onViewCreated。 */
        if (container == null)
            Log.w(TAG, "Container not found: " + args.getContainerUuid());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        /* 容器没了就没有任何可编辑的内容（下面每个 setup 都要 container.getConfig()），
         * 提示一句再退回上一页。 */
        if (container == null) {
            UiUtils.showShortToast(requireContext(), R.string.container_missing);
            view.post(this::leaveMissingContainer);
            return;
        }

        // 文件管理器挑选模式下回传所选文件的 DOS 路径；返回本页时由 LiveData 送达
        NavBackStackEntry entry = NavHostFragment.findNavController(this).getCurrentBackStackEntry();
        savedStateHandle = entry.getSavedStateHandle();
        savedStateHandle.<String>getLiveData(FileManagerFragment.RESULT_PICKED_FILE)
                .observe(getViewLifecycleOwner(), this::onFilePicked);
        savedStateHandle.<String>getLiveData(FileManagerFragment.RESULT_PICKED_ICON)
                .observe(getViewLifecycleOwner(), this::onIconFilePicked);
    }

    /**
     * 容器不存在时退出本页。
     *
     * <p>优先回退导航栈；没有可回退的页面（本页是恢复出来的唯一一层）时按一次返回，
     * 结束宿主 Activity。两种情况都不允许抛异常，否则又变成"App 起不来"。
     */
    private void leaveMissingContainer() {
        if (!isAdded())
            return;

        try {
            if (NavHostFragment.findNavController(this).popBackStack())
                return;
        } catch (IllegalStateException e) {
            Log.w(TAG, "Failed to pop the properties page.", e);
        }

        requireActivity().getOnBackPressedDispatcher().onBackPressed();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();

        // 先注销折叠进度监听，再释放 binding。
        // CollapsingToolbarLayout 的折叠带惯性，视图销毁后仍可能再回调一次；
        // 回调里要读 binding 改标题透明度，那时 binding 已是 null 就会 NPE。
        // 顺序不能反：binding 置空后就拿不到 AppBarLayout 的引用了。
        if (binding != null && appBarOffsetListener != null)
            binding.appbar.removeOnOffsetChangedListener(appBarOffsetListener);
        appBarOffsetListener = null;

        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
        // 任务已取消，其回调不会再执行，进度对话框必须在此关闭，
        // 否则这个不可取消的对话框会一直留在界面上
        dismissProgress();
        dismissDuplicateProgress();
        binding = null;
        adapter = null;
        sourceList = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentContainerPropertiesBinding.inflate(inflater, container, false);

        /* 容器没拿到（见 onCreate）：下面每个 setup 都会碰 container.getConfig()，
         * 这里只把壳建出来，onViewCreated 提示后退回上一页。 */
        if (this.container == null)
            return binding.getRoot();

        setupButtons();
        setupPropertyList();
        setupFloatingToolbarAutoHide();
        setupAppBarLayout();
        setupLiveData();
        updateContainerName();
        setupContainerInfo();
        updateContainerIcon();
        binding.appbar.setExpanded(true, false);

        return binding.getRoot();
    }

    private void setupAppBarLayout() {
        appBarOffsetListener = (appBarLayout, verticalOffset) -> {
            // 视图可能已经销毁（折叠有惯性，退出后仍会再回调几次），此时不能碰 binding
            if (binding == null)
                return;

            var totalScrollRange = appBarLayout.getTotalScrollRange();
            var percentage = 0f;
            if (totalScrollRange > 0) {
                var absOffset = Math.abs(verticalOffset);
                var minOffset = totalScrollRange * 0.25f;
                var maxOffset = totalScrollRange * 0.75f;
                if (absOffset <= minOffset) {
                    percentage = 0f;
                } else if (absOffset >= maxOffset) {
                    percentage = 1f;
                } else {
                    percentage = (absOffset - minOffset) / (maxOffset - minOffset);
                }
            }

            // 根据百分比动态改变自定义 View 的透明度
            binding.expandedHeaderLayout.setAlpha(1.0f - percentage);
            binding.collapsedHeaderLayout.setAlpha(percentage);
        };
        binding.appbar.addOnOffsetChangedListener(appBarOffsetListener);
    }

    private void setupButtons() {
        binding.toolbar.setNavigationOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.buttonInfo.setOnClickListener(v -> binding.appbar.setExpanded(true, true));
        binding.cardIconExpanded.setOnClickListener(v -> showIconSelectMenu());
        binding.buttonStart.setOnClickListener(v -> {
            ContainerPropertiesFragmentDirections.ActionToWine action =
                    ContainerPropertiesFragmentDirections.actionToWine(LaunchMode.Container.name(),
                            args.getContainerUuid());
            NavHostFragment.findNavController(this).navigate(action);
        });
        binding.buttonFileManager.setOnClickListener(v -> openInFileManager());
        binding.buttonShortcutAction.setOnClickListener(v -> startPickFile());
        binding.buttonClearCache.setOnClickListener(v -> confirmClearCache());
        binding.buttonDuplicate.setOnClickListener(v -> confirmDuplicateContainer());
        binding.buttonDelete.setOnClickListener(v -> confirmDeleteContainer());
    }

    private void openInFileManager() {
        ContainerPropertiesFragmentDirections.ActionToFileManager action =
                ContainerPropertiesFragmentDirections.actionToFileManager(args.getContainerUuid());
        NavHostFragment.findNavController(this).navigate(action);
    }

    private void setupPropertyList() {
        GridLayoutManager gridLayoutManager = new GridLayoutManager(getContext(),
                getResources().getInteger(R.integer.container_property_list_grid_columns));
        binding.listProperties.setLayoutManager(gridLayoutManager);
        setupModelList();
        adapter = new CommonPropertyAdapter(sourceList);
        binding.listProperties.setAdapter(adapter);
    }

    /**
     * 底部悬浮工具条随滚动方向滑出 / 滑回。
     *
     * <p>没有用 CoordinatorLayout 的 {@code HideViewOnScrollBehavior}：那个 behavior 只在
     * 列表滚到边缘、产生「消费不掉」的滚动量时才收起来，所以正常滑到底时工具条还压在
     * 最后一项上，得再滑一下才走；页面切走再回来之后更是彻底不触发。这里直接按滚动方向
     * 自己滑：往下滚就走，往上滚就回，每次进页面都从可见状态开始。</p>
     *
     * <p>列表底部另有 {@code floating_toolbar_clearance} 的留白（见
     * {@code fragment_container_properties.xml}），所以就算工具条一直挂着，最后一项也能
     * 滚到它上方，不会有点不到的地方。</p>
     */
    private void setupFloatingToolbarAutoHide() {
        // 视图是新建的，标记与位移都要归零：Fragment 实例在返回时会被复用，
        // 留着上一次的 true 会让第一次下滑被「状态没变」挡掉。
        floatingToolbarHidden = false;
        binding.linearToolbarLayout.setTranslationY(0f);

        binding.listProperties.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy > 0)
                    setFloatingToolbarHidden(true);
                else if (dy < 0)
                    setFloatingToolbarHidden(false);
            }
        });
    }

    /**
     * 把底部工具条滑出 / 滑回。
     *
     * @param hidden true 表示往下滑，工具条滑出画面
     */
    private void setFloatingToolbarHidden(boolean hidden) {
        if (binding == null || floatingToolbarHidden == hidden)
            return;
        View toolbar = binding.linearToolbarLayout;
        // 工具条贴底摆放，位移等于自身高度就整个滑出画面（高度里已经含上下 padding）。
        int distance = toolbar.getHeight();
        if (hidden && distance <= 0)
            // 还没量出高度（刚进页面就被甩了一下）：这次不动，等下一次滚动再收。
            return;
        floatingToolbarHidden = hidden;
        toolbar.animate()
                .translationY(hidden ? distance : 0f)
                .setDuration(TOOLBAR_ANIM_DURATION_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void setupLiveData() {
        containerName = new MutableLiveData<>("");
        containerName.observe(getViewLifecycleOwner(),
                s -> binding.textTitleExpanded.setText(s));
    }

    private void updateContainerName() {
        SettingWrapper wrapper = new SettingWrapper(container.getConfig());
        String name = wrapper.getContainerInfoName();
        containerName.setValue(name);
        binding.textTitleExpanded.setText(name);
    }

    /**
     * 把容器信息页（ContainerInfoProvider）的条目做成可点击 chip，点击后复用信息页同款对话框。
     */
    private void setupContainerInfo() {
        ContainerInfoProvider provider = new ContainerInfoProvider(requireContext(), container.getConfig());
        Map<String, BaseModel> models = provider.models();
        bindInfoChip(binding.chipInfoRegion, models.get(SettingKeys.ContainerInfoRegion.key()));
        bindInfoChipReadOnly(binding.chipInfoCreatedTime,
                models.get(SettingKeys.ContainerInfoCreatedTime.key()));
        // Wine 版本这一项只显示值本身（版本号，或「未创建 Wine 前缀」），
        // 不加「Wine 版本:」前缀 —— chip 本身就是个信息块，标签属于重复。
        bindInfoChipNoTitleReadOnly(binding.chipInfoWineVersion,
                models.get(SettingKeys.ContainerInfoWineVersionAtCreation.key()));
        // UUID 是内部标识，对用户没有可读意义，这里不显示（信息页同样已移除）
        binding.chipInfoUuid.setVisibility(View.GONE);
        BaseModel nameModel = models.get(SettingKeys.ContainerInfoName.key());
        binding.textTitleExpanded.setOnClickListener(v -> showModelDialog(nameModel));
        binding.buttonEditTitle.setOnClickListener(v -> showModelDialog(nameModel));
    }

    private void bindInfoChip(@NonNull Chip chip, @Nullable BaseModel model) {
        bindInfoChipText(chip, model, true);
        if (model != null)
            chip.setOnClickListener(v -> showModelDialog(model));
    }

    /**
     * 只读 chip：显示「标题: 值」，不可点击。
     *
     * <p>创建时间是建容器时写死的记录，模型 editable=false，点开只有改不了的编辑框，
     * 点了反而留下一次按下态。</p>
     */
    private void bindInfoChipReadOnly(@NonNull Chip chip, @Nullable BaseModel model) {
        bindInfoChipText(chip, model, true);
    }

    /**
     * 取值并设置文本。显示逻辑只写这一处，可点与只读的区别仅在是否绑点击。
     *
     * @param withTitle 是否拼上「标题: 」前缀
     */
    private void bindInfoChipText(@NonNull Chip chip, @Nullable BaseModel model,
                                  boolean withTitle) {
        if (model == null) {
            chip.setVisibility(View.GONE);
            return;
        }
        chip.setVisibility(View.VISIBLE);
        // 取值走模型自带的 detailsFormatter，与信息页列表保持同一套显示规则；
        // 直接读 getValue() 会绕过格式化，空值就成了一片空白（例如还没启动过、
        // Wine 前缀尚未创建时，「创建时的Wine版本」本来该显示一句状态说明）。
        String value = ((SavableModel) model).getDetailsFormatter()
                .getFormattedValue(((SavableModel) model).getValue());
        chip.setText(withTitle ? getString(model.getTitleId()) + ": " + value : value);
    }

    /**
     * 只读 chip，只显示值不拼标题。
     *
     * <p>Wine 版本是首次启动时写死的记录，模型 editable=false，不需要点击。</p>
     */
    private void bindInfoChipNoTitleReadOnly(@NonNull Chip chip, @Nullable BaseModel model) {
        bindInfoChipText(chip, model, false);
    }

    /**
     * 打开某一项设置的编辑对话框，与设置页里点同一行的行为一致：
     * 单选走列表对话框，文本走编辑对话框。
     *
     * <p>两处调用：顶部标题旁边的信息 chip（改容器名之类的容器信息），以及根列表里
     * 直接改一项设置的行（「服务档位」）。认不出来的类型不响应。</p>
     *
     * @param model 设置项模型
     */
    private void showModelDialog(@NonNull BaseModel model) {
        DialogFragment dialog;
        if (model instanceof SingleChoiceModel singleChoiceModel) {
            dialog = new com.winfusion.feature.setting.dialog.SingleChoiceDialogFragment(
                    singleChoiceModel, this::onModelChanged);
        } else if (model instanceof TextModel textModel) {
            dialog = new com.winfusion.feature.setting.dialog.EditTextDialogFragment(
                    textModel, this::onModelChanged);
        } else {
            return;
        }
        dialog.show(getParentFragmentManager(), null);
    }

    /**
     * 对话框关闭后把模型写入的配置落盘，并刷新 chip 文本、容器列表与属性列表。
     *
     * <p>属性列表必须重绑：根级那些能直接改值的行（「服务档位」最典型）把当前值写在详情位上，
     * 而详情是 {@code bind} 里向模型现场求值的。只落盘不通知的话，模型的值已经变了、界面上
     * 还是旧值，得退出页面再进来才刷新 —— 与设置页里同一项改完立刻变的观感对不上。</p>
     */
    private void onModelChanged() {
        if (binding == null)
            return;
        container.saveConfig();
        ContainerManager.getInstance().notifyContainersChanged();
        updateContainerName();
        setupContainerInfo();
        if (adapter != null)
            adapter.notifyAllItemsChanged();
    }

    private void updateContainerIcon() {
        Bitmap icon = container.getIconLoader().getIcon();
        if (icon != null)
            binding.imageIconExpanded.setImageBitmap(icon);
        else
            binding.imageIconExpanded.setImageResource(R.drawable.ic_container);
    }

    private void showIconSelectMenu() {
        ArrayList<MenuModel> models = new ArrayList<>();
        models.add(new MenuModel(R.drawable.ic_photo_library, R.string.choose_icon_from_gallery,
                true, this::chooseIconFromGallery));
        models.add(new MenuModel(R.drawable.ic_build, R.string.extract_icon_from_file,
                true, this::startPickIconFile));
        models.add(new MenuModel(R.drawable.ic_file_download, R.string.save_icon_to_storage,
                true, this::saveIconToStorage));
        models.add(new MenuModel(R.drawable.ic_restore, R.string.restore_default_icon,
                true, this::restoreDefaultIcon));
        MenuDialogFragment dialog = new MenuDialogFragment(models);
        dialog.setArguments(new MenuDialogFragmentArgs.Builder(R.string.icon).build().toBundle());
        dialog.show(getParentFragmentManager(), null);
    }

    private void chooseIconFromGallery() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        systemFilePickerLauncher.launch(intent);
    }

    /**
     * 进入文件管理器的图标挑选模式，选择一个 exe/dll/ico 后提取其图标。
     */
    private void startPickIconFile() {
        if (!container.isWinePrefixInitialized()) {
            UiUtils.showShortToast(requireContext(),
                    R.string.file_manager_prefix_not_initialized);
            return;
        }

        ContainerPropertiesFragmentDirections.ActionToFileManager action =
                ContainerPropertiesFragmentDirections.actionToFileManager(args.getContainerUuid());
        action.setPickIcon(true);
        NavHostFragment.findNavController(this).navigate(action);
    }

    /**
     * 图标挑选完成后回传所选文件的容器内 unix 路径。
     */
    private void onIconFilePicked(@Nullable String unixPath) {
        if (savedStateHandle != null)
            savedStateHandle.remove(FileManagerFragment.RESULT_PICKED_ICON);
        if (unixPath == null || unixPath.isEmpty() || binding == null)
            return;
        applyIconFromFile(Paths.get(unixPath));
    }

    private void saveIconToStorage() {
        runBackground(R.string.icon_processing,
                () -> container.getIconLoader().exportIcon(), path -> {
            if (path != null)
                UiUtils.showShortToast(requireContext(), getString(R.string.saved_to) + path);
            else
                UiUtils.showShortToast(requireContext(), R.string.icon_none_description);
        });
    }

    private void restoreDefaultIcon() {
        runBackground(R.string.icon_processing, () -> {
            container.getIconLoader().deleteIcon();
            return Boolean.TRUE;
        }, ignored -> {
            updateContainerIcon();
            UiUtils.showShortToast(requireContext(), R.string.icon_restored);
        });
    }

    private void applyIconFromFile(@NonNull Path file) {
        applyIcon(() -> container.getIconLoader().setIconFromFile(file));
    }

    private void applyIconFromUri(@NonNull Uri uri) {
        Context context = requireContext().getApplicationContext();
        applyIcon(() -> container.getIconLoader().setIcon(uri, context));
    }

    private void applyIcon(@NonNull Supplier<Boolean> operation) {
        runBackground(R.string.icon_processing, operation, success -> {
            if (Boolean.TRUE.equals(success)) {
                updateContainerIcon();
                UiUtils.showShortToast(requireContext(), R.string.icon_changed);
            } else {
                UiUtils.showShortToast(requireContext(), R.string.icon_change_failed);
            }
        });
    }

    /**
     * 在后台执行任务，完成后在主线程回调结果；页面销毁或视图已释放时丢弃结果。
     * <p>
     * 任务抛出的异常会被记录并把结果置为 null，避免进度对话框因回调缺失而无法关闭。
     * </p>
     *
     * @param progressMsgId 进度对话框文案
     * @param task          后台任务
     * @param onResult      主线程结果回调
     */
    private <T> void runBackground(@StringRes int progressMsgId, @NonNull Supplier<T> task,
                                   @NonNull Consumer<T> onResult) {
        showProgress(progressMsgId);
        FutureTask<Void> future = new FutureTask<>(() -> {
            T value;
            try {
                value = task.get();
            } catch (Throwable t) {
                Log.e(TAG, "Background task failed.", t);
                value = null;
            }
            final T result = value;
            LifecycleUi.post(this, () -> {
                if (!isAdded() || binding == null)
                    return;
                dismissProgress();
                onResult.accept(result);
            });
            return null;
        }) {
            @Override
            protected void done() {
                activeTasks.remove(this);
            }
        };

        activeTasks.add(future);
        try {
            ioExecutor.execute(future);
        } catch (RejectedExecutionException e) {
            // 页面销毁后线程池已关闭，任务直接丢弃
            activeTasks.remove(future);
            dismissProgress();
        }
    }

    private final ActivityResultLauncher<Intent> systemFilePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
                    return;
                Uri uri = result.getData().getData();
                if (uri != null)
                    applyIconFromUri(uri);
            }
    );

    /**
     * 打开设置页前对齐一次 wined3d 设置。
     *
     * <p>用户可能刚从游戏那边导入过 {@code .reg}，写进来的值不会经过本应用。这里按
     * 「前缀实际值 vs 上次写入快照」判断，把实际值同步进设置项，界面才不会显示成
     * 与实际不符的样子。失败只记日志：读不到注册表时保持现有设置即可。</p>
     */
    private void syncWined3dSettingsFromPrefix() {
        try {
            WineConfigure.syncWined3dSettingsFromPrefix(
                    container,
                    new SettingWrapper(container.getConfig()),
                    container.getRegistryPath(WineRegExporter.RegType.User));
        } catch (Exception e) {
            Log.w(TAG, "Failed to sync wined3d settings from prefix.", e);
        }
    }

    private void setupModelList() {
        syncWined3dSettingsFromPrefix();
        sourceList = new ArrayList<>();
        // 这一页只列根级的组与动作，音色库与虚拟时间都在各自的组页里改，这里给空实现
        var settingProvider = new ContainerSettingsProvider(
                requireContext(), container.getConfig(), LaunchMode.Container, () -> {}, () -> {}
        );
        Map<String, BaseModel> modelMap = settingProvider.models();
        GroupModel root = settingProvider.root();

        for (String childKey : root.getChildrenKeys()) {
            BaseModel model = modelMap.get(childKey);
            if (model == null || model instanceof LabelModel)
                continue;

            int titleId = model.getTitleId();
            int descId = model.getDescriptionId();
            int iconId = model.getIconId();
            if (iconId == 0) {
                iconId = R.drawable.ic_settings_filled;
            }

            final int finalIconId = iconId;
            final BaseModel finalModel = model;

            // 与 ContainerSettingsFragment 的点击行为保持一致：
            // 组（GroupModel）点击后进入设置页并直接定位到该分组；
            // 动作（ActionModel）点击后就地执行其动作（打开对应 Activity / Fragment 等）。
            Runnable clickTask;
            if (finalModel instanceof GroupModel groupModel) {
                String groupKey = groupModel.getLabelKey();
                clickTask = () -> {
                    var action = ContainerPropertiesFragmentDirections.actionToContainerSettings(
                                    LaunchMode.Container.name(),
                                    args.getContainerUuid(),
                                    true
                            )
                            .setStartPageKey(groupKey);
                    NavHostFragment.findNavController(ContainerPropertiesFragment.this).navigate(action);
                };
            } else if (finalModel instanceof ActionModel actionModel) {
                clickTask = () -> dispatchActions(actionModel);
            } else if (finalModel instanceof SingleChoiceModel || finalModel instanceof TextModel) {
                // 根级设置行（「服务档位」这类直接改一项设置的行）没有子页：点开就是它的
                // 编辑框。以前这里一律退回「进入设置根页」，于是点一次只是换到另一个界面里
                // 的同一条目、得再点一次才能真正改 —— 同一件事挂两套界面，白多一跳。
                clickTask = () -> showModelDialog(finalModel);
            } else {
                // 其余类型（目前没有）退回原行为：进入设置根页，至少还能设置
                clickTask = () -> {
                    var action = ContainerPropertiesFragmentDirections.actionToContainerSettings(
                                    LaunchMode.Container.name(),
                                    args.getContainerUuid(),
                                    true
                            );
                    NavHostFragment.findNavController(ContainerPropertiesFragment.this).navigate(action);
                };
            }

            CommonPropertyModel.Builder propertyBuilder = new CommonPropertyModel.Builder()
                    .setTitleId(titleId)
                    .setDescriptionId(descId)
                    .setIconId(finalIconId)
                    .setClickTask(clickTask);

            /* 根级设置行以前只显示标题与描述，改完就看不出当前选的是哪一档
             * （「服务档位」最明显）。值交给属性行的详情位，文本与设置页里同一行
             * 的详情保持一致：单选用选项名，其余走各自的格式化器。 */
            Context itemContext = requireContext();
            if (finalModel instanceof SingleChoiceModel singleChoice) {
                propertyBuilder.setDetailsSupplier(
                        ignored -> singleChoice.getDisplayName(itemContext,
                                singleChoice.getValue().getAsString()));
            } else if (finalModel instanceof SavableModel savable) {
                propertyBuilder.setDetailsSupplier(
                        ignored -> savable.getDetailsFormatter()
                                .getFormattedValue(savable.getValue()));
            }

            sourceList.add(propertyBuilder.build());
        }
    }

    /**
     * 执行设置项的动作，与 {@link SettingAdapter} 中的分发逻辑保持一致。
     * <p>
     * {@link ActivityAction} 打开 Activity；{@link FragmentAction} 按 id 导航到 Fragment；
     * {@link DirectionAction} 按 {@link androidx.navigation.NavDirections} 导航；
     * {@link ExecuteAction} 就地执行（不跳转页面）。
     * </p>
     */
    private void dispatchActions(@NonNull ActionModel actionModel) {
        for (BaseAction action : actionModel.getActions()) {
            if (action instanceof ActivityAction activityAction) {
                Intent intent = new Intent(requireActivity(), activityAction.getActivityClass());
                intent.putExtras(activityAction.getBundle());
                startActivity(intent);
            } else if (action instanceof FragmentAction fragmentAction) {
                NavHostFragment.findNavController(this)
                        .navigate(fragmentAction.getId(), fragmentAction.getBundle());
            } else if (action instanceof DirectionAction directionAction) {
                NavHostFragment.findNavController(this).navigate(directionAction.getDirections());
            } else if (action instanceof ExecuteAction executeAction) {
                // 就地执行、不跳转页面，直接在当前线程运行
                executeAction.getCommand().run();
            } else {
                throw new IllegalArgumentException("Unsupported action: " + action);
            }
        }
    }

    /**
     * 删除容器：一次普通确认即可。
     *
     * <p>只做一次普通确认，不要求手打容器名。危险动作该提醒的是后果，不是「你有没有看清名字」：
     * 确认框的正文里照样把容器名写出来，正按钮就叫「删除」。
     * </p>
     */
    private void confirmDeleteContainer() {
        String name = containerName == null ? "" : containerName.getValue();
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.delete)
                .setMessage(getString(R.string.delete_container_warning_description)
                        + (name == null || name.isEmpty() ? "" : "\n\n" + name))
                .setPositiveButton(R.string.delete, (dialog, which) -> deleteContainer())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 真正删掉容器并退回上一页。
     *
     * <p>删失败就留在这里并提示：以前失败只打一行日志，页面上看起来就是「按了删除、列表里
     * 还在」，比直接报错更让人摸不着头脑。
     * </p>
     */
    private void deleteContainer() {
        if (!ContainerManager.getInstance().deleteContainer(container)) {
            UiUtils.showShortToast(requireContext(), R.string.delete_container_failed);
            return;
        }
        requireActivity().getOnBackPressedDispatcher().onBackPressed();
    }

    /**
     * 开始创建快捷方式：先允许用户检查前缀状态，再进入文件管理器的挑选模式。
     */
    private void startPickFile() {
        if (!container.isWinePrefixInitialized()) {
            UiUtils.showShortToast(requireContext(),
                    R.string.file_manager_prefix_not_initialized);
            return;
        }

        ContainerPropertiesFragmentDirections.ActionToFileManager action =
                ContainerPropertiesFragmentDirections.actionToFileManager(args.getContainerUuid());
        action.setPickFile(true);
        NavHostFragment.findNavController(this).navigate(action);
    }

    /**
     * 文件管理器挑选完成后回传所选文件的 DOS 路径。
     */
    private void onFilePicked(@Nullable String dosPath) {
        // 消费后立即清除，避免页面重建时用陈旧值再次弹窗
        if (savedStateHandle != null)
            savedStateHandle.remove(FileManagerFragment.RESULT_PICKED_FILE);
        if (dosPath == null || dosPath.isEmpty())
            return;
        if (binding == null)
            return;
        showNameDialog(dosPath);
    }

    /**
     * 弹出命名对话框，确认后在后台创建快捷方式。
     */
    private void showNameDialog(@NonNull String dosPath) {
        String defaultName = fileNameOf(dosPath);
        EditTextDialogFragment dialog = new EditTextDialogFragment(
                name -> createShortcut(dosPath, name), new FileNameChecker());
        dialog.setArguments(new EditTextDialogFragmentArgs.Builder(
                R.string.create_shortcut_name, defaultName).build().toBundle());
        dialog.show(getParentFragmentManager(), null);
    }

    /**
     * 从 DOS 路径中取不含扩展名的文件名作为默认名称。
     */
    @NonNull
    private static String fileNameOf(@NonNull String dosPath) {
        int separator = Math.max(dosPath.lastIndexOf('\\'), dosPath.lastIndexOf('/'));
        String name = separator < 0 ? dosPath : dosPath.substring(separator + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0)
            name = name.substring(0, dot);
        return name.isEmpty() ? "shortcut" : name;
    }

    /**
     * 在后台线程创建快捷方式文件并刷新缓存。
     */
    private void createShortcut(@NonNull String dosPath, @NonNull String displayName) {
        runBackground(R.string.create_shortcut_creating, () -> {
            try {
                ShortcutManager.getInstance().createShortcut(container, displayName, dosPath);
                return Boolean.TRUE;
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Failed to create shortcut.", e);
                return Boolean.FALSE;
            }
        }, success -> {
            if (Boolean.TRUE.equals(success)) {
                ShortcutManager.getInstance().refreshShortcuts();
                UiUtils.showShortToast(requireContext(), R.string.create_shortcut_succeeded);
            } else {
                UiUtils.showShortToast(requireContext(), R.string.create_shortcut_failed);
            }
        });
    }

    /**
     * 清除缓存：先弹确认框，确认后在后台清空容器与应用的缓存目录。
     */
    private void confirmClearCache() {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.clear_cache)
                        .setMessage(R.string.clear_cache_warning_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> clearCache())
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getParentFragmentManager(), null);
    }

    private void clearCache() {
        Context context = requireContext().getApplicationContext();
        runBackground(R.string.clearing_cache, () ->
                ContainerManager.getInstance().clearCache(context, container), success -> {
            if (Boolean.TRUE.equals(success)) {
                UiUtils.showShortToast(requireContext(), R.string.clear_cache_succeeded);
            } else {
                UiUtils.showShortToast(requireContext(), R.string.clear_cache_failed);
            }
        });
    }

    /**
     * 复制容器：先弹确认框，确认后在后台拷贝并显示百分比进度。
     */
    private void confirmDuplicateContainer() {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.duplicate)
                        .setMessage(R.string.duplicate_container_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> duplicateContainer())
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getParentFragmentManager(), null);
    }

    private void duplicateContainer() {
        String newName = containerName.getValue() + getString(R.string.preset_copy_suffix);
        showDuplicateProgress();

        FutureTask<Void> future = new FutureTask<>(() -> {
            boolean success;
            try {
                ContainerManager.getInstance().duplicateContainer(container, newName,
                        this::postDuplicateProgress);
                success = true;
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Failed to duplicate container.", e);
                success = false;
            }
            final boolean result = success;

            LifecycleUi.post(this, () -> {
                if (!isAdded() || binding == null)
                    return;
                dismissDuplicateProgress();
                if (result) {
                    ContainerManager.getInstance().refreshContainers();
                    UiUtils.showShortToast(requireContext(),
                            R.string.duplicate_container_succeeded);
                } else {
                    UiUtils.showShortToast(requireContext(),
                            R.string.duplicate_container_failed);
                }
            });
            return null;
        }) {
            @Override
            protected void done() {
                activeTasks.remove(this);
            }
        };

        activeTasks.add(future);
        try {
            ioExecutor.execute(future);
        } catch (RejectedExecutionException e) {
            activeTasks.remove(future);
            dismissDuplicateProgress();
        }
    }

    /**
     * 后台线程上报复制进度，切回主线程后更新对话框（FragmentManager 只能在主线程访问）。
     */
    private void postDuplicateProgress(int percent) {
        LifecycleUi.post(this, () -> {
            EnvironmentProgressDialogFragment dialog = findDuplicateProgress();
            if (dialog != null)
                dialog.setProgress(percent);
        });
    }

    private void showDuplicateProgress() {
        if (findDuplicateProgress() != null)
            return;
        EnvironmentProgressDialogFragment dialog = new EnvironmentProgressDialogFragment();
        dialog.setTitle(getString(R.string.duplicating_container));
        dialog.setIndeterminate();
        dialog.show(getParentFragmentManager(), DUPLICATE_PROGRESS_DIALOG_TAG);
    }

    @Nullable
    private EnvironmentProgressDialogFragment findDuplicateProgress() {
        return (EnvironmentProgressDialogFragment) getParentFragmentManager()
                .findFragmentByTag(DUPLICATE_PROGRESS_DIALOG_TAG);
    }

    private void dismissDuplicateProgress() {
        EnvironmentProgressDialogFragment dialog = findDuplicateProgress();
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }

    private void showProgress(@StringRes int msgId) {
        InfiniteProgressDialogFragment dialog = new InfiniteProgressDialogFragment();
        dialog.setArguments(new InfiniteProgressDialogFragmentArgs.Builder(msgId)
                .build().toBundle());
        dialog.show(getParentFragmentManager(), PROGRESS_DIALOG_TAG);
    }

    private void dismissProgress() {
        InfiniteProgressDialogFragment dialog = (InfiniteProgressDialogFragment)
                getParentFragmentManager().findFragmentByTag(PROGRESS_DIALOG_TAG);
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }
}
