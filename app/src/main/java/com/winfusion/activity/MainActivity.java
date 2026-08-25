package com.winfusion.activity;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.Manifest;
import android.os.Bundle;
import android.view.Menu;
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
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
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
import com.winfusion.model.EnvironmentInstallViewModel;
import com.winfusion.utils.UiUtils;

public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_STORAGE_PERMISSION = 1;
    private static final String ENVIRONMENT_INSTALL_DIALOG_TAG = "EnvironmentInstallDialog";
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
        progressDialog.show(getSupportFragmentManager(), ENVIRONMENT_INSTALL_DIALOG_TAG);
    }

    @Nullable
    private EnvironmentProgressDialogFragment findEnvironmentProgressDialog() {
        return (EnvironmentProgressDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(ENVIRONMENT_INSTALL_DIALOG_TAG);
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
        // 同时统一管理导航栏显隐：主界面显示，子页面隐藏
        navController.addOnDestinationChangedListener((controller, destination, arguments) -> {
            if (binding == null)
                return;

            binding.navView.animate().cancel();
            binding.navView.setTranslationX(0f);
            binding.navView.setTranslationY(0f);
            setNavViewEnabled(true);

            if (destination.getId() == R.id.nav_placeholder) {
                showTabs();
                binding.navView.setVisibility(VISIBLE);
            } else {
                binding.viewPager.setVisibility(GONE);
                binding.fragmentContainer.setVisibility(VISIBLE);
                binding.navView.setVisibility(GONE);
            }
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
            }
        });

        // 初始化时同步底栏选中态
        int initialTabId = tabIdFromPosition(binding.viewPager.getCurrentItem());
        if (initialTabId >= 0)
            navigationBarView.setSelectedItemId(initialTabId);

        // 返回键处理
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (binding == null)
                    return;

                if (binding.fragmentContainer.getVisibility() == VISIBLE && navController.popBackStack()) {
                    // 子页面内弹栈成功，listener 会在回到 placeholder 时调用 showTabs()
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
                }
            }
        });
    }

    /** 切换到 tab 页面（ViewPager2），隐藏子页面（NavHostFragment） */
    private void showTabs() {
        if (binding == null)
            return;
        binding.viewPager.setVisibility(VISIBLE);
        binding.fragmentContainer.setVisibility(GONE);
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
