package com.winfusion.activity;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.ActivityWineBinding;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.dialog.LaunchProgressDialogFragment;
import com.winfusion.dialog.LogDialogFragment;
import com.winfusion.dialog.TaskManagerDialogFragment;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.core.wayland.WestonInputConnection;
import com.winfusion.feature.launcher.Launcher;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Overlay;
import com.winfusion.feature.manager.OverlayManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.input.overlay.OverlayController;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;

import java.util.Objects;

public class WineActivity extends AppCompatActivity implements LogDialogFragment.WineLogProvider {

    private static final String TAG = "WineActivity";
    private static final String LAUNCH_PROGRESS_DIALOG_TAG = "LaunchProgressDialog";
    private static final String TASK_MANAGER_DIALOG_TAG = "TaskManagerDialog";
    private static final String LOG_DIALOG_TAG = "LogDialog";

    private ActivityWineBinding binding;
    private Launcher launcher;
    private LaunchMode mode;
    private String uuid;
    private String title;
    private String execPath;
    private Container container;
    private Shortcut shortcut;
    private int launchProgress = -1;
    private Overlay editingOverlay;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityWineBinding.inflate(getLayoutInflater());
        WineActivityArgs args = WineActivityArgs.fromBundle(getIntent().getExtras());
        mode = LaunchMode.valueOf(args.getMode());
        uuid = args.getUuid();
        execPath = args.getExecPath();

        setContentView(binding.getRoot());
        UiUtils.setActivityFullscreen(this);
        showLaunchProgressDialog();

        switch (mode) {
            case Container -> container = ContainerManager.getInstance().getContainerByUUID(args.getUuid());
            case Shortcut -> shortcut = ShortcutManager.getInstance().getShortcutByUUID(args.getUuid());
        }
        if (container == null && shortcut == null) {
            showErrorDialog(getString(R.string.invalid_container_or_shortcut));
            return;
        }

