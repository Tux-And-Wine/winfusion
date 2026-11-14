package com.winfusion.fragment;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.winfusion.R;
import com.winfusion.adapter.AboutRowAdapter;
import com.winfusion.databinding.FragmentAboutBinding;
import com.winfusion.dialog.AcknowledgementsDialogFragment;
import com.winfusion.dialog.LicenseDialogFragment;
import com.winfusion.utils.CardGroupDecoration;
import com.winfusion.utils.SystemUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 关于界面。
 *
 * <p>所有列表行都由同一个 {@link AboutRowAdapter} 驱动，行布局只有一份
 * （{@code item_about_row.xml}）。以前这里用 XML 把同一段 30 行的卡片结构手抄了 13 遍，
 * 改一次间距要同步 13 处，漏一处就错位；现在只维护一份。</p>
 *
 * <p>分组圆角（首行上圆角、末行下圆角、中间接近方角）由 {@link CardGroupDecoration}
 * 在运行时按分组位置计算，与参考项目 M3PreferenceGroupDecoration 的做法一致。</p>
 */
public class AboutFragment extends Fragment {

    private static final String GITHUB_ORGANIZATION = "https://github.com/Tux-And-Wine";
    private static final String GITHUB_ISSUES = GITHUB_ORGANIZATION + "/winfusion/issues";

