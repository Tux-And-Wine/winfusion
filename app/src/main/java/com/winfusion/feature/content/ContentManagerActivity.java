package com.winfusion.feature.content;

import static android.view.View.GONE;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.adapter.common.ItemCallback;
import com.winfusion.core.adrenotools.AdrenoToolsDriver;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.databinding.ActivityContentManagerBinding;
import com.winfusion.databinding.ListItemMenuBinding;
import com.winfusion.dialog.ContentDetailsDialogFragment;
import com.winfusion.dialog.ContentDetailsDialogFragmentArgs;
import com.winfusion.dialog.DownloadProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.dialog.MenuDialogFragment;
import com.winfusion.dialog.MenuDialogFragmentArgs;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.content.model.AdrenoToolsDriverModel;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.BuiltinContentModel;
import com.winfusion.feature.content.model.RemoteContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.content.model.WfpModel;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Installable;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.model.MenuModel;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.ThemeUtils;
import com.winfusion.utils.NoFilterArrayAdapter;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.winfusion.feature.content.ContentManagerViewModel.Filter;

public class ContentManagerActivity extends AppCompatActivity {

    private static final String ProgressDialogTag = "ProgressDialog";
    private static final String DownloadProgressDialogTag = "DownloadProgressDialog";

    private ActivityContentManagerBinding binding;
    private ContentManagerViewModel viewModel;
    private LaunchMode mode;
    private Filter modeFilter = Filter.All;
    private ContentAdapter adapter;
    private GridLayoutManager layoutManager;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityContentManagerBinding.inflate(getLayoutInflater());

        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        // 后台任务与页面状态全部在 ViewModel 中，旋转重建后自动恢复
        viewModel = new ViewModelProvider(this).get(ContentManagerViewModel.class);

        // 启动参数决定纯 UI 行为（标题、入口显隐），每次创建都要解析
        ContentManagerActivityArgs args =
                ContentManagerActivityArgs.fromBundle(getIntent().getExtras());
        mode = LaunchMode.valueOf(args.getMode());
        if (args.getFilter() != null)
            modeFilter = Filter.valueOf(args.getFilter());

        // 配置校验与容器绑定只在首次创建时执行
        if (!viewModel.isInitialized() && !initViewModelConfig()) {
            showErrorDialog(getString(R.string.invalid_parameter), true);
            return;
        }

        setupAdapter();
        setupTitle();
        setupSwipeRefresh();
        setupButtons();
        setupObservers();

