package com.winfusion.fragment;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.ArchiveTypeDetector;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.databinding.FragmentSettingsBinding;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.RootfsInstaller;
import com.winfusion.feature.manager.Rootfs;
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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全局调试设置页。
 * 提供 Wine 调试、Box64 日志、日志文件写入等全局调试设置，
 * 以及七个就地执行的动作入口：不必改版本号即可换 rootfs 的「重装 Rootfs」、
 * 只补内置字体与光标主题的「重装字体与光标主题」、
 * 把构建系统产出的 tar 直接解到 rootfs 上的「导入 tar 包」、只换内置 wine 的
 * 「重装 wine」、只换内置 Box64 / Mesa 驱动的「重新解包 Box64 / Mesa 驱动」，
 * 与按容器强制解包原生组件的「重新解包容器组件」。
 */
public class DebugSettingsFragment extends Fragment {

    /** 组件重装进度对话框的 tag，用于避免重复弹出并能在后台任务结束时关掉它。 */
    private static final String REEXTRACT_DIALOG_TAG =
            "DebugSettingsFragment.reextractWinComponents";

    /** tar 包导入进度对话框的 tag，同上。 */
    private static final String IMPORT_ARCHIVE_DIALOG_TAG =
            "DebugSettingsFragment.importArchive";

