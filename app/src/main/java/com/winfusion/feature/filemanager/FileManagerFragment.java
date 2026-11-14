package com.winfusion.feature.filemanager;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavBackStackEntry;
import androidx.navigation.NavController;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.env.DrivePaths;
import com.winfusion.databinding.FragmentFileManagerBinding;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.dialog.MenuDialogFragment;
import com.winfusion.dialog.MenuDialogFragmentArgs;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.model.MenuModel;
import com.winfusion.utils.FileNameChecker;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 容器文件管理器。
 * <p>
 * 浏览容器的系统盘 C: 与全部挂载盘，支持新建文件夹、复制、剪切、粘贴、
 * 重命名、删除、查看信息，以及直接运行可执行文件。
 * </p>
 */
public class FileManagerFragment extends Fragment {

    private static final String TAG = "FileManager";
    private static final String VIEW_STYLE_STATE = "file_manager_view_style";
    private static final String PROGRESS_DIALOG_TAG = "FileManagerProgressDialog";
    /** 挑选模式下回传所选项的 SavedStateHandle 键。 */
    public static final String RESULT_PICKED_FILE = "file_manager_picked_file";
    /** 图标挑选模式下回传所选图标源文件的 SavedStateHandle 键。 */
    public static final String RESULT_PICKED_ICON = "file_manager_picked_icon";
    /** 目录大小扫描的中间结果上报间隔，避免频繁刷新对话框。 */
    private static final long SIZE_REPORT_INTERVAL_MS = 200;

    private FragmentFileManagerBinding binding;
    private Container container;
    private FileManagerAdapter adapter;
    private boolean pickMode;
    private boolean pickIconMode;
    private final Deque<FileInfoModel> folderStack = new ArrayDeque<>();

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    /** 目录大小扫描专用线程，避免长时间占用 ioExecutor 阻塞文件操作。 */
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();
    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();
    private Future<?> sizeScanTask;
    private Clipboard clipboard;
    private FileManagerAdapter.ViewStyle viewStyle = FileManagerAdapter.ViewStyle.GRID;

    /**
     * 文件剪贴板。
     */
    private static class Clipboard {

        final Path source;
        final boolean cutMode;

