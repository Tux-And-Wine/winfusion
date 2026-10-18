package com.winfusion.fragment;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavDirections;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.FragmentSettingsBinding;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.configure.WinComponentsConfigure;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.adapter.SettingAdapter;
import com.winfusion.feature.setting.adapter.SettingAdapterAgent;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.provider.DebugSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.model.EnvironmentInstallViewModel;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全局调试设置页。
 * 提供 Wine 调试、Box64 日志、日志文件写入等全局调试设置，
 * 以及三个就地执行的动作入口：不必改版本号即可换 rootfs 的「重装 Rootfs」、
 * 只换内置 wine 的「重装 wine」，与按容器强制解包原生组件的「重新解包容器组件」。
 */
public class DebugSettingsFragment extends Fragment {

    /** 组件重装进度对话框的 tag，用于避免重复弹出并能在后台任务结束时关掉它。 */
    private static final String REEXTRACT_DIALOG_TAG =
            "DebugSettingsFragment.reextractWinComponents";

    private FragmentSettingsBinding binding;
    private SettingAdapter adapter;
    private LinearLayoutManager layoutManager;
    private final Deque<SettingAdapter.BackModel> backStack = new LinkedList<>();

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentSettingsBinding.inflate(inflater, container, false);
        setupSettingList();
        setupBackPress();
        setupAppbar();
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
        layoutManager = null;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        DebugSettingsConfig.getInstance().save();
        backStack.clear();
    }

    private void setupBackPress() {
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {

                    @Override
                    public void handleOnBackPressed() {
                        if (!adapter.onBackPressed()) {
                            setEnabled(false);
                            NavHostFragment
                                    .findNavController(DebugSettingsFragment.this)
                                    .popBackStack();
                        }
                    }
                }
        );
    }

    private void setupSettingList() {
        layoutManager = new LinearLayoutManager(getContext());
        layoutManager.setOrientation(LinearLayoutManager.VERTICAL);
        binding.listSettings.setLayoutManager(layoutManager);
        SettingsProvider provider = new DebugSettingsProvider(requireContext(),
                this::confirmRootfsReinstall, this::confirmWineReinstall,
                this::chooseContainerForReextract);
        adapter = new SettingAdapter(provider.models(), provider.root().getLabelKey(),
                createAgent());
        binding.listSettings.setAdapter(adapter);
    }

    /**
     * 确认后重装 Rootfs。
     * <p>
     * 重装只清 rootfs 中 {@code home} 之外的内容——用户容器与 Wine prefix 都会保留，
     * 但位于 {@code rootfs/opt/wine} 的内置 wine 需要跟着重新解压，耗时较长，
     * 所以先让用户确认。
     * </p>
     */
    private void confirmRootfsReinstall() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reinstall_rootfs)
                .setMessage(R.string.reinstall_rootfs_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> startRootfsReinstall())
                .show();
    }

    /**
     * 发起重装并弹出进度对话框。
     * <p>
     * 进度更新与结束关闭都由 {@code MainActivity} 上同一份
     * {@link EnvironmentInstallViewModel} 的回调统一处理：对话框刻意挂在 Activity 的
     * FragmentManager 上并使用 {@link EnvironmentInstallViewModel#PROGRESS_DIALOG_TAG}，
     * 正是为了让那个结束回调能关掉这里弹出的对话框。
     * </p>
     */
    private void startRootfsReinstall() {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallRootfs())
            return;

        showInstallProgressDialog();
    }

    /**
     * 确认后重装内置 wine。
     * <p>
     * 只删 {@code rootfs/opt/wine} 再解压内置 wine 包，不动 rootfs 本体与容器数据，
     * 所以比「重装 Rootfs」快得多。仍然要先确认：重装期间容器不能正常使用。
     * </p>
     */
    private void confirmWineReinstall() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reinstall_wine)
                .setMessage(R.string.reinstall_wine_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> startWineReinstall())
                .show();
    }

    /**
     * 发起重装 wine 并弹出进度对话框。
     */
    private void startWineReinstall() {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallWine())
            return;

        showInstallProgressDialog();
    }

    /**
     * 选择要重装组件的容器。
     * <p>
     * 组件是按容器解包进各自前缀的，所以目标必须由用户指定。容器名取自容器配置，
     * 未命名时回落到数据目录名（如 {@code tux-2}），保证列表里不出现空行。
     * </p>
     */
    private void chooseContainerForReextract() {
        ContainerManager.getInstance().refreshContainers();
        List<Container> containers =
                new ArrayList<>(ContainerManager.getInstance().getContainers());
        if (containers.isEmpty()) {
            Toast.makeText(requireContext(), R.string.reextract_win_components_no_container,
                    Toast.LENGTH_LONG).show();
            return;
        }

        String[] names = new String[containers.size()];
        for (int i = 0; i < containers.size(); i++)
            names[i] = containerDisplayName(containers.get(i));

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reextract_win_components)
                .setItems(names, (dialog, which) -> confirmReextract(containers.get(which)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 确认后开始重装。
     */
    private void confirmReextract(@NonNull Container container) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reextract_win_components)
                .setMessage(getString(R.string.reextract_win_components_confirm_message,
                        containerDisplayName(container)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> startReextract(container))
                .show();
    }

    /**
     * 在后台把目标容器的原生组件按当前选择重装一遍，并展示进度对话框。
     * <p>
     * 重装前会结束该前缀的 wineserver（注册表被它缓存在内存里，直接改文件会被覆盖），
     * 因此目标容器必须处于停止状态，完成前也不要启动它。
     * </p>
     * <p>
     * 进度对话框挂在 Activity 的 FragmentManager 上、以固定 tag 标记，任务结束后按 tag
     * 找回并关闭；后台任务本身只用 application context 与容器 UUID 干活，只有收尾那一跳
     * 才回到主线程、用先前捕获的 Activity 关掉对话框。
     * </p>
     */
    private void startReextract(@NonNull Container container) {
        // 与「重装 Rootfs / 重装 wine」共用前缀与 wineserver，两者不能并行
        if (isInstallDialogShowing())
            return;

        FragmentActivity activity = requireActivity();
        FragmentManager fragmentManager = activity.getSupportFragmentManager();
        if (fragmentManager.findFragmentByTag(REEXTRACT_DIALOG_TAG) != null)
            return;

        // 组件是解包进前缀的：前缀还不存在时 WinComponentsConfigure 会原地返回，
        // 界面就会报「已重新解包」而实际一个文件都没动。这里先把这种情况挑明。
        Path windowsDir = container.getWinePrefixDir().resolve("drive_c/windows");
        if (!Files.isDirectory(windowsDir.resolve("system32"))
                || !Files.isDirectory(windowsDir.resolve("syswow64"))) {
            Toast.makeText(requireContext(), R.string.reextract_win_components_no_prefix,
                    Toast.LENGTH_LONG).show();
            return;
        }

        InfiniteProgressDialogFragment progressDialog = new InfiniteProgressDialogFragment();
        progressDialog.setArguments(new InfiniteProgressDialogFragmentArgs
                .Builder(R.string.reextract_win_components_progress)
                .build().toBundle());
        progressDialog.show(fragmentManager, REEXTRACT_DIALOG_TAG);

        // 后台任务不接触 Fragment/Activity：只带 application context 与容器 UUID，
        // 结束回主线程时再用上面捕获的 activity 找对话框并提示。
        Context appContext = requireContext().getApplicationContext();
        String uuid = container.getUUID();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            String failure = null;
            try {
                new WinComponentsConfigure().forceReapply(
                        new Profile(LaunchMode.Container, uuid,
                                Paths.get(appContext.getFilesDir().getAbsolutePath())),
                        appContext);
            } catch (Exception e) {
                failure = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                executor.shutdown();
            }

            String message = failure == null
                    ? appContext.getString(R.string.reextract_win_components_done)
                    : appContext.getString(R.string.reextract_win_components_failed, failure);
            LifecycleUi.post(activity, () -> {
                DialogFragment showing = (DialogFragment) activity.getSupportFragmentManager()
                        .findFragmentByTag(REEXTRACT_DIALOG_TAG);
                if (showing != null)
                    showing.dismissAllowingStateLoss();
                if (isAdded())
                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show();
            });
        });
    }

    /**
     * 容器的显示名：取容器配置里的名字，未命名时用数据目录名兜底。
     */
    @NonNull
    private String containerDisplayName(@NonNull Container container) {
        String name = new SettingWrapper(container.getConfig()).getContainerInfoName();
        if (name != null && !name.isBlank())
            return name;
        Path fileName = container.getHomeDir().getFileName();
        return fileName == null ? container.getUUID() : fileName.toString();
    }

    /**
     * 首次启动的自动安装、或上一次重装仍在进行时，进度对话框已在展示 —— 忽略重复触发。
     */
    private boolean isInstallDialogShowing() {
        return requireActivity().getSupportFragmentManager()
                .findFragmentByTag(EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG) != null;
    }

    /**
     * 弹出环境安装进度对话框。
     * <p>
     * 进度更新与结束关闭都由 {@code MainActivity} 上同一份
     * {@link EnvironmentInstallViewModel} 的回调统一处理：对话框刻意挂在 Activity 的
     * FragmentManager 上并使用 {@link EnvironmentInstallViewModel#PROGRESS_DIALOG_TAG}，
     * 正是为了让那个结束回调能关掉这里弹出的对话框。
     * </p>
     */
    private void showInstallProgressDialog() {
        FragmentManager fragmentManager = requireActivity().getSupportFragmentManager();
        EnvironmentProgressDialogFragment progressDialog = new EnvironmentProgressDialogFragment();
        progressDialog.setTitle(getString(R.string.environment_configuring));
        progressDialog.setIndeterminate();
        progressDialog.show(fragmentManager, EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG);
    }

    @NonNull
    private SettingAdapterAgent createAgent() {
        return new SettingAdapterAgent() {

            @NonNull
            @Override
            public Deque<SettingAdapter.BackModel> getBackStack() {
                return backStack;
            }

            @NonNull
            @Override
            public ViewPosition getViewPosition() {
                int position = layoutManager.findFirstVisibleItemPosition();
                View firstVisibleView = layoutManager.findViewByPosition(position);
                return new ViewPosition(position,
                        firstVisibleView == null ? 0 : firstVisibleView.getTop());
            }

            @Override
            public void setViewPosition(@NonNull ViewPosition position) {
                layoutManager.scrollToPositionWithOffset(position.position(), position.offset());
            }

            @Override
            public void showDialogFragment(@NonNull DialogFragment dialog) {
                dialog.show(getParentFragmentManager(), null);
            }

            @Override
            public void toActivity(@NonNull Class<? extends Activity> activityClass,
                                   @NonNull Bundle bundle, int adapterPosition) {
                startActivity(new Intent(requireContext(), activityClass).putExtras(bundle));
            }

            @Override
            public void toDirection(@NonNull NavDirections directions, int adapterPosition) {
                throw new UnsupportedOperationException("Debug settings has no directions.");
            }

            @Override
            public void toFragment(int fragmentId, @Nullable Bundle bundle, int adapterPosition) {
                throw new UnsupportedOperationException("Debug settings has no sub fragments.");
            }

            @Override
            public void updateTitle(int titleId) {
                binding.layoutAppbar.textTitle.setText(titleId);
            }
        };
    }

    private void setupAppbar() {
        binding.layoutAppbar.toolbar.setOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.layoutAppbar.textTitle.setText(R.string.debug_settings);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
    }
}
