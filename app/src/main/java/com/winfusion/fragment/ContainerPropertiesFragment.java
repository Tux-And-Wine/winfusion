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

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.navigation.NavBackStackEntry;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.adapter.CommonPropertyAdapter;
import com.winfusion.databinding.FragmentContainerPropertiesBinding;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.dialog.MenuDialogFragment;
import com.winfusion.dialog.MenuDialogFragmentArgs;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.filemanager.FileManagerFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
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

    private FragmentContainerPropertiesBinding binding;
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
        if (container == null)
            throw new IllegalArgumentException("Invalid container: " + args.getContainerUuid());
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // 文件管理器挑选模式下回传所选文件的 DOS 路径；返回本页时由 LiveData 送达
        NavBackStackEntry entry = NavHostFragment.findNavController(this).getCurrentBackStackEntry();
        savedStateHandle = entry.getSavedStateHandle();
        savedStateHandle.<String>getLiveData(FileManagerFragment.RESULT_PICKED_FILE)
                .observe(getViewLifecycleOwner(), this::onFilePicked);
        savedStateHandle.<String>getLiveData(FileManagerFragment.RESULT_PICKED_ICON)
                .observe(getViewLifecycleOwner(), this::onIconFilePicked);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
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

        setupButtons();
        setupPropertyList();
        setupLiveData();
        updateContainerName();
        updateContainerIcon();
        binding.textTitle.setSelected(true);
        UiUtils.hideExtendedFloatingActionButtonOnScroll(binding.listProperties, binding.buttonStart);

        return binding.getRoot();
    }

    private void setupButtons() {
        binding.buttonBack.setOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.buttonShortcut.setOnClickListener(v -> startPickFile());
        binding.cardIcon.setOnClickListener(v -> showIconSelectMenu());
        binding.buttonStart.setOnClickListener(v -> {
            ContainerPropertiesFragmentDirections.ActionToWine action =
                    ContainerPropertiesFragmentDirections.actionToWine(LaunchMode.Container.name(),
                            args.getContainerUuid());
            NavHostFragment.findNavController(this).navigate(action);
        });
    }

    private void setupPropertyList() {
        GridLayoutManager gridLayoutManager = new GridLayoutManager(getContext(),
                getResources().getInteger(R.integer.container_property_list_grid_columns));
        binding.listProperties.setLayoutManager(gridLayoutManager);
        setupModelList();
        adapter = new CommonPropertyAdapter(sourceList);
        binding.listProperties.setAdapter(adapter);
    }

    private void setupLiveData() {
        containerName = new MutableLiveData<>("");
        containerName.observe(getViewLifecycleOwner(),
                s -> binding.textTitle.setText(s));
    }

    private void updateContainerName() {
        SettingWrapper wrapper = new SettingWrapper(container.getConfig());
        containerName.setValue(wrapper.getContainerInfoName());
    }

    private void updateContainerIcon() {
        Bitmap icon = container.getIconLoader().getIcon();
        if (icon != null)
            binding.imageIcon.setImageBitmap(icon);
        else
            binding.imageIcon.setImageResource(R.drawable.ic_container);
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

    private void setupModelList() {
        sourceList = new ArrayList<>();

        // Container -> Info
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.info)
                        .setDescriptionId(R.string.container_info_description)
                        .setIconId(R.drawable.ic_info)
                        .setClickTask(() -> {
                            ContainerPropertiesFragmentDirections.ActionToContainerInfo action =
                                    ContainerPropertiesFragmentDirections.actionToContainerInfo(
                                            args.getContainerUuid(),
                                            true
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        // Container -> Setting
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.settings)
                        .setDescriptionId(R.string.container_settings_description)
                        .setIconId(R.drawable.ic_settings_filled)
                        .setClickTask(() -> {
                            ContainerPropertiesFragmentDirections.ActionToContainerSettings action =
                                    ContainerPropertiesFragmentDirections.actionToContainerSettings(
                                            LaunchMode.Container.name(),
                                            args.getContainerUuid(),
                                            true
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        // Container -> Controls overlay
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.controls_overlay)
                        .setDescriptionId(R.string.cusom_overlay_description)
                        .setIconId(R.drawable.ic_gamepad)
                        .setClickTask(() -> {
                            ContainerPropertiesFragmentDirections.ActionToOverlayProfiles action =
                                    ContainerPropertiesFragmentDirections.actionToOverlayProfiles(
                                            args.getContainerUuid(),
                                            LaunchMode.Container.name()
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        }).build()
        );

        // Container -> Registry editor
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.registry_editor)
                        .setDescriptionId(R.string.registry_editor_description)
                        .setIconId(R.drawable.ic_registry)
                        .setClickTask(() -> {
                            ContainerPropertiesFragmentDirections.ActionToRegistryEditor action =
                                    ContainerPropertiesFragmentDirections.actionToRegistryEditor(
                                            args.getContainerUuid()
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        // Container -> Open in file manager
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.open_in_file_manager)
                        .setDescriptionId(R.string.open_in_file_manager_description)
                        .setIconId(R.drawable.ic_folder_open)
                        .setClickTask(() -> {
                            ContainerPropertiesFragmentDirections.ActionToFileManager action =
                                    ContainerPropertiesFragmentDirections.actionToFileManager(
                                            args.getContainerUuid()
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        // Container -> Create shortcut
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.create_shortcut)
                        .setDescriptionId(R.string.create_shortcut_description)
                        .setIconId(R.drawable.ic_shortcut)
                        .setClickTask(this::startPickFile)
                        .build()
        );

        // Container -> Clear cache
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.clear_cache)
                        .setDescriptionId(R.string.clear_cache_description)
                        .setIconId(R.drawable.ic_cached)
                        .setClickTask(this::confirmClearCache)
                        .build()
        );

        // Container -> Duplicate
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.duplicate)
                        .setDescriptionId(R.string.duplicate_container_description)
                        .setIconId(R.drawable.ic_content_copy)
                        .setClickTask(this::confirmDuplicateContainer)
                        .build()
        );

        // Container -> Delete
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.delete)
                        .setDescriptionId(R.string.delete_container_description)
                        .setIconId(R.drawable.ic_delete_forever)
                        .setClickTask(this::confirmDeleteContainer)
                        .build()
        );

//        // 动态更新列表的方式
//        sourceList.add(
//                new ContainerPropertyModel.Builder()
//                        .setTitleId(R.string.registry)
//                        .setDescriptionId(R.string.container_registry_description)
//                        .setIconId(R.drawable.ic_registry)
//                        .setClickTask(new Runnable() {
//                            final int position = sourceList.size();
//
//                            @Override
//                            public void run() {
//                                adapter.notifyItemChanged(position);
//                            }
//                        })
//                        .build()
//        );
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