        // 带过滤条件进来的（设置主页的「MIDI 音色库管理」就是这样）不显示类型下拉：
        // 列表已经限定成一类内容，再摆一个「全部」只会让人以为这里能管别的组件。
        if (mode == LaunchMode.Standalone && modeFilter == Filter.All) {
            setupContentDropdownMenu();
            viewModel.applyFilter(Filter.All);
        } else {
            binding.textLayoutType.setVisibility(GONE);
            viewModel.applyFilter(modeFilter);
        }
        viewModel.refresh(true);
    }

    /**
     * 校验参数并把容器/快捷方式配置绑定到 ViewModel（仅在首次创建时执行一次）。
     */
    private boolean initViewModelConfig() {
        ContentManagerActivityArgs args =
                ContentManagerActivityArgs.fromBundle(getIntent().getExtras());

        if (mode != LaunchMode.Standalone &&
                modeFilter != Filter.Box64 &&
                modeFilter != Filter.Wine &&
                modeFilter != Filter.FEX &&
                modeFilter != Filter.Box64EC &&
                modeFilter != Filter.WowBox64 &&
                modeFilter != Filter.DirectX_8_to_11 &&
                modeFilter != Filter.DirectX_12 &&
                modeFilter != Filter.Vulkan_Driver &&
                modeFilter != Filter.OpenGL_Driver &&
                modeFilter != Filter.AdrenoTools &&
                modeFilter != Filter.Soundfont) {
            return false;
        }

        if (mode == LaunchMode.Standalone) {
            viewModel.init(mode, modeFilter, null, null, null);
            return true;
        }
        if (args.getUuid() == null)
            return false;
        if (mode == LaunchMode.Container) {
            Container container = ContainerManager.getInstance()
                    .getContainerByUUID(args.getUuid());
            if (container == null)
                return false;
            viewModel.init(mode, modeFilter, new SettingWrapper(container.getConfig()),
                    container, null);
        } else if (mode == LaunchMode.Shortcut) {
            Shortcut shortcut = ShortcutManager.getInstance().getShortcutByUUID(args.getUuid());
            if (shortcut == null)
                return false;
            viewModel.init(mode, modeFilter, new SettingWrapper(shortcut.getConfig()),
                    null, shortcut);
        }
        return true;
    }

    private void setupObservers() {
        viewModel.getDisplayModels().observe(this, models -> {
            if (binding.swipeRefresh.isRefreshing())
                binding.swipeRefresh.setRefreshing(false);
            adapter.submitList(new ArrayList<>(models), () -> {
                if (binding == null || adapter == null)
                    return;
                if (mode == LaunchMode.Standalone)
                    binding.listContents.scrollToPosition(0);
                else
                    updateSelection(adapter.getCurrentList());
            });
        });

        viewModel.getLoading().observe(this, loading -> {
            if (Boolean.TRUE.equals(loading))
                showProgressDialog();
            else
                dismissProgressDialog();
        });

        viewModel.getDownloadState().observe(this, state -> {
            if (state != null)
                showDownloadProgressDialog();
        });

        viewModel.getError().observe(this, message -> {
            if (message == null)
                return;
            viewModel.consumeError();
            showErrorDialog(message, false);
        });

        viewModel.getPendingInstallConfirm().observe(this, installable -> {
            if (installable == null)
                return;
            viewModel.consumePendingInstall();
            showInstallConfirmDialog(installable);
        });

        viewModel.getToastMessage().observe(this, resId -> {
            if (resId == null)
                return;
            viewModel.consumeToast();
            UiUtils.showShortToast(this, resId);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 只有「全部」那页才需要远程组件目录：限定成音色库的页面拿它没用，
        // 拉回来也会被 filterModels 丢掉。
        if (mode == LaunchMode.Standalone && modeFilter == Filter.All)
            viewModel.fetchRemoteContents();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        layoutManager.setSpanCount(getResources().getInteger(R.integer.content_list_grid_columns));
        for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (fragment instanceof DialogFragment dialogFragment)
                dialogFragment.dismissAllowingStateLoss();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        binding = null;
        adapter = null;
        layoutManager = null;
    }

    private void setupAdapter() {
        adapter = new ContentAdapter(new ItemCallback() {

            @Override
            public void onClick(int position) {
                List<BaseContentModel> models = adapter.getCurrentList();
                if (position < 0 || position >= models.size())
                    return;

                showMenuDialog(models.get(position));
            }

            @Override
            public boolean onLongClick(int position) {
                return false;
            }

            @Override
            public void onSelected(int position) {
                List<BaseContentModel> models = adapter.getCurrentList();
                if (position < 0 || position >= models.size())
                    return;

                BaseContentModel model = models.get(position);
                if (model == null)
                    return;

                String contentId = ContentManagerViewModel.getContentId(model);
                if (contentId == null)
                    return;

                if (model instanceof WfpModel wfpModel)
                    confirmSwitchWfp(wfpModel);
                else
                    selectContent(model);
            }
        });

        layoutManager = new GridLayoutManager(this,
                getResources().getInteger(R.integer.content_list_grid_columns));
        binding.listContents.setAdapter(adapter);
        binding.listContents.setLayoutManager(layoutManager);
        UiUtils.hideExtendedFloatingActionButtonOnScroll(binding.listContents, binding.buttonAdd);
    }

    private void selectContent(@NonNull BaseContentModel model) {
        viewModel.selectContent(model);
    }

    private void confirmSwitchWfp(@NonNull WfpModel model) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.switch_content)
                        .setMessage(getString(R.string.switch_content_description, model.getTitle()))
                        .setPositiveButton(android.R.string.ok, (dialog, which) ->
                                installAndSelectWfp(model))
                        .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                                viewModel.applyFilter(viewModel.getCurrentFilter()))
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void installAndSelectWfp(@NonNull WfpModel model) {
        String contentId = model.getWfp().toIdentifier();
        if (contentId == null)
            return;
        WfpType type = model.getWfp().getWfpType();
        // 内置候选不会走到这里（它不是 WfpModel），所以 wfpHome 必然非空
        // FEX / wowbox64 的产物由启动链写入 wine 本体，选中时只落配置（见 WineConfigure）
        boolean lazyExtract = type == WfpType.DXVK || type == WfpType.VKD3D
                || type == WfpType.FEX || type == WfpType.Box64EC
                || type == WfpType.WowBox64;
        if (lazyExtract) {
            selectContent(model);
            UiUtils.showShortToast(this, R.string.switch_content_success);
            viewModel.refresh(false);
            return;
        }

        String oldId = viewModel.getSelectedContentId();
        viewModel.switchWfp(contentId, type, oldId);
    }

    private void setupTitle() {
        if (mode == LaunchMode.Standalone) {
            binding.layoutAppbar.textTitle.setText(
                    modeFilter == Filter.Soundfont ? R.string.midi_soundfont_manager
                            : R.string.contents_manager);
            binding.layoutAppbar.textDescription.setVisibility(GONE);
        } else {
            updateTitleByMode();
            updateTitleByModeFilter();
        }
    }

    private void setupSwipeRefresh() {
        binding.swipeRefresh.setOnRefreshListener(() -> viewModel.refresh(false));
    }

    private void setupButtons() {
        binding.buttonAdd.setOnClickListener(v -> {
            int msgId;
            if (modeFilter == Filter.Soundfont)
                msgId = R.string.install_sf2_description;
            else if (mode == LaunchMode.Standalone)
                msgId = R.string.install_content_description;
            else
                msgId = R.string.install_wfp_description;

            new WrappedDialogFragment(
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.select_file)
                            .setMessage(msgId)
                            .setPositiveButton(android.R.string.ok, (dialog, which) ->
                                    openSystemFilePicker())
                            .create()
            ).show(getSupportFragmentManager(), null);
        });

        binding.layoutAppbar.toolbar.setOnClickListener(v -> finish());
    }

    private void setupContentDropdownMenu() {
        ArrayList<ContentDropdownArrayAdapter.Item> items = new ArrayList<>();
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_widgets, R.string.all, Filter.All,
                getString(R.string.all)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_box64, R.string.box64, Filter.Box64,
                getString(R.string.box64)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_winehq, R.string.wine, Filter.Wine,
                getString(R.string.wine)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_fex, R.string.fex, Filter.FEX,
                getString(R.string.fex)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_box64, R.string.box64ec,
                Filter.Box64EC, getString(R.string.box64ec)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_box64, R.string.wowbox64,
                Filter.WowBox64, getString(R.string.wowbox64)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_dx,
                R.string.directx_wrapper, Filter.DirectX_Wrapper, getString(R.string.directx_wrapper)));
        // 这一页是 Mesa 包页面：只列 Mesa 驱动包，用来换 turnip + zink 这一整包。
        // 包装层与社区驱动已经不是这里的选项 —— 它们是「驱动类型」，在容器设置里选。
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_mesa,
                R.string.mesa, Filter.Vulkan_Driver, getString(R.string.mesa)));
        items.add(new ContentDropdownArrayAdapter.Item(R.drawable.ic_gpu,
                R.string.adrenotools_driver, Filter.AdrenoTools,
                getString(R.string.adrenotools_driver)));

        ContentDropdownArrayAdapter adapter = new ContentDropdownArrayAdapter(this, items);
        binding.autoTextType.setAdapter(adapter);
        binding.autoTextType.setText(R.string.all);
        binding.autoTextType.setOnItemClickListener((parent, view, position, id) -> {
            ContentDropdownArrayAdapter.Item item =
                    (ContentDropdownArrayAdapter.Item) parent.getItemAtPosition(position);
            if (item == null)
                return;
            viewModel.applyFilter(item.filter);
        });
    }

    private void showContentDetailsDialog(@NonNull BaseContentModel model) {
        ContentDetailsDialogFragment dialog;

        if (model instanceof SoundfontModel soundfontModel) {
            dialog = new ContentDetailsDialogFragment(soundfontModel.getInfo(), null, null);
        } else if (model instanceof WfpModel wfpModel) {
            dialog = new ContentDetailsDialogFragment(wfpModel.getWfp(), null, null);
        } else if (model instanceof BuiltinContentModel builtinContentModel) {
            // 内置组件没有 info.json，这里按已知字段拼一个只读条目
            dialog = new ContentDetailsDialogFragment(
                    builtinContentModel.getWfpType(), builtinContentModel.getTitle(), null, null);
        } else if (model instanceof AdrenoToolsDriverModel driverModel) {
            // 字段全部来自包内 meta.json
            dialog = new ContentDetailsDialogFragment(driverModel.getMeta(), null, null);
        } else {
            return;
        }

        dialog.setArguments(new ContentDetailsDialogFragmentArgs.Builder().build().toBundle());
        dialog.show(getSupportFragmentManager(), null);
    }

    private void showMenuDialog(@NonNull BaseContentModel model) {
        ArrayList<MenuModel> list = new ArrayList<>();

        if (model instanceof RemoteContentModel remoteContentModel) {
            list.add(new MenuModel(R.drawable.ic_file_download, R.string.download_and_install, true, () ->
                    downloadRemoteContent(remoteContentModel)));
        } else if (model instanceof AdrenoToolsDriverModel) {
            // 详情直接读包内 meta.json。这类包不是 wfp，没有 info.json 那套字段
            list.add(new MenuModel(R.drawable.ic_file, R.string.details, true, () ->
                    showContentDetailsDialog(model)));
            list.add(new MenuModel(R.drawable.ic_delete_forever, R.string.uninstall, true, () ->
                    showDeleteContentDialog(model)));
        } else {
            list.add(new MenuModel(R.drawable.ic_file, R.string.details, true, () ->
                    showContentDetailsDialog(model)));

            // 音色库以前只有「详情」：卸载项只对 WfpModel 加，导入的 .sf2 因此删不掉
            // （showDeleteContentDialog 早就支持 SoundfontModel 了，只是没人能点到）。
            // 内置那份不给删：删掉容器就没音色库可加载，而且下次启动会被重新解压回来。
            // WfpModel 只表示真实安装的包；内置候选是 BuiltinContentModel，天然没有卸载项
            if (model instanceof WfpModel)
                list.add(new MenuModel(R.drawable.ic_delete_forever, R.string.uninstall, true, () ->
                        showDeleteContentDialog(model)));
            else if (model instanceof SoundfontModel soundfontModel && !soundfontModel.isBuiltin())
                list.add(new MenuModel(R.drawable.ic_delete_forever, R.string.uninstall, true, () ->
                        showDeleteContentDialog(model)));
        }

        MenuDialogFragment dialog = new MenuDialogFragment(list);
        dialog.setArguments(new MenuDialogFragmentArgs.Builder(R.string.edit).build().toBundle());
        dialog.show(getSupportFragmentManager(), null);
    }

    private void downloadRemoteContent(@NonNull RemoteContentModel model) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.download_and_install)
                        .setMessage(getString(R.string.download_content_description,
                                model.getContent().getName()))
                        .setPositiveButton(android.R.string.ok, (dialog, which) ->
                                viewModel.downloadRemote(model.getContent()))
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showDeleteContentDialog(@NonNull BaseContentModel model) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.uninstall)
                        .setMessage(R.string.uninstall_content_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            if (model instanceof AdrenoToolsDriverModel driverModel) {
                                // 驱动目录在 contents/adrenotools 下，与 rootfs 无关，直接删
                                AdrenoToolsDriver.uninstall(driverModel.getMeta().id);
                            } else if (model instanceof SoundfontModel soundfontModel) {
                                ContentManager.getInstance().uninstallSoundfont(soundfontModel.getFileName());
                                // 文件已经没了，还留在某个容器的「加载的音色库」里只会显示一个不存在的名字
                                ContentManager.getInstance().removeSoundfontFromLoadLists(
                                        soundfontModel.getFileName());
                            } else if (model instanceof WfpModel wfpModel) {
                                if (wfpModel.getWfp().toIdentifier() == null)
                                    return;
                                try {
                                    ContentManager.getInstance().uninstallWfp(wfpModel.getWfp());
                                } catch (ContentManager.WfpInUseException e) {
                                    showErrorDialog(getString(R.string.wfp_in_use_description), false);
                                    return;
                                } catch (IOException e) {
                                    showErrorDialog(e.toString(), false);
                                }
                            }

                            viewModel.refresh(false);
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showInstallConfirmDialog(@NonNull Installable installable) {
        ContentDetailsDialogFragment dialog;

        Runnable onPositiveCallback = () -> {
            boolean installed = false;
            try {
                installable.install();
                installed = true;
            } catch (Installable.InstallFailedException e) {
                showErrorDialog(getString(R.string.install_failed) + ": " + e, false);
            }

            if (installed) {
                if (installable instanceof ContentManager.SoundfontInstaller soundfontInstaller) {
                    // 音色库管理页是全局页面（Standalone），没有容器上下文，所以这里只能把文件装好；
                    // 「这个容器加载哪几个」由容器设置里那行多选决定。以前这里是无声失败
                    // （settingWrapper 为 null 直接返回），表现就是「装完了，设置里还是老库、删也删不掉」。
                    boolean added = viewModel.addSoundfontToLoad(soundfontInstaller.getFileName());
                    UiUtils.showShortToast(this, added
                            ? R.string.install_soundfont_success_description
                            : R.string.install_soundfont_installed_description);
                } else {
                    UiUtils.showShortToast(this, R.string.install_success_description);
                }
            }

            viewModel.refresh(false);
            ContentManager.getInstance().clearInstallCache();
        };

        Runnable onNegativeCallback = () -> ContentManager.getInstance().clearInstallCache();

        if (installable instanceof ContentManager.WfpInstaller wfpInstaller)
            dialog = new ContentDetailsDialogFragment(wfpInstaller.getWfp(), onPositiveCallback,
                    onNegativeCallback);
        else if (installable instanceof ContentManager.SoundfontInstaller soundfontInstaller)
            dialog = new ContentDetailsDialogFragment(soundfontInstaller.getInfo(), onPositiveCallback,
                    onNegativeCallback);
        else
            return;

        dialog.setArguments(new ContentDetailsDialogFragmentArgs.Builder().setPositiveBtn(R.string._continue)
                .build().toBundle());
        dialog.show(getSupportFragmentManager(), null);
    }

    private void showErrorDialog(@NonNull String errorMsg, boolean exit) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.error)
                        .setMessage(errorMsg)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            if (exit)
                                finish();
                        })
                        .setCancelable(false)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showProgressDialog() {
        if (getSupportFragmentManager().findFragmentByTag(ProgressDialogTag) != null)
            return;
        InfiniteProgressDialogFragment dialog = new InfiniteProgressDialogFragment();
        dialog.setArguments(new InfiniteProgressDialogFragmentArgs.Builder(R.string.loading)
                .build().toBundle());
        dialog.show(getSupportFragmentManager(), ProgressDialogTag);
    }

    private void dismissProgressDialog() {
        DialogFragment dialog = (DialogFragment) getSupportFragmentManager().findFragmentByTag(ProgressDialogTag);
        if (dialog == null)
            return;
        dialog.dismissAllowingStateLoss();
    }

    private void showDownloadProgressDialog() {
        if (getSupportFragmentManager().findFragmentByTag(DownloadProgressDialogTag) != null)
            return;
        new DownloadProgressDialogFragment().show(getSupportFragmentManager(), DownloadProgressDialogTag);
    }

    private void updateTitleByMode() {
        SettingWrapper settingWrapper = viewModel.getSettingWrapper();
        if (settingWrapper == null)
            return;
        if (mode == LaunchMode.Container)
            binding.layoutAppbar.textDescription.setText(settingWrapper.getContainerInfoName());
        else if (mode == LaunchMode.Shortcut)
            binding.layoutAppbar.textDescription.setText(settingWrapper.getShortcutInfoName());
    }

    private void updateTitleByModeFilter() {
        int titleId = 0;

        if (modeFilter == Filter.Wine)
            titleId = R.string.choose_wine;
        else if (modeFilter == Filter.Box64)
            titleId = R.string.choose_box64;
        else if (modeFilter == Filter.FEX)
            titleId = R.string.choose_fex;
        else if (modeFilter == Filter.Box64EC)
            titleId = R.string.box64ec;
        else if (modeFilter == Filter.WowBox64)
            titleId = R.string.wowbox64;
        else if (modeFilter == Filter.Soundfont)
            titleId = R.string.choose_soundfont;
        else if (modeFilter == Filter.DirectX_8_to_11)
            titleId = R.string.choose_directx_8_11_wrapper;
        else if (modeFilter == Filter.DirectX_12)
            titleId = R.string.choose_directx_12_wrapper;
        // 这一页只列 Mesa 驱动包（包装层已改为驱动类型、不再是这里的一项），
        // 标题跟着叫「选择 Mesa 版本」，免得用户以为还能在这里选包装层。
        else if (modeFilter == Filter.Vulkan_Driver)
            titleId = R.string.choose_mesa_version;
        else if (modeFilter == Filter.OpenGL_Driver)
            titleId = R.string.choose_opengl_driver;
        else if (modeFilter == Filter.AdrenoTools)
            titleId = R.string.adrenotools_driver;

        if (titleId != 0)
            binding.layoutAppbar.textTitle.setText(titleId);
    }

    private void updateSelection(@NonNull List<BaseContentModel> models) {
        String selectedContentId = viewModel.getSelectedContentId();
        if (selectedContentId == null)
            return;
        int i = 0;
        for (; i < models.size(); i++) {
            if (Objects.equals(ContentManagerViewModel.getContentId(models.get(i)), selectedContentId))
                break;
        }
        if (i < models.size())
            adapter.setSelectedPosition(i);
        else
            adapter.setSelectedPosition(-1);
    }

    private void openSystemFilePicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        systemFilePickerLauncher.launch(intent);
    }

    private final ActivityResultLauncher<Intent> systemFilePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri == null)
                        return;
                    viewModel.installFromUri(uri);
                }
            }
    );

    protected static class ContentDropdownArrayAdapter
            extends NoFilterArrayAdapter<ContentDropdownArrayAdapter.Item> {

        public ContentDropdownArrayAdapter(@NonNull Context context,
                                           @NonNull List<Item> objects) {

            super(context, 0, objects);
        }

        @NonNull
        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            if (convertView == null) {
                convertView = ListItemMenuBinding.inflate(LayoutInflater.from(parent.getContext()),
                        parent, false).getRoot();
            }

            ListItemMenuBinding binding = ListItemMenuBinding.bind(convertView);
            Item item = getItem(position);
            if (item != null) {
                binding.textTitle.setText(item.titleId);
                binding.imageIcon.setImageResource(item.iconId);
                // 只有自带配色、不该被染色的品牌 logo 才跳过 tint。
                // 其余图标（含自带 android:tint 的单色矢量，如 ic_widgets / ic_gpu）一律显式染色：
                // 这里若调用 setImageTintList(null)，会把 Drawable 自带的 tint 一并抹掉，
                // 白色填充的图标就变成白板 —— 「全部」那一项曾经就是这么白的。
                boolean keepsOwnColor = item.iconId == R.drawable.ic_box64
                        || item.iconId == R.drawable.ic_winehq
                        || item.iconId == R.drawable.ic_mesa
                        || item.iconId == R.drawable.ic_fex;
                if (!keepsOwnColor) {
                    binding.imageIcon.setImageTintList(ColorStateList.valueOf(
                            ThemeUtils.getColorFromAttr(parent.getContext(),
                                    com.google.android.material.R.attr.colorOnSurfaceVariant)));
                } else {
                    binding.imageIcon.setImageTintList(null);
                }
            }
            return convertView;
        }

        protected record Item(int iconId, int titleId, Filter filter, String description) {

            @NonNull
            @Override
            public String toString() {
                return description;
            }
        }
    }
}
