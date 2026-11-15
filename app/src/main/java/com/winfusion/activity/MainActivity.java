package com.winfusion.activity;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.Manifest;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.fragment.NavHostFragment;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.navigation.NavigationBarView;
import com.winfusion.R;
import com.winfusion.adapter.MainPagerAdapter;
import com.winfusion.databinding.ActivityMainBinding;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.RootfsInstaller;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.fragment.ContainersFragment;
import com.winfusion.model.EnvironmentInstallViewModel;
import com.winfusion.utils.UiUtils;

public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_STORAGE_PERMISSION = 1;
    private static final int TAB_CONTAINERS = 0;
    private static final int TAB_SHORTCUTS = 1;
    private static final int TAB_SETTINGS = 2;

    private ActivityMainBinding binding;
    private EnvironmentInstallViewModel environmentViewModel;
    private NavController navController;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());

        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);
        setupSystemBarInsets();
        setupToolbar();
        setupNavController();
        setupEnvironmentInstall();
        requestStoragePermissionIfNeeded();
    }

    /**
     * 首次启动请求外部存储权限（挂载盘 D:/E: 需要访问 /storage/emulated/0）。
     * 权限授予后立即检查并配置环境（Rootfs + 内置 WFP 包）。
     */
    private void requestStoragePermissionIfNeeded() {
        String[] permissions = {
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
        };
        for (String permission : permissions) {
            if (ContextCompat.checkSelfPermission(this, permission) != PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, permissions, REQUEST_STORAGE_PERMISSION);
                return;
            }
        }
        installEnvironmentIfNeeded();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_STORAGE_PERMISSION)
            return;
        for (int result : grantResults) {
            if (result != PERMISSION_GRANTED)
                return;
        }
        installEnvironmentIfNeeded();
    }

    private void installEnvironmentIfNeeded() {
        boolean needRootfs = RootfsInstaller.needsInstall(this);
        boolean needBuiltin = BuiltinManager.needsInstall(this);
        if (!needRootfs && !needBuiltin)
            return;

        environmentViewModel.startIfNeeded(needRootfs, needBuiltin);
        showEnvironmentProgressDialog();
    }

    /**
     * 环境安装进度对话框与 ViewModel 绑定：
     * 页面旋转重建后按 ViewModel 状态恢复显示，工作线程不再持有 Activity。
     */
    private void setupEnvironmentInstall() {
        environmentViewModel = new ViewModelProvider(this)
                .get(EnvironmentInstallViewModel.class);

        environmentViewModel.getProgressData().observe(this, progress -> {
            EnvironmentProgressDialogFragment dialog = findEnvironmentProgressDialog();
            if (dialog == null)
                return;
            if (progress == null)
                dialog.setIndeterminate();
            else
                dialog.setProgress(progress);
        });

        environmentViewModel.getFinished().observe(this, finished -> {
            if (!Boolean.TRUE.equals(finished))
                return;
            environmentViewModel.consumeFinished();
            dismissEnvironmentProgressDialog();
        });

        environmentViewModel.getErrorData().observe(this, failed -> {
            if (!Boolean.TRUE.equals(failed))
                return;
            environmentViewModel.consumeError();
            showEnvironmentInstallError();
        });
    }

    private void showEnvironmentProgressDialog() {
        if (findEnvironmentProgressDialog() != null)
            return;

        EnvironmentProgressDialogFragment progressDialog = new EnvironmentProgressDialogFragment();
        progressDialog.setTitle(getString(R.string.environment_configuring));
        progressDialog.setIndeterminate();
        progressDialog.show(getSupportFragmentManager(),
                EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG);
    }

    @Nullable
    private EnvironmentProgressDialogFragment findEnvironmentProgressDialog() {
        return (EnvironmentProgressDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG);
    }

    private void dismissEnvironmentProgressDialog() {
        EnvironmentProgressDialogFragment dialog = findEnvironmentProgressDialog();
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }

    private void showEnvironmentInstallError() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.environment_install_failed)
                .setMessage(R.string.unknown_error)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        binding = null;
    }

    /**
     * 让内容避开系统状态栏和导航栏（含横屏时位于左右两侧的导航栏），
     * 从全屏容器返回后系统栏重新出现时也会随 inset 变化自动重新避让。
     */
    /**
     * 主界面顶栏的菜单点击处理。
     *
     * <p>菜单项本身由 {@link #updateToolbarMenu(int)} 按 tab 动态填充，
     * 这里只负责把点击转发给对应的页面。</p>
     */
    private void setupToolbar() {
        binding.mainToolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_view_mode) {
                ContainersFragment fragment = findContainersFragment();
                if (fragment != null) {
                    fragment.toggleLayoutMode();
                    updateToolbarMenu(binding.viewPager.getCurrentItem());
                }
                return true;
            }
            return false;
        });
    }

    private void setupSystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /**
     * 使用 ViewPager2 管理三个顶层 tab，利用其原生滑动动画替代手动计算方向。
     * ViewPager2 的水平翻页天然支持从左往右/从右往左的动画方向，无需额外判断。
     * 底栏点击与 ViewPager2 双向同步，子页面导航通过隐藏的 NavHostFragment 处理。
     */
    private void setupNavController() {
        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.fragment_container);
        if (navHostFragment == null)
            return;

        navController = navHostFragment.getNavController();
        NavigationBarView navigationBarView = (NavigationBarView) binding.navView;

        // ViewPager2 适配器
        MainPagerAdapter pagerAdapter = new MainPagerAdapter(this);
        binding.viewPager.setAdapter(pagerAdapter);
        binding.viewPager.setOffscreenPageLimit(2);
        binding.viewPager.setUserInputEnabled(false);

        // 监听导航目的地变化，自动切换 ViewPager2（tab 页）与 NavHostFragment（子页面）的可见性，
        // 同时统一管理顶栏与导航栏显隐：主界面显示，子页面隐藏。
        //
        // 这里不按事件里的 destination 直接切显隐：连续返回时两个目的地事件几乎同时到达，
        // 后到的那条可能是较早那次弹栈的（properties），而屏幕上已经是 placeholder。
        // 按事件顺序切就会把界面留在「子页面」那一侧——pager 与顶栏都藏起来，NavHost 里
        // 却是空的 PlaceholderFragment，整屏空白。改为延后一帧、统一按 NavController 当前的
        // 目的地重算，事件乱序时也只会落成正确的那一侧。
        navController.addOnDestinationChangedListener((controller, destination, arguments) -> {
            if (binding == null)
                return;
            binding.getRoot().post(this::applyMainUiState);
        });

        // 底栏 → ViewPager2（用户点击底栏时切换页面）
        navigationBarView.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            int position = tabPositionFromId(itemId);
            if (position >= 0 && binding.viewPager.getCurrentItem() != position) {
                binding.viewPager.setCurrentItem(position, true);
                return true;
            }
            return false;
        });

        // ViewPager2 → 底栏（用户滑动或程序切换时同步底栏选中态）
        binding.viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (binding == null)
                    return;
                int tabId = tabIdFromPosition(position);
                if (tabId >= 0 && navigationBarView.getSelectedItemId() != tabId)
                    navigationBarView.setSelectedItemId(tabId);
                updateToolbarTitle(position);
            }
        });

        // 初始化时同步底栏选中态与顶栏标题
        int initialTabId = tabIdFromPosition(binding.viewPager.getCurrentItem());
        if (initialTabId >= 0)
            navigationBarView.setSelectedItemId(initialTabId);
        updateToolbarTitle(binding.viewPager.getCurrentItem());

        // 返回键处理
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (binding == null)
                    return;

                /* 是否在子页面按目的地判断，不看 fragmentContainer 的可见性：显隐是延后
                 * 一帧才重算的，刚进子页面就立刻按返回时可见性还没翻过来，按可见性判断会
                 * 走错分支（把界面切回 tab，而子页面还留在栈里）。 */
                NavDestination current = navController.getCurrentDestination();
                boolean onChildPage = current != null && current.getId() != R.id.nav_placeholder;
                if (onChildPage && navController.popBackStack()) {
                    // 子页面内弹栈成功：目的地事件会按 placeholder / 上一层重算显隐
                    return;
                }

                // 已在 placeholder 或栈空：如果不在第一页则回第一页，否则正常退出
                if (binding.viewPager.getCurrentItem() != TAB_CONTAINERS) {
                    binding.viewPager.setCurrentItem(TAB_CONTAINERS, true);
                    NavigationBarView nbv = (NavigationBarView) binding.navView;
                    nbv.setSelectedItemId(tabIdFromPosition(TAB_CONTAINERS));
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }

                // 栈已经空了（这次返回没能弹栈）却还停在子页面那一侧时，上面这两步
                // 不会产生新的目的地事件，界面就会一直留在"pager 与顶栏都藏着、NavHost
                // 里是空 PlaceholderFragment"的空白状态。这里无条件重算一次兜住它。
                applyMainUiState();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从容器 / 编辑器这类独立 Activity 回来、或进程被回收后恢复界面时，显隐要按
        // 当前目的地重新算一遍，不能依赖"曾经收到过某个目的地事件"。
        applyMainUiState();
    }

    /**
     * 按 NavController 当前的目的地统一设置主界面各部分的显隐。
     *
     * <p>唯一决定因素是"当前是不是 placeholder"：是则显示 ViewPager2（三个 tab）与顶栏，
     * 否则显示 NavHostFragment（子页面）并让位给子页面自己的标题栏。所有入口
     * （目的地变化、返回键兜底、onResume 恢复）都走这一个方法，避免出现半套状态——
     * 例如 pager 藏了、顶栏也藏了，而 NavHost 里只剩一个空的 PlaceholderFragment。</p>
     */
    private void applyMainUiState() {
        if (binding == null || navController == null)
            return;

        NavDestination destination = navController.getCurrentDestination();
        boolean main = destination == null || destination.getId() == R.id.nav_placeholder;

        binding.navView.animate().cancel();
        binding.navView.setTranslationX(0f);
        binding.navView.setTranslationY(0f);
        setNavViewEnabled(true);

        binding.viewPager.setVisibility(main ? VISIBLE : GONE);
        binding.fragmentContainer.setVisibility(main ? GONE : VISIBLE);
        binding.navView.setVisibility(main ? VISIBLE : GONE);
        // 子页面自带标题栏（layout_app_bar），主界面顶栏整体隐藏 —— 不能只把标题置空：
        // 那样菜单项会留在右上角，侵入子页面。
        binding.appBar.setVisibility(main ? VISIBLE : GONE);

        if (!main)
            return;

        updateToolbarTitle(binding.viewPager.getCurrentItem());
    }

    /**
     * 按当前 tab 更新主界面顶栏标题。
     *
     * <p>三个顶层页面分别是容器 / 快捷方式 / 设置，顶栏用 Medium 规格的大标题承载，
     * 与底部导航的选中项保持同步。子页面有自己的标题栏，由
     * {@code layout_app_bar} 负责，此时主顶栏置空让位。</p>
     */
    private void updateToolbarTitle(int position) {
        if (binding == null)
            return;
        int titleRes = switch (position) {
            case TAB_CONTAINERS -> R.string.containers;
            case TAB_SHORTCUTS -> R.string.shortcuts;
            case TAB_SETTINGS -> R.string.settings;
            default -> 0;
        };
        if (titleRes != 0)
            binding.mainToolbar.setTitle(titleRes);

        updateToolbarMenu(position);
    }

    /**
     * 顶栏操作菜单跟随当前 tab 变化。
     *
     * <p>只有「容器」tab 有图标 / 列表两种排布，其余 tab 不显示切换按钮，
     * 所以这里直接重设菜单而不是显隐单项 —— 菜单项在 tab 之间不会残留。</p>
     */
    private void updateToolbarMenu(int position) {
        if (binding == null)
            return;

        if (position != TAB_CONTAINERS) {
            binding.mainToolbar.getMenu().clear();
            return;
        }

        binding.mainToolbar.getMenu().clear();
        binding.mainToolbar.inflateMenu(R.menu.menu_main);
        // 图标反映「点一下会切成什么」：当前是网格就显示列表图标
        boolean listMode = isContainersListView();
        MenuItem item = binding.mainToolbar.getMenu().findItem(R.id.action_view_mode);
        if (item != null) {
            item.setIcon(listMode ? R.drawable.ic_view_grid : R.drawable.ic_view_list);
            item.setTitle(listMode
                    ? R.string.container_view_switch_to_grid
                    : R.string.container_view_switch_to_list);
        }
    }

    /** 容器 tab 当前是否为列表视图；Fragment 尚未创建时按全局设置的默认值判断。 */
    private boolean isContainersListView() {
        ContainersFragment fragment = findContainersFragment();
        if (fragment != null)
            return fragment.isListMode();
        return GlobalSettingsConfig.getInstance().getContainerLayout()
                == SettingOptions.ContainerLayout.List;
    }

    /** 从 ViewPager2 里取当前挂载的 {@link ContainersFragment}。 */
    @Nullable
    private ContainersFragment findContainersFragment() {
        Fragment fragment = getSupportFragmentManager()
                .findFragmentByTag("f" + TAB_CONTAINERS);
        return fragment instanceof ContainersFragment ? (ContainersFragment) fragment : null;
    }

    private int tabPositionFromId(int itemId) {
        if (itemId == R.id.nav_containers) return TAB_CONTAINERS;
        if (itemId == R.id.nav_shortcuts) return TAB_SHORTCUTS;
        if (itemId == R.id.nav_home_settings) return TAB_SETTINGS;
        return -1;
    }

    private int tabIdFromPosition(int position) {
        switch (position) {
            case TAB_CONTAINERS: return R.id.nav_containers;
            case TAB_SHORTCUTS: return R.id.nav_shortcuts;
            case TAB_SETTINGS: return R.id.nav_home_settings;
            default: return -1;
        }
    }

    private void setNavViewEnabled(boolean enabled) {
        NavigationBarView navigationBarView = (NavigationBarView) binding.navView;
        Menu menu = navigationBarView.getMenu();
        int size = menu.size();

        for (int i = 0; i < size; i++)
            menu.getItem(i).setEnabled(enabled);
    }
}