        setupTitle();
        setupDrawerLayout();
        setupBackPress();
        setupKeepScreenOn();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (launcher == null)
            startLauncher();
        if (launcher != null)
            launcher.startControllerRouter();
    }

    @Override
    protected void onStop() {
        if (launcher != null)
            launcher.stopControllerRouter();
        super.onStop();
    }

    @Override
    protected void onPause() {
        if (binding != null)
            binding.overlay.resetInputState();
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (launcher != null && launcher.dispatchKeyEvent(event))
            return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(@NonNull MotionEvent event) {
        if (launcher != null && launcher.dispatchGenericMotionEvent(event))
            return true;
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && binding != null)
            binding.overlay.resetInputState();
    }

    @Override
    protected void onDestroy() {
        if (launcher != null) {
            launcher.terminator();
            launcher = null;
        }
        if (binding != null)
            binding.overlay.getController().setFinishEditListener(null);
        super.onDestroy();
        binding = null;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (fragment instanceof DialogFragment dialogFragment)
                dialogFragment.dismissAllowingStateLoss();
        }
    }

    private void setupTitle() {
        if (container != null)
            title = new SettingWrapper(container.getConfig()).getContainerInfoName();
        else if (shortcut != null)
            title = new SettingWrapper(shortcut.getConfig()).getShortcutInfoName();
    }

    /**
     * 按设置决定是否让屏幕常亮。
     * <p>
     * 容器里多数时间是在看画面而不触屏，等系统按熄屏超时把屏幕关掉很反直觉，
     * 所以「屏幕长亮」打开时给窗口加上 {@link WindowManager.LayoutParams#FLAG_KEEP_SCREEN_ON}。
     * 该标志随本 Activity 的窗口存在，退出容器页自动失效，不会影响其它页面。
     * </p>
     */
    private void setupKeepScreenOn() {
        Config config;
        if (container != null)
            config = container.getConfig();
        else if (shortcut != null)
            config = shortcut.getConfig();
        else
            return;

        if (new SettingWrapper(config).getContainerDisplayKeepScreenOn())
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setupDrawerLayout() {
        DrawerLayout drawerLayout = binding.getRoot();
        // Keep the drawer locked closed so edge-swipe cannot open it (avoids fighting
        // the system back gesture). Programmatic open/close still works.
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START);
        drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(@NonNull android.view.View drawerView) {
                // Stay open without re-enabling edge gestures.
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_OPEN,
                        GravityCompat.START);
            }

            @Override
            public void onDrawerClosed(@NonNull android.view.View drawerView) {
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
                        GravityCompat.START);
            }
        });
        binding.drawer.navView.setNavigationItemSelectedListener(item -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            int itemId = item.getItemId();
            if (itemId == R.id.nav_task_manager) {
                showTaskManagerDialog();
            } else if (itemId == R.id.nav_keyboard) {
                binding.textInput.showKeyboard();
            } else if (itemId == R.id.nav_log) {
                showLogDialog();
            } else if (itemId == R.id.nav_control_overlay) {
                showControlOverlayDialog();
            } else if (itemId == R.id.nav_quit) {
                if (launcher != null) {
                    launcher.terminator();
                    launcher = null;
                }
                finish();
            }
            return true;
        });
    }

    private void showControlOverlayDialog() {
        ArrayList<String> items = new ArrayList<>();
        items.add(getString(R.string.create_overlay));
        items.add(getString(R.string.control_overlay_off));

        ArrayList<Overlay> overlays = new ArrayList<>(OverlayManager.getInstance().getOverlays());
        for (Overlay overlay : overlays)
            items.add(overlay.getProfile().getName());

        String[] itemArray = items.toArray(new String[0]);
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.control_overlay)
                        .setItems(itemArray, (dialog, which) -> {
                            if (which == 0) {
                                showCreateOverlayDialog();
                                return;
                            }
                            if (which == 1) {
                                binding.overlay.setVisibility(GONE);
                                return;
                            }
                            showOverlayActionDialog(overlays.get(which - 2));
                        })
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showCreateOverlayDialog() {
        EditTextDialogFragment dialog = new EditTextDialogFragment(result -> {
            Overlay overlay = OverlayManager.getInstance().createOverlay(result);
            enterEditMode(overlay);
        }, null);
        dialog.setArguments(new EditTextDialogFragmentArgs.Builder(R.string.overlay_name,
                getString(R.string.untitled_overlay)).build().toBundle());
        dialog.show(getSupportFragmentManager(), null);
    }

    private void showOverlayActionDialog(@NonNull Overlay overlay) {
        String[] actions = {getString(R.string.load_and_run), getString(R.string.edit),
                getString(R.string.delete)};
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(overlay.getProfile().getName())
                        .setItems(actions, (dialog, which) -> {
                            if (which == 0)
                                loadOverlay(overlay);
                            else if (which == 1)
                                enterEditMode(overlay);
                            else
                                showDeleteOverlayDialog(overlay);
                        })
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showDeleteOverlayDialog(@NonNull Overlay overlay) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.delete)
                        .setMessage(R.string.delete_overlay_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            OverlayManager.getInstance().deleteOverlay(overlay);
                            if (editingOverlay != null
                                    && editingOverlay.getFileName().equals(overlay.getFileName())) {
                                binding.overlay.getController().setFinishEditListener(null);
                                binding.overlay.getController().updateStatus(
                                        WidgetProvider.Status.Control);
                                editingOverlay = null;
                                binding.overlay.setVisibility(GONE);
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void loadOverlay(@NonNull Overlay overlay) {
        binding.overlay.getController().setProfile(overlay.getProfile());
        binding.overlay.getController().updateStatus(WidgetProvider.Status.Control);
        binding.overlay.setVisibility(VISIBLE);
    }

    private void enterEditMode(@NonNull Overlay overlay) {
        OverlayController controller = binding.overlay.getController();
        editingOverlay = overlay;
        controller.setProfile(overlay.getProfile());
        controller.resetWidgetChanged();
        controller.setFinishEditListener(this::finishEditing);
        controller.updateStatus(WidgetProvider.Status.Edit);
        binding.overlay.setVisibility(VISIBLE);
    }

    private void finishEditing() {
        OverlayController controller = binding.overlay.getController();
        if (controller.isWidgetChanged()) {
            new WrappedDialogFragment(
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.save)
                            .setMessage(R.string.save_overlay_warning_description)
                            .setPositiveButton(R.string.save, (dialog, which) -> {
                                if (editingOverlay != null)
                                    OverlayManager.getInstance().saveOverlay(
                                            controller.toProfile(), editingOverlay.getFileName());
                                exitEditMode();
                            })
                            .setNegativeButton(R.string.quit, (dialog, which) -> exitEditMode())
                            .setNeutralButton(android.R.string.cancel, null)
                            .create()
            ).show(getSupportFragmentManager(), null);
        } else {
            exitEditMode();
        }
    }

    private void exitEditMode() {
        OverlayController controller = binding.overlay.getController();
        controller.setFinishEditListener(null);
        if (editingOverlay != null) {
            Overlay latest = OverlayManager.getInstance()
                    .getOverlayByFileName(editingOverlay.getFileName());
            if (latest != null)
                controller.setProfile(latest.getProfile());
        }
        controller.updateStatus(WidgetProvider.Status.Control);
        editingOverlay = null;
    }

    private void showTaskManagerDialog() {
        TaskManagerDialogFragment existing =
                (TaskManagerDialogFragment) getSupportFragmentManager()
                        .findFragmentByTag(TASK_MANAGER_DIALOG_TAG);
        if (existing != null && existing.isAdded()) {
            existing.setDriver(launcher != null ? launcher.getTaskManagerDriver() : null);
            return;
        }
        TaskManagerDialogFragment dialog = new TaskManagerDialogFragment(
                launcher != null ? launcher.getTaskManagerDriver() : null);
        dialog.show(getSupportFragmentManager(), TASK_MANAGER_DIALOG_TAG);
    }

    private void showLogDialog() {
        LogDialogFragment existing =
                (LogDialogFragment) getSupportFragmentManager().findFragmentByTag(LOG_DIALOG_TAG);
        if (existing != null && existing.isAdded())
            return;
        LogDialogFragment dialog = new LogDialogFragment(getWineLog());
        dialog.show(getSupportFragmentManager(), LOG_DIALOG_TAG);
    }

    /**
     * 获取当前容器的日志缓冲器，供日志弹窗绑定。
     * <p>
     * 走 {@link Launcher#getWineLog()}：Launcher 构造时就已经持有实例，
     * 因此容器还在启动阶段（wine 尚未跑起来）打开日志弹窗也能绑到同一个对象，
     * 后续写进去的日志会实时出现在弹窗里。
     * </p>
     *
     * @return 日志缓冲器；launcher 尚未创建时返回 null
     */
    @Nullable
    @Override
    public WineLog getWineLog() {
        return launcher == null ? null : launcher.getWineLog();
    }

    private void setupBackPress() {
        getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (editingOverlay != null) {
                    finishEditing();
                    return;
                }
                DrawerLayout drawerLayout = binding.getRoot();
                if (drawerLayout.isDrawerOpen(GravityCompat.START))
                    drawerLayout.closeDrawer(GravityCompat.START);
                else
                    drawerLayout.openDrawer(GravityCompat.START);
            }
        });
    }

    private void startLauncher() {
        launcher = new Launcher(this, mode, uuid, execPath);
        binding.textInput.setCallback(new WestonInputConnection.Callback() {
            @Override
            public void onTextUpdate(@Nullable byte[] preedit, int cursorBegin,
                                     int cursorEnd, @Nullable byte[] commit) {
                if (launcher != null)
                    launcher.updateText(preedit, cursorBegin, cursorEnd, commit);
            }

            @Override
            public boolean onKeyEvent(@NonNull KeyEvent event) {
                return launcher != null && launcher.dispatchImeKeyEvent(event);
            }
        });
        getLaunchProgressDialog().setTitle(title);
        launcher.launch(new Launcher.Callback() {
            @Override
            public void onStageChanged(boolean finished, int resId) {
                if (finished) {
                    LifecycleUi.post(WineActivity.this,
                            () -> dismissLaunchProgressDialog());
                    return;
                }

                String stage = String.format("%s %s…", getString(R.string.configuring),
                        getString(resId));
                launchProgress = -1;
                LifecycleUi.post(WineActivity.this, () -> {
                    LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
                    if (dialog == null)
                        return;
                    dialog.setStage(stage);
                    // 阶段开始先显示循环动画，等有真实进度数据时再切回百分比
                    dialog.setIndeterminate();
                });
            }

            @Override
            public void onProgressChanged(long currentBytes, long totalBytes) {
                int progress = totalBytes <= 0 ? -1 : (int) Math.min(100,
                        Math.round(currentBytes * 100.0 / totalBytes));
                if (progress == launchProgress)
                    return;
                launchProgress = progress;
                LifecycleUi.post(WineActivity.this, () -> {
                    LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
                    if (dialog == null)
                        return;
                    if (progress < 0)
                        dialog.setIndeterminate();
                    else
                        dialog.setProgress(progress);
                });
            }

            @Override
            public void onLaunchFailed(@Nullable String reason) {
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> {
                    // 启动进度弹窗得先收掉：它只在下一个阶段开始时才会被更新，启动已经失败了，
                    // 屏幕上再没有下一个阶段——它就会永远停在最后那个阶段（「正在配置 音频…」）。
                    dismissLaunchProgressDialog();
                    showErrorDialog(reason == null ? getString(R.string.unknown_error) : reason);
                });
                Log.e(TAG, reason == null ? "" : reason);
            }

            @Override
            public void onRunningFatal(@NonNull String reason) {
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> {
                    dismissLaunchProgressDialog();
                    showErrorDialog(reason);
                });
                Log.e(TAG, reason);
            }

            @Override
            public void onShellOutput(@NonNull String out) {
                // TODO: 实现日志后端
                Log.d(TAG, out);
            }

            @Override
            public void onShellExit(int exitCode) {
                Log.d(TAG, "Shell exit with: " + exitCode);
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> finish());
            }
        }, binding.surface, binding.overlay);
    }

    private void showLaunchProgressDialog() {
        LaunchProgressDialogFragment dialog = new LaunchProgressDialogFragment();
        dialog.show(getSupportFragmentManager(), LAUNCH_PROGRESS_DIALOG_TAG);
    }

    private void showErrorDialog(@NonNull String errorMsg) {
        WrappedDialogFragment fragment = new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.error)
                        .setMessage(errorMsg)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
                        .setCancelable(false)
                        .create()
        );
        // Dialog 上的 setCancelable(false) 管不住返回键：DialogFragment.prepareDialog() 会用**自己**
        // 的 mCancelable（默认 true）回头覆盖 Dialog 上那个值（fragment 1.6.2，DialogFragment.java:939）。
        // 只设 Dialog 的话，返回键会把弹窗取消掉——Activity 既没 finish 也没人接着走，
        // 屏幕上只剩一个卡在最后阶段的进度弹窗。
        fragment.setCancelable(false);
        fragment.show(getSupportFragmentManager(), null);
    }

    @NonNull
    private LaunchProgressDialogFragment getLaunchProgressDialog() {
        return (LaunchProgressDialogFragment) Objects.requireNonNull(getSupportFragmentManager().
                findFragmentByTag(LAUNCH_PROGRESS_DIALOG_TAG));
    }

    @Nullable
    private LaunchProgressDialogFragment findLaunchProgressDialog() {
        return (LaunchProgressDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(LAUNCH_PROGRESS_DIALOG_TAG);
    }

    private void dismissLaunchProgressDialog() {
        LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }
}
