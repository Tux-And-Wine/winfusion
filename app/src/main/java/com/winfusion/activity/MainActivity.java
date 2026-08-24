package com.winfusion.activity;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.Manifest;
import android.os.Bundle;
import android.view.Menu;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.view.animation.PathInterpolator;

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
import androidx.navigation.NavDestination;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.NavigationUI;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.navigation.NavigationBarView;
import com.winfusion.R;
import com.winfusion.databinding.ActivityMainBinding;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.RootfsInstaller;
import com.winfusion.model.EnvironmentInstallViewModel;
import com.winfusion.model.MainActivityViewModel;
import com.winfusion.utils.UiUtils;

public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_STORAGE_PERMISSION = 1;
    private static final String ENVIRONMENT_INSTALL_DIALOG_TAG = "EnvironmentInstallDialog";

    private ActivityMainBinding binding;
    private EnvironmentInstallViewModel environmentViewModel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());

        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);
        setupSystemBarInsets();
        // 先初始化 ViewModel 与观察者，再触发权限/安装流程，
        // 否则重建时 installEnvironmentIfNeeded 会拿到空的 ViewModel
        setupNavController();
        setupShowNavigationControl();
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

    private void setupNavController() {
        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.fragment_container);

        if (navHostFragment == null)
            return;

        NavController navController = navHostFragment.getNavController();
        NavigationUI.setupWithNavController((NavigationBarView) binding.navView,
                navController);

        // 底部导航默认切换无动画，这里接管点击事件：
        // 按 tab 的排列顺序决定平移方向（1→2→3 向左换页，反向向右），
        // 选中状态仍由 setupWithNavController 内部监听同步
        NavigationBarView navigationBarView = (NavigationBarView) binding.navView;
        navigationBarView.setOnItemSelectedListener(item -> {
            int destId = item.getItemId();
            NavDestination current = navController.getCurrentDestination();
            if (current == null || current.getId() == destId)
                return true;

            int curIndex = destinationIndex(current.getId());
            int tgtIndex = destinationIndex(destId);

            // 返回已访问过的低序 tab：直接弹出返回栈到目标页。
            // 纯回退会反放当初压栈时登记的"向右退出"动画，方向确定；
            // 若目标不在栈中（从未访问过）则返回 false，走下方压栈流程
            if (tgtIndex >= 0 && curIndex >= 0 && tgtIndex < curIndex &&
                    navController.popBackStack(destId, false))
                return true;

            boolean forward = tgtIndex > curIndex;
            navController.navigate(destId, null, new NavOptions.Builder()
                    .setLaunchSingleTop(true)
                    .setRestoreState(true)
                    .setPopUpTo(navController.getGraph().getStartDestinationId(),
                            false, true)
                    .setEnterAnim(forward ? R.anim.anim_slide_in
                            : R.anim.anim_slide_in_left)
                    .setExitAnim(forward ? R.anim.anim_slide_out_left
                            : R.anim.anim_slide_out)
                    // 返回栈中 tab 索引恒递增，pop 只会往低序 tab 返回，
                    // 因此 pop 动画固定为"向右"反向样式
                    .setPopEnterAnim(R.anim.anim_slide_in_left)
                    .setPopExitAnim(R.anim.anim_slide_out)
                    .build());
            return true;
        });
    }

    /**
     * 顶层页面在导航栏中的顺序，用于判断切换方向。
     */
    private int destinationIndex(int destinationId) {
        if (destinationId == R.id.nav_containers)
            return 0;
        if (destinationId == R.id.nav_shortcuts)
            return 1;
        if (destinationId == R.id.nav_home_settings)
            return 2;
        return -1;
    }

    private void setupShowNavigationControl() {
        MainActivityViewModel mainActivityViewModel = new ViewModelProvider(this)
                .get(MainActivityViewModel.class);

        // 旋转等场景重建时，直接按 ViewModel 记住的当前状态初始化，
        // 不做动画也不强制显示，避免和 Fragment 设置的目标状态打架造成闪烁。
        binding.navView.setVisibility(
                Boolean.TRUE.equals(mainActivityViewModel.getShowNavigationLiveData().getValue())
                        ? VISIBLE : GONE);

        mainActivityViewModel.getShowNavigationLiveData()
                .observe(this, aBoolean -> showNavigation(aBoolean, true));
    }

    private void showNavigation(boolean visible, boolean animated) {
        int visibility = visible ? VISIBLE : GONE;

        if (visibility == binding.navView.getVisibility())
            return;

        if (!animated) {
            binding.navView.setVisibility(visibility);
            return;
        }

        boolean defaultLayout = getResources().getBoolean(R.bool.default_layout);
        boolean w600dpLayout = getResources().getBoolean(R.bool.w600dp_layout);
        ViewPropertyAnimator animator = binding.navView.animate();
        int duration = getResources().getInteger(android.R.integer.config_shortAnimTime);

        if (visible) {
            binding.navView.setVisibility(visibility);
            animator.setDuration(duration).setInterpolator(new PathInterpolator(0.05f, 0.7f, 0.1f, 1f));

            if (defaultLayout) {
                binding.navView.setTranslationY(binding.navView.getHeight() * 2f);
                animator.translationY(0f);
            } else if (w600dpLayout) {
                if (binding.getRoot().getLayoutDirection() == View.LAYOUT_DIRECTION_LTR)
                    binding.navView.setTranslationX(binding.navView.getWidth() * -2f);
                else
                    binding.navView.setTranslationX(binding.navView.getWidth() * 2f);
                animator.translationX(0f);
            }
        } else {
            animator.setDuration(duration).setInterpolator(new PathInterpolator(0.3f, 0f, 0.8f, 0.15f));

            if (defaultLayout) {
                animator.translationY(binding.navView.getHeight() * 2f);
            } else if (w600dpLayout) {
                if (binding.getRoot().getLayoutDirection() == View.LAYOUT_DIRECTION_LTR)
                    animator.translationX(binding.navView.getWidth() * -2f);
                else
                    animator.translationX(binding.navView.getWidth() * 2f);
            }
        }

        animator
                .withStartAction(() -> setNavViewEnabled(false))
                .withEndAction(() -> {
                    if (!visible)
                        binding.navView.setVisibility(visibility);
                    setNavViewEnabled(true);
                })
                .start();
    }

    private void setNavViewEnabled(boolean enabled) {
        NavigationBarView navigationBarView = (NavigationBarView) binding.navView;
        Menu menu = navigationBarView.getMenu();
        int size = menu.size();

        for (int i = 0; i < size; i++)
            menu.getItem(i).setEnabled(enabled);
    }
}
