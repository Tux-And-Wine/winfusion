package com.winfusion.fragment;

import android.content.Context;
import android.net.Uri;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.dialog.InfiniteProgressDialogFragment;
import com.winfusion.dialog.InfiniteProgressDialogFragmentArgs;
import com.winfusion.feature.manager.CursorThemeInstaller;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.SettingsFragment;
import com.winfusion.feature.setting.provider.GlobalSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.LifecycleUi;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全局「通用设置」页。
 * <p>
 * 总设置（与容器无关、对所有容器生效），入口在设置主页的卡片里，配置落在
 * {@link GlobalSettingsConfig}（settings.json）。
 * </p>
 */
public class GlobalSettingsFragment extends SettingsFragment {

    /** 导入光标主题的进度对话框 tag，与调试页的导入同一套写法。 */
    private static final String IMPORT_CURSOR_THEME_DIALOG_TAG =
            "GlobalSettingsFragment.importCursorTheme";

    /** 「导入光标主题」的文件选择器，结果回到 {@link #onCursorThemePicked}。 */
    private final ActivityResultLauncher<String[]> cursorThemePicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(),
                    this::onCursorThemePicked);

    private SettingsProvider provider;

    @NonNull
    @Override
    protected SettingsProvider getProvider() {
        if (provider == null)
            provider = new GlobalSettingsProvider(this::pickCursorTheme);
        return provider;
    }

    @NonNull
    @Override
    protected String getUUID() {
        return "";
    }

    @NonNull
    @Override
    protected LaunchMode getMode() {
        return LaunchMode.Standalone;
    }

    @Override
    protected boolean isSaveOnDetached() {
        return false;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        // 总设置不挂在任何容器上：基类 onDetach 的 Standalone 分支没有可保存的 config，
        // 所以这里自己存（与 DebugSettingsFragment 同一个做法，改完就落盘）。
        GlobalSettingsConfig.getInstance().save();
    }

    /**
     * 选一个光标主题包。
     * <p>
     * 不按 MIME 过滤：主题站上的包在不同文件管理器里可能被报成
     * {@code application/zip}、{@code application/octet-stream}，甚至报不出类型，
     * 按 MIME 过滤会把正常文件挡在门外；选完按内容判（有没有 cursors 目录）。
     * </p>
     */
    private void pickCursorTheme() {
        cursorThemePicker.launch(new String[]{"*/*"});
    }

    /** 选中包之后先确认再解压：同名主题会被整个覆盖，不能一步走完。 */
    private void onCursorThemePicked(@Nullable Uri uri) {
        if (uri == null || !isAdded())
            return;

        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty())
            name = uri.toString();

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.import_cursor_theme)
                .setMessage(getString(R.string.import_cursor_theme_confirm_message, name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> startCursorThemeImport(uri))
                .show();
    }

    /**
     * 后台解压到 rootfs 的 {@code /usr/share/icons}，成功后把主题名写进全局设置。
     * <p>
     * 写设置这一步才是「生效」的关键：下一次启动容器时 Launcher 会把它转交给合成器
     * （{@code XCURSOR_THEME}），合成器再按这个名字去 rootfs 的图标目录里找。
     * 已经开着的容器不会自己换，所以结果里要提示重开一次。
     * </p>
     */
    private void startCursorThemeImport(@NonNull Uri uri) {
        FragmentActivity activity = requireActivity();
        if (activity.getSupportFragmentManager()
                .findFragmentByTag(IMPORT_CURSOR_THEME_DIALOG_TAG) != null)
            return;

        InfiniteProgressDialogFragment progressDialog = new InfiniteProgressDialogFragment();
        progressDialog.setArguments(new InfiniteProgressDialogFragmentArgs
                .Builder(R.string.import_cursor_theme_progress)
                .build().toBundle());
        progressDialog.show(activity.getSupportFragmentManager(),
                IMPORT_CURSOR_THEME_DIALOG_TAG);

        Context appContext = requireContext().getApplicationContext();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            String result;
            boolean ok = false;
            try {
                CursorThemeInstaller.Result installed =
                        CursorThemeInstaller.install(appContext, uri);
                GlobalSettingsConfig.getInstance().setCursorTheme(installed.themeName);
                result = appContext.getString(R.string.import_cursor_theme_done,
                        installed.themeName, installed.entries);
                ok = true;
            } catch (Exception e) {
                String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                result = appContext.getString(R.string.import_cursor_theme_failed, reason);
            } finally {
                executor.shutdown();
            }

            String message = result;
            boolean success = ok;
            LifecycleUi.post(activity, () -> {
                DialogFragment showing = (DialogFragment) activity.getSupportFragmentManager()
                        .findFragmentByTag(IMPORT_CURSOR_THEME_DIALOG_TAG);
                if (showing != null)
                    showing.dismissAllowingStateLoss();
                if (!isAdded())
                    return;

                if (success) {
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.import_cursor_theme)
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else {
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                }
            });
        });
    }
}