        Clipboard(@NonNull Path source, boolean cutMode) {
            this.source = source;
            this.cutMode = cutMode;
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FileManagerFragmentArgs args = FileManagerFragmentArgs.fromBundle(requireArguments());
        container = ContainerManager.getInstance().getContainerByUUID(args.getContainerUuid());
        if (container == null)
            throw new IllegalArgumentException("Invalid container: " + args.getContainerUuid());
        pickMode = args.getPickFile();
        pickIconMode = args.getPickIcon();
        // 两种挑选模式互斥，图标挑选也是一种挑选
        if (pickIconMode)
            pickMode = true;

        if (savedInstanceState != null) {
            String style = savedInstanceState.getString(VIEW_STYLE_STATE);
            if (style != null)
                viewStyle = FileManagerAdapter.ViewStyle.valueOf(style);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup viewGroup,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentFileManagerBinding.inflate(inflater, viewGroup, false);

        setupToolbar();
        setupList();
        setupPasteButton();

        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        setupBackPress();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 从容器启动返回后前缀可能刚由 wineboot 初始化，盘符随之出现，因此每次恢复都刷新
        refreshContent();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(VIEW_STYLE_STATE, viewStyle.name());
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        cancelSizeScan();
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
        binding = null;
        adapter = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
        scanExecutor.shutdownNow();
    }

    private void setupToolbar() {
        binding.layoutAppbar.textTitle.setText(pickIconMode
                ? R.string.file_manager_pick_icon_title
                : pickMode ? R.string.file_manager_pick_title : R.string.file_manager);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v -> navigateUp());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_file_manager);
        updateViewStyleMenuItem();
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            int itemId = item.getItemId();
            if (itemId == R.id.action_new_folder) {
                showCreateFolderDialog();
                return true;
            }
            if (itemId == R.id.action_view_style) {
                toggleViewStyle();
                return true;
            }
            return false;
        });
    }

    private void setupList() {
        adapter = new FileManagerAdapter(container, this::openEntry, this::showEntryMenu);
        adapter.setViewStyle(viewStyle);
        adapter.setMenuEnabled(!pickMode);
        binding.listFiles.setAdapter(adapter);
        applyLayoutManager();

        binding.swipeRefresh.setOnRefreshListener(() -> {
            refreshContent();
            binding.swipeRefresh.setRefreshing(false);
        });
    }

    private void applyLayoutManager() {
        if (adapter.getViewStyle() == FileManagerAdapter.ViewStyle.GRID) {
            int spanCount = getResources().getInteger(R.integer.file_manager_grid_columns);
            binding.listFiles.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        } else {
            binding.listFiles.setLayoutManager(new LinearLayoutManager(requireContext()));
        }
    }

    private void toggleViewStyle() {
        viewStyle = viewStyle == FileManagerAdapter.ViewStyle.GRID
                ? FileManagerAdapter.ViewStyle.LIST
                : FileManagerAdapter.ViewStyle.GRID;
        adapter.setViewStyle(viewStyle);
        applyLayoutManager();
        updateViewStyleMenuItem();
    }

    private void updateViewStyleMenuItem() {
        if (binding == null)
            return;
        MenuItem viewStyleItem = binding.layoutAppbar.toolbar.getMenu()
                .findItem(R.id.action_view_style);
        if (viewStyleItem != null) {
            viewStyleItem.setIcon(viewStyle == FileManagerAdapter.ViewStyle.GRID
                    ? R.drawable.ic_view_list
                    : R.drawable.ic_view_grid);
        }

        // 根目录是盘符列表，不允许新建文件夹；挑选模式下也不显示
        MenuItem newFolderItem = binding.layoutAppbar.toolbar.getMenu()
                .findItem(R.id.action_new_folder);
        if (newFolderItem != null)
            newFolderItem.setVisible(!folderStack.isEmpty() && !pickMode);
    }

    private void setupPasteButton() {
        binding.buttonPaste.setOnClickListener(v -> pasteFiles());
        updatePasteButton();
    }

    private void setupBackPress() {
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        navigateUp();
                    }
                });
    }

    /**
     * 返回上一级目录，已在根目录时返回上一页。
     */
    private void navigateUp() {
        if (!folderStack.isEmpty()) {
            folderStack.pop();
            refreshContent();
            return;
        }
        NavHostFragment.findNavController(this).popBackStack();
    }

    /**
     * 刷新当前目录内容。
     */
    private void refreshContent() {
        FileInfoModel current = folderStack.peek();
        // 前缀未初始化时盘符尚不存在，给出明确提示而不是"空文件夹"
        boolean prefixReady = container.isWinePrefixInitialized();
        submitIoTask(() -> {
            List<FileInfoModel> list;
            try {
                list = current == null
                        ? FileInfoModel.listRoot(container)
                        : FileInfoModel.listChildren(current.getPath());
            } catch (IOException e) {
                /* 回调是异步的：读完时页面可能已经退出（fragment detached），
                 * 那时 requireContext() 会抛 IllegalStateException 把 App 打崩，
                 * 所以先在执行时刻判一次上下文。 */
                LifecycleUi.post(this, () -> {
                    if (getContext() == null)
                        return;
                    UiUtils.showShortToast(requireContext(), R.string.file_manager_read_failed);
                });
                return;
            }

            LifecycleUi.post(this, () -> {
                if (binding == null || adapter == null)
                    return;
                // 目录可能在读取期间已切换，丢弃过期结果
                if (folderStack.peek() != current)
                    return;
                adapter.submit(list);

                boolean empty = list.isEmpty();
                if (empty && current == null && !prefixReady)
                    binding.textNotice.setText(R.string.file_manager_prefix_not_initialized);
                else
                    binding.textNotice.setText(R.string.file_manager_empty_description);

                binding.textNotice.setVisibility(empty ? VISIBLE : GONE);
                binding.listFiles.setVisibility(empty ? GONE : VISIBLE);
                updateToolbarTitle();
            });
        });
    }

    private void updateToolbarTitle() {
        if (binding == null)
            return;

        updateViewStyleMenuItem();

        if (folderStack.isEmpty()) {
            binding.layoutAppbar.textTitle.setText(pickIconMode
                    ? R.string.file_manager_pick_icon_title
                    : pickMode ? R.string.file_manager_pick_title : R.string.file_manager);
            return;
        }

        StringBuilder builder = new StringBuilder();
        List<FileInfoModel> stack = new ArrayList<>(folderStack);
        for (int i = stack.size() - 1; i >= 0; i--) {
            if (i != stack.size() - 1)
                builder.append('\\');
            builder.append(stack.get(i).getName());
        }
        binding.layoutAppbar.textTitle.setText(builder.toString());
    }

    private void updatePasteButton() {
        if (binding == null)
            return;
        binding.buttonPaste.setVisibility(clipboard == null || pickMode ? GONE : VISIBLE);
    }

    /**
     * 点击条目：目录进入；文件在挑选模式下直接回传，否则询问是否运行。
     */
    private void openEntry(@NonNull FileInfoModel model) {
        if (model.getType() == FileInfoModel.Type.FILE) {
            if (pickIconMode)
                pickIconFile(model);
            else if (pickMode)
                pickFile(model);
            else
                openFile(model);
            return;
        }
        folderStack.push(model);
        refreshContent();
    }

    /**
     * 图标挑选模式：把所选图标源文件的容器内 unix 路径写回上一个页面的 SavedStateHandle。
     * <p>
     * 这里回传的是 unix 路径而不是 DOS 路径，因为图标提取在 App 侧进行，直接使用
     * 容器内路径即可，无需依赖盘符已初始化。
     * </p>
     */
    private void pickIconFile(@NonNull FileInfoModel file) {
        if (!isIconSourceFile(file)) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_pick_icon_invalid);
            return;
        }

        NavController navController = NavHostFragment.findNavController(this);
        NavBackStackEntry previous = navController.getPreviousBackStackEntry();
        if (previous == null) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_pick_icon_invalid);
            return;
        }
        previous.getSavedStateHandle().set(RESULT_PICKED_ICON, file.getPath().toString());
        navController.popBackStack();
    }

    /**
     * 是否属于可作为图标来源的文件类型。
     */
    private boolean isIconSourceFile(@NonNull FileInfoModel file) {
        String name = file.getName().toLowerCase(Locale.ENGLISH);
        return name.endsWith(".exe") || name.endsWith(".dll") || name.endsWith(".ico");
    }

    /**
     * 挑选模式：把所选文件的 DOS 路径写回上一个页面的 SavedStateHandle。
     */
    private void pickFile(@NonNull FileInfoModel file) {
        if (!isRunnableFile(file)) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_pick_invalid);
            return;
        }

        String dosPath = DrivePaths.toDosPath(container, file.getPath());
        if (dosPath == null) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_pick_invalid);
            return;
        }

        NavController navController = NavHostFragment.findNavController(this);
        NavBackStackEntry previous = navController.getPreviousBackStackEntry();
        if (previous == null) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_pick_invalid);
            return;
        }
        previous.getSavedStateHandle().set(RESULT_PICKED_FILE, dosPath);
        navController.popBackStack();
    }

    /**
     * 是否属于允许创建快捷方式的可执行文件类型。
     */
    private boolean isRunnableFile(@NonNull FileInfoModel file) {
        String name = file.getName().toLowerCase(Locale.ENGLISH);
        return name.endsWith(".exe") || name.endsWith(".bat") || name.endsWith(".msi")
                || name.endsWith(".lnk");
    }

    private void openFile(@NonNull FileInfoModel file) {
        if (!isRunnableFile(file)) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_cannot_run);
            return;
        }

        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.file_manager_run_title)
                        .setMessage(getString(R.string.file_manager_run_description, file.getName()))
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> launchFile(file))
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getParentFragmentManager(), null);
    }

    private void launchFile(@NonNull FileInfoModel file) {
        // .lnk 也直接交给 explorer 的 ShellExecute 解析，由 shell 处理关联
        String dosPath = DrivePaths.toDosPath(container, file.getPath());
        if (dosPath == null) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_cannot_run);
            return;
        }

        Bundle extras = new Bundle();
        extras.putString("mode", LaunchMode.Container.name());
        extras.putString("uuid", container.getUUID());
        extras.putString("exec_path", dosPath);
        Navigation.findNavController(requireActivity(), R.id.fragment_container)
                .navigate(R.id.activity_wine, extras);
    }

    /**
     * 条目菜单：重命名、复制、剪切、删除、信息。
     * <p>盘符是 dosdevices 下的软链，不提供修改类操作。</p>
     */
    private void showEntryMenu(@NonNull FileInfoModel model) {
        ArrayList<MenuModel> list = new ArrayList<>();
        if (model.getType() != FileInfoModel.Type.DRIVE) {
            list.add(new MenuModel(R.drawable.ic_edit, R.string.rename, true,
                    () -> showRenameDialog(model)));
            list.add(new MenuModel(R.drawable.ic_content_copy, R.string.copy, true,
                    () -> setClipboard(model, false)));
            list.add(new MenuModel(R.drawable.ic_content_cut, R.string.cut, true,
                    () -> setClipboard(model, true)));
            list.add(new MenuModel(R.drawable.ic_delete_forever, R.string.remove, true,
                    () -> confirmRemove(model)));
        }
        list.add(new MenuModel(R.drawable.ic_info, R.string.details, true,
                () -> showFileInfo(model)));

        MenuDialogFragment dialog = new MenuDialogFragment(list);
        dialog.setArguments(new MenuDialogFragmentArgs.Builder(R.string.file_manager)
                .build().toBundle());
        dialog.show(getParentFragmentManager(), null);
    }

    private void showCreateFolderDialog() {
        if (folderStack.isEmpty()) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_paste_invalid);
            return;
        }

        EditTextDialogFragment dialog = new EditTextDialogFragment(name -> {
            Path directory = folderStack.peek().getPath();
            Path target = directory.resolve(name);
            submitIoTask(() -> {
                try {
                    Files.createDirectory(target);
                    LifecycleUi.post(this, this::refreshContent);
                } catch (IOException e) {
                    LifecycleUi.post(this, () -> {
                        if (getContext() == null)
                            return;
                        UiUtils.showShortToast(requireContext(),
                                R.string.file_manager_create_folder_failed);
                    });
                }
            });
        }, new FileNameChecker());

        dialog.setArguments(new EditTextDialogFragmentArgs.Builder(R.string.new_folder, "")
                .build().toBundle());
        dialog.show(getParentFragmentManager(), null);
    }

    private void showRenameDialog(@NonNull FileInfoModel model) {
        EditTextDialogFragment dialog = new EditTextDialogFragment(name -> {
            Path directory = model.getPath().getParent();
            if (directory == null)
                return;

            Path target = directory.resolve(name);
            submitIoTask(() -> {
                try {
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                        throw new FileAlreadyExistsException(target.toString());
                    Files.move(model.getPath(), target);
                    LifecycleUi.post(this, this::refreshContent);
                } catch (IOException e) {
                    LifecycleUi.post(this, () -> {
                        if (getContext() == null)
                            return;
                        UiUtils.showShortToast(requireContext(),
                                R.string.file_manager_rename_failed);
                    });
                }
            });
        }, new FileNameChecker());

        dialog.setArguments(new EditTextDialogFragmentArgs.Builder(R.string.rename,
                model.getName()).build().toBundle());
        dialog.show(getParentFragmentManager(), null);
    }

    private void setClipboard(@NonNull FileInfoModel model, boolean cutMode) {
        clipboard = new Clipboard(model.getPath(), cutMode);
        updatePasteButton();
    }

    private void pasteFiles() {
        Clipboard current = clipboard;
        FileInfoModel parent = folderStack.peek();
        if (current == null || parent == null) {
            UiUtils.showShortToast(requireContext(), R.string.file_manager_paste_invalid);
            return;
        }

        Path targetDirectory = parent.getPath();
        showProgress(R.string.file_manager_copying);
        submitIoTask(() -> {
            try {
                Path target = targetDirectory.resolve(current.source.getFileName());
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                    throw new FileAlreadyExistsException(target.toString());
                if (Files.isDirectory(current.source))
                    copyDirectory(current.source, target);
                else
                    Files.copy(current.source, target);
                if (current.cutMode)
                    deleteRecursively(current.source);
            } catch (IOException e) {
                LifecycleUi.post(this, () -> {
                    dismissProgress();
                    UiUtils.showShortToast(requireContext(), R.string.file_manager_paste_failed);
                });
                return;
            }

            LifecycleUi.post(this, () -> {
                dismissProgress();
                clipboard = null;
                updatePasteButton();
                refreshContent();
            });
        });
    }

    private void confirmRemove(@NonNull FileInfoModel model) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.remove)
                        .setMessage(getString(R.string.file_manager_remove_description, model.getName()))
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> removeEntry(model))
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getParentFragmentManager(), null);
    }

    private void removeEntry(@NonNull FileInfoModel model) {
        showProgress(R.string.file_manager_removing);
        submitIoTask(() -> {
            try {
                deleteRecursively(model.getPath());
            } catch (IOException e) {
                LifecycleUi.post(this, () -> {
                    dismissProgress();
                    UiUtils.showShortToast(requireContext(), R.string.file_manager_remove_failed);
                });
                return;
            }

            LifecycleUi.post(this, () -> {
                dismissProgress();
                if (clipboard != null && clipboard.source.equals(model.getPath())) {
                    clipboard = null;
                    updatePasteButton();
                }
                refreshContent();
            });
        });
    }

    private void showFileInfo(@NonNull FileInfoModel model) {
        String type = switch (model.getType()) {
            case DRIVE -> getString(R.string.file_manager_type_drive);
            case DIRECTORY -> getString(R.string.file_manager_type_folder);
            default -> getString(R.string.file_manager_type_file);
        };

        String location = null;
        if (model.getType() != FileInfoModel.Type.DRIVE) {
            Path parent = model.getPath().getParent();
            if (parent != null)
                location = DrivePaths.toDosPath(container, parent);
        }

        long modified;
        try {
            modified = Files.getLastModifiedTime(model.getPath()).toMillis();
        } catch (IOException | RuntimeException e) {
            modified = 0;
        }
        String date = DateFormat.getDateTimeInstance(DateFormat.SHORT,
                DateFormat.SHORT).format(new Date(modified));

        boolean isFile = model.getType() == FileInfoModel.Type.FILE;
        String initialSize = isFile
                ? FileManagerAdapter.formatSize(model.getSize())
                : getString(R.string.file_manager_calculating);

        // 对话框先弹出，盘与文件夹的内容大小在后台统计并实时刷新
        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(model.getName())
                .setMessage(buildInfoMessage(type, initialSize, location, date, -1))
                .setPositiveButton(android.R.string.ok, null)
                .create();

        if (isFile) {
            new WrappedDialogFragment(dialog).show(getParentFragmentManager(), null);
            return;
        }

        // 对话框关闭后停止扫描，避免用户快速关闭时白扫整个盘
        dialog.setOnDismissListener(d -> cancelSizeScan());
        new WrappedDialogFragment(dialog).show(getParentFragmentManager(), null);

        final String typeLabel = type;
        final String locationText = location;
        final String dateText = date;
        boolean showItemCount = model.getType() == FileInfoModel.Type.DIRECTORY;
        Path root = model.getPath();

        if (sizeScanTask != null)
            sizeScanTask.cancel(true);
        try {
            sizeScanTask = scanExecutor.submit(() -> {
                int itemCount = showItemCount ? countChildren(root) : -1;
                final int items = itemCount;
                scanContentSize(root, size -> {
                    String sizeText = FileManagerAdapter.formatSize(size);
                    LifecycleUi.post(this, () -> {
                        if (dialog.isShowing())
                            dialog.setMessage(buildInfoMessage(typeLabel, sizeText, locationText,
                                    dateText, items));
                    });
                });
            });
        } catch (RejectedExecutionException e) {
            // 页面销毁后线程池已关闭
            sizeScanTask = null;
        }
    }

    /**
     * 停止正在进行的目录大小扫描。
     */
    private void cancelSizeScan() {
        if (sizeScanTask != null) {
            sizeScanTask.cancel(true);
            sizeScanTask = null;
        }
    }

    /**
     * 组装文件信息对话框的正文。
     *
     * @param itemCount 目录的直接子项数量；小于 0 时不显示
     */
    @NonNull
    private String buildInfoMessage(@NonNull String type, @NonNull String size,
                                    @Nullable String location, @NonNull String date, int itemCount) {

        StringBuilder builder = new StringBuilder(getString(R.string.file_manager_info_message,
                type, size, date));
        if (location != null && !location.isEmpty())
            builder.append('\n').append(getString(R.string.file_manager_info_location, location));
        if (itemCount >= 0)
            builder.append('\n').append(getString(R.string.file_manager_item_count, itemCount));
        return builder.toString();
    }

    /**
     * 统计目录的直接子项数量。
     */
    private int countChildren(@NonNull Path directory) {
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path ignored : stream)
                count++;
        } catch (IOException | RuntimeException ignored) {
        }
        return count;
    }

    /**
     * 递归累加目录内容大小，期间以节流回调上报中间结果。
     * <p>
     * 不跟随符号链接，避免软链成环导致死循环。
     * </p>
     *
     * @param root     目录根
     * @param progress 中间结果与最终结果的回调（后台线程）
     */
    private void scanContentSize(@NonNull Path root, @NonNull Consumer<Long> progress) {
        long total = 0;
        long lastReport = 0;
        ArrayDeque<Path> stack = new ArrayDeque<>();
        stack.push(root);

        while (!stack.isEmpty()) {
            if (Thread.currentThread().isInterrupted())
                return;

            Path current = stack.pop();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(current)) {
                for (Path child : stream) {
                    try {
                        if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
                            stack.push(child);
                        else if (Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
                            total += Files.size(child);
                    } catch (IOException | RuntimeException ignored) {
                        // 单个条目失败不影响继续统计
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }

            long now = SystemClock.uptimeMillis();
            if (now - lastReport >= SIZE_REPORT_INTERVAL_MS) {
                lastReport = now;
                progress.accept(total);
            }
        }
        progress.accept(total);
    }

    private void showProgress(int msgId) {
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

    private void submitIoTask(@NonNull Runnable task) {
        FutureTask<Void> future = new FutureTask<>(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                // 后台异常不能静默吞掉，否则 UI 永远等不到回调
                Log.e(TAG, "File operation failed.", t);
                LifecycleUi.post(this, () -> {
                    if (isAdded())
                        UiUtils.showShortToast(requireContext(),
                                R.string.file_manager_operation_failed);
                });
            }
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
        }
    }

    private static void copyDirectory(@NonNull Path source, @NonNull Path target) throws IOException {
        Files.createDirectories(target);
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(source)) {
            for (Path path : stream) {
                Path destination = target.resolve(path.getFileName());
                if (Files.isSymbolicLink(path))
                    Files.copy(path, destination, LinkOption.NOFOLLOW_LINKS);
                else if (Files.isDirectory(path))
                    copyDirectory(path, destination);
                else
                    Files.copy(path, destination);
            }
        }
    }

    private static void deleteRecursively(@NonNull Path path) throws IOException {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(path)) {
                for (Path child : stream)
                    deleteRecursively(child);
            }
        }
        Files.deleteIfExists(path);
    }
}
