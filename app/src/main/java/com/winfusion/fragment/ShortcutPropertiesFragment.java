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
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.adapter.CommonPropertyAdapter;
import com.winfusion.databinding.FragmentShortcutPropertiesBinding;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.dialog.MenuDialogFragment;
import com.winfusion.dialog.MenuDialogFragmentArgs;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.manager.ShortcutPinner;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.model.CommonPropertyModel;
import com.winfusion.model.MenuModel;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.ThemeUtils;
import com.winfusion.utils.UiUtils;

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

public class ShortcutPropertiesFragment extends Fragment {

    private static final String TAG = "ShortcutProperties";
    private static final String PROGRESS_DIALOG_TAG = "ShortcutPropertiesProgressDialog";

    /** 发送到桌面这一步的结果，供后台线程序列化后回到主线程提示。 */
    private enum PinResult {
        REQUESTED,
        ALREADY_PINNED,
        FAILED
    }

    private FragmentShortcutPropertiesBinding binding;
    private ShortcutPropertiesFragmentArgs args;
    private CommonPropertyAdapter adapter;
    private ArrayList<CommonPropertyModel> sourceList;
    private MutableLiveData<String> containerName;
    private MutableLiveData<String> shortcutName;
    private Shortcut shortcut;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        args = ShortcutPropertiesFragmentArgs.fromBundle(getArguments());
        shortcut = ShortcutManager.getInstance().getShortcutByUUID(args.getShortcutUuid());
        if (shortcut == null)
            throw new IllegalArgumentException("Invalid shortcut: " + args.getShortcutUuid());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentShortcutPropertiesBinding.inflate(inflater, container, false);
        setupButtons();
        setupPropertyList();
        setupLiveData();
        updateShortcutName();
        updateShortcutIcon();
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
        // 任务已取消，其回调不会再执行，进度对话框必须在此关闭
        dismissProgress();
        binding = null;
        adapter = null;
        sourceList = null;
        containerName = null;
        shortcutName = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
    }

    private void setupButtons() {
        binding.buttonBack.setOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.buttonShortcut.setOnClickListener(v -> pinToLauncher());
        binding.buttonDelete.setOnClickListener(v -> confirmDeleteShortcut());
        binding.buttonStart.setOnClickListener(v -> {
            // 快捷方式走 Shortcut 模式：Wine 侧要跑的程序由 LaunchPlan 从
            // ShortcutInfoTarget 取，命令行参数从 ShortcutInfoExecArgs 取，
            // 所以这里不需要再传 exec_path。
            ShortcutPropertiesFragmentDirections.ActionToWine action =
                    ShortcutPropertiesFragmentDirections.actionToWine(
                            LaunchMode.Shortcut.name(), shortcut.getUUID());
            NavHostFragment.findNavController(this).navigate(action);
        });
        binding.cardIcon.setOnClickListener(v -> showIconSelectMenu());
    }

    /**
     * 删除快捷方式：一次普通确认即可。
     */
    private void confirmDeleteShortcut() {
        String name = shortcutName == null ? null : shortcutName.getValue();
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.delete)
                .setMessage(getString(R.string.delete_shortcut_warning_description)
                        + (name == null || name.isEmpty() ? "" : "\n\n" + name))
                .setPositiveButton(R.string.delete, (dialog, which) -> deleteShortcut())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 真正删掉快捷方式并退回上一页；失败时留在当前页并提示。
     */
    private void deleteShortcut() {
        if (!ShortcutManager.getInstance().deleteShortcut(shortcut)) {
            UiUtils.showShortToast(requireContext(), R.string.delete_shortcut_failed);
            return;
        }
        requireActivity().getOnBackPressedDispatcher().onBackPressed();
    }

    /**
     * 把这个快捷方式发送到 Android 桌面。
     *
     * <p>图标要从 {@link Shortcut} 自己的图标缓存里取（用户在 App 里换过的、或者从 exe
     * 提取出来的），它是运行时点阵图、可能要读文件并做缩放，所以放后台线程跑。
     * </p>
     */
    private void pinToLauncher() {
        Context context = requireContext().getApplicationContext();
        if (!ShortcutPinner.isSupported(context)) {
            UiUtils.showShortToast(requireContext(), R.string.pin_to_launcher_unsupported);
            return;
        }
        runBackground(R.string.icon_processing, () -> {
            // 已经在桌面上了就不必再弹一次确认框：系统那边虽然按 id 替换，
            // 但多弹一次对用户没有任何意义。查固定列表要走系统服务，放后台。
            if (ShortcutPinner.isPinned(context, shortcut))
                return PinResult.ALREADY_PINNED;
            return ShortcutPinner.requestPinShortcut(context, shortcut)
                    ? PinResult.REQUESTED
                    : PinResult.FAILED;
        }, result -> {
            if (result == PinResult.ALREADY_PINNED)
                UiUtils.showShortToast(requireContext(), R.string.pin_to_launcher_pinned);
            else if (result == PinResult.REQUESTED)
                UiUtils.showShortToast(requireContext(), R.string.pin_to_launcher_requested);
            else
                UiUtils.showShortToast(requireContext(), R.string.pin_to_launcher_failed);
        });
    }

    private void setupPropertyList() {
        GridLayoutManager gridLayoutManager = new GridLayoutManager(getContext(),
                getResources().getInteger(R.integer.shortcut_property_list_grid_columns));
        binding.listProperties.setLayoutManager(gridLayoutManager);
        setupModelList();
        adapter = new CommonPropertyAdapter(sourceList);
        binding.listProperties.setAdapter(adapter);
    }

    private void setupLiveData() {
        containerName = new MutableLiveData<>();
        containerName.observe(getViewLifecycleOwner(),
                s -> binding.textDescription.setText(s));
        shortcutName = new MutableLiveData<>();
        shortcutName.observe(getViewLifecycleOwner(),
                s -> binding.textTitle.setText(s));
    }

    private void updateShortcutName() {
        SettingWrapper wrapper = new SettingWrapper(shortcut.getConfig());
        containerName.setValue(wrapper.getContainerInfoName());
        shortcutName.setValue(wrapper.getShortcutInfoName());
    }

    private void updateShortcutIcon() {
        Bitmap icon = shortcut.getIconLoader().getIcon();
        if (icon != null)
            updateIconByBitmap(icon);
        else
            updateIconByDefault();
    }

    private void updateIconByDefault() {
        binding.imageIcon.setColorFilter(ThemeUtils.getColorFromAttr(requireContext(),
                com.google.android.material.R.attr.colorOnSurface));

        binding.imageIcon.setImageResource(R.drawable.ic_settings_filled);
    }

    private void updateIconByBitmap(@NonNull Bitmap icon) {
        binding.imageIcon.clearColorFilter();
        binding.imageIcon.setImageBitmap(icon);
    }

    private void setupModelList() {
        sourceList = new ArrayList<>();

        // Shortcut -> Info
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.info)
                        .setDescriptionId(R.string.shortcut_info_description)
                        .setIconId(R.drawable.ic_info)
                        .setClickTask(() -> {
                            ShortcutPropertiesFragmentDirections.ActionToShortcutInfo action =
                                    ShortcutPropertiesFragmentDirections.actionToShortcutInfo(
                                            args.getShortcutUuid(),
                                            true
                                    );
                            NavHostFragment.findNavController(ShortcutPropertiesFragment.this)
                                    .navigate(action);
                        })
                        .build()
        );

        // Shortcut -> Settings
        sourceList.add(
                new CommonPropertyModel.Builder()
                        .setTitleId(R.string.settings)
                        .setDescriptionId(R.string.shortcut_settings_description)
                        .setIconId(R.drawable.ic_settings_filled)
                        .setClickTask(() -> {
                            ShortcutPropertiesFragmentDirections.ActionToShortcutSettings action =
                                    ShortcutPropertiesFragmentDirections.actionToShortcutSettings(
                                            LaunchMode.Shortcut.name(),
                                            args.getShortcutUuid(),
                                            true
                                    )
                                    .setStartPageKey(null);
                            NavHostFragment.findNavController(ShortcutPropertiesFragment.this)
                                    .navigate(action);
                        })
                        .build()
        );
    }

    private void showIconSelectMenu() {
        ArrayList<MenuModel> models = new ArrayList<>();
        models.add(new MenuModel(R.drawable.ic_photo_library, R.string.choose_icon_from_gallery,
                true, this::chooseIconFromGallery));
        models.add(new MenuModel(R.drawable.ic_build, R.string.extract_icon_from_target_exe_file,
                true, this::extractIconFromTargetExeFile));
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
     * 删除现有图标缓存，从快捷方式目标重新提取图标；提取不到图标视为失败。
     */
    private void extractIconFromTargetExeFile() {
        reloadDerivedIcon(true);
    }

    /**
     * 恢复默认图标：删除自定义缓存后重新加载自动派生的图标（Desktop / 目标 exe）。
     */
    private void restoreDefaultIcon() {
        reloadDerivedIcon(false);
    }

    private void saveIconToStorage() {
        runBackground(R.string.icon_processing, shortcut.getIconLoader()::exportIcon, path -> {
            if (path != null)
                UiUtils.showShortToast(requireContext(), getString(R.string.saved_to) + path);
            else
                UiUtils.showShortToast(requireContext(), R.string.icon_none_description);
        });
    }

    private void applyIconFromUri(@NonNull Uri uri) {
        Context context = requireContext().getApplicationContext();
        runBackground(R.string.icon_processing, () -> {
            if (!shortcut.getIconLoader().setIcon(uri, context))
                return null;
            return shortcut.getIconLoader().getIcon();
        }, bitmap -> {
            if (bitmap != null) {
                updateIconByBitmap(bitmap);
                UiUtils.showShortToast(requireContext(), R.string.icon_changed);
            } else {
                // 失败时保留原有图标
                UiUtils.showShortToast(requireContext(), R.string.icon_change_failed);
            }
        });
    }

    /**
     * 删除自定义图标缓存并在后台重新加载自动派生的图标，完成后刷新界面并提示。
     *
     * @param requireIcon 是否要求必须派生出图标；为 true 时派生失败提示失败，否则提示已恢复默认
     */
    private void reloadDerivedIcon(boolean requireIcon) {
        runBackground(R.string.icon_processing, () -> {
            shortcut.getIconLoader().deleteIcon();
            return shortcut.getIconLoader().loadIcon();
        }, bitmap -> {
            if (bitmap != null) {
                updateIconByBitmap(bitmap);
                UiUtils.showShortToast(requireContext(),
                        requireIcon ? R.string.icon_changed : R.string.icon_restored);
            } else {
                updateIconByDefault();
                UiUtils.showShortToast(requireContext(),
                        requireIcon ? R.string.icon_change_failed : R.string.icon_restored);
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
}