    private FragmentAboutBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentAboutBinding.inflate(inflater, container, false);
        setupAppbar();
        setupDetails();
        setupContributors();
        setupCommunity();
        setupActions();
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private void setupAppbar() {
        binding.layoutAppbar.textTitle.setText(R.string.about);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v ->
                NavHostFragment.findNavController(this).popBackStack());
    }

    // ---------------------------------------------------------------- 详情

    private void setupDetails() {
        Context context = requireContext();
        PackageManager packageManager = context.getPackageManager();

        String versionName;
        try {
            PackageInfo info = packageManager.getPackageInfo(context.getPackageName(), 0);
            versionName = info.versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            versionName = context.getString(R.string.about_unknown);
        }
        final String finalVersionName = versionName;

        final String finalTargetSdk = String.valueOf(context.getApplicationInfo().targetSdkVersion);
        final String finalOsVersion =
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        final String finalBrand = Build.BRAND + " / " + Build.MANUFACTURER;
        final String finalModel = Build.MODEL;
        final String finalArchitecture = String.join(", ", Build.SUPPORTED_ABIS);

        String cpuName = SystemUtils.queryCpuName();
        String gpuName = queryGpuName();
        final String finalCpuName = cpuName == null || cpuName.isEmpty()
                ? context.getString(R.string.about_unknown) : cpuName;
        final String finalGpuName = gpuName == null || gpuName.isEmpty()
                ? context.getString(R.string.about_unknown) : gpuName;

        List<AboutRowAdapter.Row> rows = Arrays.asList(
                detailRow(R.drawable.ic_info, R.string.about_version, finalVersionName),
                detailRow(R.drawable.ic_extension, R.string.about_target_sdk, finalTargetSdk),
                detailRow(R.drawable.ic_android, R.string.about_os, finalOsVersion),
                detailRow(R.drawable.ic_smartphone, R.string.about_brand, finalBrand),
                detailRow(R.drawable.ic_perm_device_information, R.string.about_model, finalModel),
                detailRow(R.drawable.ic_cpu, R.string.about_cpu, finalCpuName),
                detailRow(R.drawable.ic_gpu, R.string.about_gpu, finalGpuName),
                detailRow(R.drawable.ic_architecture, R.string.about_architecture, finalArchitecture),
                new AboutRowAdapter.Row(R.drawable.ic_content_copy,
                        getString(R.string.about_copy_system_info), null, false, 0,
                        () -> copySystemInfo(finalVersionName, finalTargetSdk,
                                finalCpuName, finalGpuName, finalArchitecture))
        );

        bindGroupedList(binding.listDetails, rows);
    }

    /** 详情行：点击复制该行的值。 */
    @NonNull
    private AboutRowAdapter.Row detailRow(int iconRes, int titleRes, @NonNull String value) {
        return new AboutRowAdapter.Row(iconRes, getString(titleRes), value, false, 0,
                () -> copyToClipboard(getString(titleRes), value));
    }

    // ---------------------------------------------------------------- 贡献者 / 社区

    private void setupContributors() {
        String[] names = {"moze30", "longjunyu2", "ewt45", "nostalgia296", "Waim908"};
        List<AboutRowAdapter.Row> rows = new ArrayList<>();
        for (String name : names)
            rows.add(personRow(name, R.string.about_contributor));
        bindGroupedList(binding.listContributors, rows);
    }

    private void setupCommunity() {
        String[] names = {"afeimod", "ewt45", "hostei33", "longjunyu2",
                "moze30", "nostalgia296", "Waim908"};
        List<AboutRowAdapter.Row> rows = new ArrayList<>();
        for (String name : names)
            rows.add(personRow(name, R.string.about_member));
        rows.add(new AboutRowAdapter.Row(R.drawable.ic_star_outlined,
                getString(R.string.about_organization_url), GITHUB_ORGANIZATION, true, 0,
                GITHUB_ORGANIZATION + ".png",
                () -> openUrl(GITHUB_ORGANIZATION)));
        bindGroupedList(binding.listCommunity, rows);
    }

    /**
     * 人员行：标题是用户名，值为角色，左侧显示从 GitHub 拉取的圆形头像，
     * 点击打开其 GitHub 主页。
     */
    @NonNull
    private AboutRowAdapter.Row personRow(@NonNull String name, int roleResId) {
        String url = "https://github.com/" + name;
        String avatarUrl = "https://github.com/" + name + ".png";
        return new AboutRowAdapter.Row(R.drawable.ic_star_outlined, name,
                getString(roleResId), true, 0, avatarUrl, () -> openUrl(url));
    }

    // ---------------------------------------------------------------- 开源相关

    private void setupActions() {
        List<AboutRowAdapter.Row> rows = Arrays.asList(
                new AboutRowAdapter.Row(R.drawable.ic_favorite,
                        getString(R.string.about_acknowledgements),
                        getString(R.string.about_acknowledgements_description), true, 0,
                        () -> new AcknowledgementsDialogFragment()
                                .show(getParentFragmentManager(), null)),
                new AboutRowAdapter.Row(R.drawable.ic_gavel,
                        getString(R.string.about_license),
                        getString(R.string.about_license_description), true, 0,
                        () -> new LicenseDialogFragment()
                                .show(getParentFragmentManager(), null)),
                new AboutRowAdapter.Row(R.drawable.ic_star_filled,
                        getString(R.string.about_github),
                        getString(R.string.about_github_description), true, 0,
                        () -> openUrl(GITHUB_ORGANIZATION)),
                new AboutRowAdapter.Row(R.drawable.ic_build,
                        getString(R.string.about_report_issue),
                        getString(R.string.about_report_issue_description), true, 0,
                        () -> openUrl(GITHUB_ISSUES))
        );
        bindGroupedList(binding.listActions, rows);
    }

    // ---------------------------------------------------------------- 列表装配

    /**
     * 把一个列表接到统一的卡片行上，并挂上分组圆角装饰。
     *
     * <p>每个列表内部自成一个分组，因此分组区间就是 [0, itemCount)。
     * 圆角数值与参考项目一致：外侧 24dp、相邻侧 4dp。</p>
     */
    private void bindGroupedList(@NonNull RecyclerView list,
                                 @NonNull List<AboutRowAdapter.Row> rows) {
        Context context = requireContext();
        float density = getResources().getDisplayMetrics().density;
        float outer = 24f * density;
        float inner = 4f * density;

        AboutRowAdapter adapter = new AboutRowAdapter();
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);

        // 分组区间直接用传入数据的长度，不依赖 adapter.getItemCount()。
        // ListAdapter.submitList() 是异步的（走 DiffUtil 后台线程），
        // 立即或在 post 里读 getItemCount() 都可能还是 0，装饰器就挂不上、
        // 表现为卡片完全没有圆角。
        int count = rows.size();
        if (count > 0) {
            list.addItemDecoration(new CardGroupDecoration(outer, inner,
                    new int[]{0}, new int[]{count}));
        }

        adapter.submitList(rows);
    }

    /**
     * 通过离屏 EGL 上下文查询 GPU 渲染器名称（如 "Adreno (TM) 640"），
     * 查询失败时返回 null。
     */
    @Nullable
    private static String queryGpuName() {
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY)
            return null;
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1))
            return null;
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            int[] configAttribs = {
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1,
                    numConfigs, 0) || numConfigs[0] == 0)
                return null;

            int[] contextAttribs = {
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE
            };
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    contextAttribs, 0);
            if (context == EGL14.EGL_NO_CONTEXT)
                return null;

            int[] surfaceAttribs = {
                    EGL14.EGL_WIDTH, 1,
                    EGL14.EGL_HEIGHT, 1,
                    EGL14.EGL_NONE
            };
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0);
            if (surface == EGL14.EGL_NO_SURFACE)
                return null;

            if (!EGL14.eglMakeCurrent(display, surface, surface, context))
                return null;

            return GLES20.glGetString(GLES20.GL_RENDERER);
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE)
                EGL14.eglDestroySurface(display, surface);
            if (context != EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
        }
    }

    private void copySystemInfo(@NonNull String versionName,
                                @NonNull String targetSdk, @NonNull String cpuName,
                                @NonNull String gpuName, @NonNull String architecture) {
        String info = "App: " + getString(R.string.app_name) + "\n"
                + "Version: " + versionName + "\n"
                + "Target SDK: " + targetSdk + "\n"
                + "Device OS: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT
                + ")\n"
                + "Brand/Manufacturer: " + Build.BRAND + " / " + Build.MANUFACTURER + "\n"
                + "Model: " + Build.MODEL + "\n"
                + "CPU: " + cpuName + "\n"
                + "GPU: " + gpuName + "\n"
                + "CPU ISA Architecture: " + architecture;
        copyToClipboard(getString(R.string.about_copy_system_info), info);
    }

    private void copyToClipboard(@NonNull String label, @NonNull String value) {
        ClipboardManager clipboard =
                (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null)
            return;
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
        Toast.makeText(requireContext(), R.string.about_copied, Toast.LENGTH_SHORT).show();
    }

    private void openUrl(@NonNull String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException ignored) {
        }
    }
}