    /** 「导入 tar 包」的文件选择器，结果回到 {@link #onArchivePicked}。 */
    private final ActivityResultLauncher<String[]> archivePicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onArchivePicked);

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
                this::confirmRootfsReinstall, this::confirmRootfsExtraReinstall,
                this::pickArchive, this::confirmWineReinstall,
                this::confirmBuiltinReinstall, this::chooseContainerForReextract);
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

        showInstallProgressDialog(getString(R.string.environment_configuring));
    }

    /**
     * 确认重装内置字体与光标主题（只重解 rootfs-extra）。
     * <p>
     * 不动 rootfs 本体、不清任何目录，只把内置补充包覆盖解回 {@code <rootfs>/usr}，
     * 所以比「重装 Rootfs」快得多，也不影响容器与 Wine prefix。仍然先确认：与内置包
     * 同名的字体会被换回内置那份，正在跑的容器里合成器还正读着 {@code usr/share/icons}。
     * </p>
     */
    private void confirmRootfsExtraReinstall() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reinstall_rootfs_extra)
                .setMessage(R.string.reinstall_rootfs_extra_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> startRootfsExtraReinstall())
                .show();
    }

    /**
     * 发起重装并弹出进度对话框。
     * <p>
     * 与其它几个重装动作共用同一个 {@link EnvironmentInstallViewModel} 和同一把闸门，
     * 已经有重装在跑（含首次启动的自动安装）时这里直接返回，不会并行解包。
     * </p>
     */
    private void startRootfsExtraReinstall() {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallRootfsExtra())
            return;

        showInstallProgressDialog(getString(R.string.reinstall_rootfs_extra_progress));
    }

    /**
     * 选择要导入的 tar 包。
     * <p>
     * 不按 MIME 过滤：构建系统产出的包在不同文件管理器里可能被报成
     * {@code application/x-tar}、{@code application/octet-stream}，甚至报不出类型，
     * 按 MIME 过滤会把正常文件挡在门外；选完再按内容判类型（见 {@link ArchiveTypeDetector}）。
     * </p>
     */
    private void pickArchive() {
        archivePicker.launch(new String[]{"*/*"});
    }

    /**
     * 选中文件后先确认再解压：导入会覆盖 rootfs 里的同名文件，不能一步走完。
     */
    private void onArchivePicked(@Nullable Uri uri) {
        if (uri == null)
            return;

        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty())
            name = uri.toString();

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.import_archive)
                .setMessage(getString(R.string.import_archive_confirm_message, name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> startArchiveImport(uri))
                .show();
    }

    /**
     * 在后台把选中的 tar 覆盖解到 rootfs 根目录，并展示进度对话框。
     * <p>
     * 包内容与构建系统 {@code pkgs/} 下的布局一致（{@code ./opt/...}、{@code ./usr/...}），
     * 所以解压目标是 rootfs 根而不是容器目录。结束只关对话框并提示，不动内置版本标记，
     * 下次启动才不会因为版本不符把刚导入的内容重装掉。
     * </p>
     * <p>
     * 与「重新解包容器组件」同一套写法：后台任务只带 application context 与 Uri，
     * 收尾那一跳回到主线程按 tag 关对话框。
     * </p>
     */
    private void startArchiveImport(@NonNull Uri uri) {
        // 与「重装 Rootfs / 重装 wine」共用内置产物，两件事不能并行
        if (isInstallDialogShowing())
            return;

        FragmentActivity activity = requireActivity();
        FragmentManager fragmentManager = activity.getSupportFragmentManager();
        if (fragmentManager.findFragmentByTag(IMPORT_ARCHIVE_DIALOG_TAG) != null)
            return;

        InfiniteProgressDialogFragment progressDialog = new InfiniteProgressDialogFragment();
        progressDialog.setArguments(new InfiniteProgressDialogFragmentArgs
                .Builder(R.string.import_archive_progress)
                .build().toBundle());
        progressDialog.show(fragmentManager, IMPORT_ARCHIVE_DIALOG_TAG);

        Context appContext = requireContext().getApplicationContext();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            String result;
            try {
                ArchiveType type = ArchiveTypeDetector.detect(appContext, uri);
                if (type == null) {
                    result = appContext.getString(R.string.import_archive_unsupported);
                } else {
                    TarCompressor.ExtractStats stats =
                            RootfsInstaller.installFromArchive(appContext, uri, type, null);
                    result = describeImport(appContext, stats);
                }
            } catch (Exception e) {
                String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                result = appContext.getString(R.string.import_archive_failed, reason);
            } finally {
                executor.shutdown();
            }

            String message = result;
            LifecycleUi.post(activity, () -> {
                DialogFragment showing = (DialogFragment) activity.getSupportFragmentManager()
                        .findFragmentByTag(IMPORT_ARCHIVE_DIALOG_TAG);
                if (showing != null)
                    showing.dismissAllowingStateLoss();
                if (!isAdded())
                    return;
                // 结果里有条目数、剥掉的前缀、顶层目录与自检，Toast 一行放不下也留不住
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.import_archive)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    /**
     * 把导入结果拼成可读的一段：解了多少条目、剥掉了什么前缀、顶层目录、关键文件在不在。
     * <p>
     * 以前这里只弹一句「完成」：包内路径套娃（{@code data/data/<pkg>/files/rootfs/...}）时
     * 也是「完成」，用户完全看不出实际上一个文件都没覆盖到 rootfs。
     * </p>
     */
    @NonNull
    private static String describeImport(@NonNull Context context,
                                         @NonNull TarCompressor.ExtractStats stats) {
        Path rootfs = Rootfs.INSTANCE.getRootfsDir();
        StringBuilder sb = new StringBuilder(context.getString(R.string.import_archive_done));
        sb.append("\n\nentries ").append(stats.entries)
                .append(" / files ").append(stats.files)
                .append(" / dirs ").append(stats.dirs)
                .append(" / links ").append(stats.links)
                .append(" / ").append(String.format(Locale.ROOT, "%.1f MB",
                        stats.bytes / 1048576.0));
        if (!stats.firstEntry.isEmpty())
            sb.append("\nfrom: ").append(stats.firstEntry);
        if (!stats.strippedPrefix.isEmpty())
            sb.append("\nstripped: ").append(stats.strippedPrefix);
        if (!stats.topLevels.isEmpty())
            sb.append("\ntop: ").append(String.join(", ", stats.topLevels));
        sb.append("\ncheck: usr/lib/libEGL.so=")
                .append(Files.isRegularFile(rootfs.resolve("usr/lib/libEGL.so")))
                .append(", usr/bin/wine=")
                .append(Files.isRegularFile(rootfs.resolve("usr/bin/wine")));
        return sb.toString();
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

        showInstallProgressDialog(getString(R.string.environment_configuring));
    }

    /**
     * 确认后重新解包全局内置组件（Box64 / Mesa 驱动）。
     * <p>
     * 只清掉该组件的版本记录与解压产物再解压一遍，不碰 rootfs 本体、容器与前缀，
     * 所以比「重装 Rootfs」快得多。确认框里顺带写清要换掉的版本 —— 调试时正是要核对
     * 「设备上现在这份是不是我以为的那个」。
     * </p>
     *
     * @param component 组件标识，见 {@link BuiltinManager#COMPONENT_BOX64} /
     *                  {@link BuiltinManager#COMPONENT_MESA}
     */
    private void confirmBuiltinReinstall(@NonNull String component) {
        boolean mesa = BuiltinManager.COMPONENT_MESA.equals(component);
        int titleRes = mesa ? R.string.reinstall_mesa : R.string.reinstall_box64;
        int messageRes = mesa ? R.string.reinstall_mesa_confirm_message
                : R.string.reinstall_box64_confirm_message;
        String version = BuiltinManager.getGlobalComponentVersion(requireContext(), component);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(titleRes)
                .setMessage(getString(messageRes, version))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> startBuiltinReinstall(component))
                .show();
    }

    /**
     * 发起重解包并弹出进度对话框。
     * <p>
     * 与「重装 wine」共用同一个 {@link EnvironmentInstallViewModel}：两者都动内置产物，
     * 不能并行，由 ViewModel 里同一个闸门保证；进度对话框的进度与关闭也统一由
     * {@code MainActivity} 的回调处理。
     * </p>
     */
    private void startBuiltinReinstall(@NonNull String component) {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallBuiltinComponent(component))
            return;

        boolean mesa = BuiltinManager.COMPONENT_MESA.equals(component);
        // 用独立的两条「正在重新解包 X」而不是拿动作名去拼：动作名本身带"重新解包"，
        // 拼进 "正在重新解包 %1$s" 会变成「正在重新解包 重新解包 Box64」
        showInstallProgressDialog(getString(mesa ? R.string.reinstall_mesa_progress
                : R.string.reinstall_box64_progress));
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
     *
     * @param title 对话框标题：重装 Rootfs / wine 用「正在配置环境」，单个内置组件用
     *              「正在重新解包 X」，与确认框、调试日志里的说法保持一致
     */
    private void showInstallProgressDialog(@NonNull String title) {
        FragmentManager fragmentManager = requireActivity().getSupportFragmentManager();
        EnvironmentProgressDialogFragment progressDialog = new EnvironmentProgressDialogFragment();
        progressDialog.setTitle(title);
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
