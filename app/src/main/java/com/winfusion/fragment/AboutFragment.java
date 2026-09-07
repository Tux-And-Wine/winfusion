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
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;

import com.bumptech.glide.Glide;
import com.winfusion.R;
import com.winfusion.databinding.FragmentAboutBinding;
import com.winfusion.databinding.ItemAboutContributorBinding;
import com.winfusion.dialog.AcknowledgementsDialogFragment;
import com.winfusion.dialog.LicenseDialogFragment;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * 关于界面。
 * <p>
 * 展示应用图标、版本信息（版本 / 目标 SDK / CPU / GPU），
 * 支持点击复制详情或复制完整系统信息，并提供项目成员、鸣谢、
 * 开源协议与问题反馈入口。
 * </p>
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

        int targetSdk = context.getApplicationInfo().targetSdkVersion;
        String osVersion = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        String brand = Build.BRAND + " / " + Build.MANUFACTURER;
        String model = Build.MODEL;
        String architecture = String.join(", ", Build.SUPPORTED_ABIS);
        String cpuName = queryCpuName();
        String gpuName = queryGpuName();
        final String finalTargetSdk = String.valueOf(targetSdk);
        final String finalOsVersion = osVersion;
        final String finalBrand = brand;
        final String finalModel = model;
        final String finalCpuName = cpuName == null || cpuName.isEmpty()
                ? context.getString(R.string.about_unknown) : cpuName;
        final String finalGpuName = gpuName == null || gpuName.isEmpty()
                ? context.getString(R.string.about_unknown) : gpuName;
        final String finalArchitecture = architecture;

        binding.textVersionValue.setText(finalVersionName);
        binding.textTargetSdkValue.setText(finalTargetSdk);
        binding.textOsValue.setText(finalOsVersion);
        binding.textBrandValue.setText(finalBrand);
        binding.textModelValue.setText(finalModel);
        binding.textCpuValue.setText(finalCpuName);
        binding.textGpuValue.setText(finalGpuName);
        binding.textArchitectureValue.setText(finalArchitecture);

        binding.itemVersion.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_version), finalVersionName));
        binding.itemTargetSdk.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_target_sdk), finalTargetSdk));
        binding.itemOs.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_os), finalOsVersion));
        binding.itemBrand.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_brand), finalBrand));
        binding.itemModel.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_model), finalModel));
        binding.itemCpu.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_cpu), finalCpuName));
        binding.itemGpu.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_gpu), finalGpuName));
        binding.itemArchitecture.setOnClickListener(v -> copyToClipboard(
                getString(R.string.about_architecture), finalArchitecture));

        binding.itemCopyInfo.setOnClickListener(v -> copySystemInfo(
                finalVersionName, finalTargetSdk, finalCpuName, finalGpuName, architecture));
    }

    /**
     * 查询设备 CPU 名称，依次尝试 {@code /proc/cpuinfo} 的 Hardware 字段、
     * {@link Build#SOC_MODEL}（API 31+）与 {@link Build#HARDWARE}，失败返回 null。
     */
    @Nullable
    private static String queryCpuName() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Hardware")) {
                    int index = line.indexOf(':');
                    if (index >= 0) {
                        String value = line.substring(index + 1).trim();
                        if (!value.isEmpty())
                            return value;
                    }
                }
            }
        } catch (IOException ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String socManufacturer = Build.SOC_MANUFACTURER;
            String socModel = Build.SOC_MODEL;
            if (socModel != null && !socModel.isEmpty()) {
                return socManufacturer == null || socManufacturer.isEmpty()
                        ? socModel : socManufacturer + " " + socModel;
            }
        }
        if (!Build.HARDWARE.isEmpty())
            return Build.HARDWARE;
        return null;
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

    private void setupContributors() {
        List<Contributor> contributors = Arrays.asList(
                new Contributor("moze30", R.string.about_contributor,
                        "https://github.com/moze30"),
                new Contributor("longjunyu2", R.string.about_contributor,
                        "https://github.com/longjunyu2"),
                new Contributor("ewt45", R.string.about_contributor, "https://github.com/ewt45"),
                new Contributor("nostalgia296", R.string.about_contributor,
                        "https://github.com/nostalgia296"),
                new Contributor("Waim908", R.string.about_contributor,
                        "https://github.com/Waim908")
        );
        addContributors(binding.containerContributors, contributors);
    }

    private void setupCommunity() {
        Glide.with(this)
                .load("https://github.com/Tux-And-Wine.png")
                .circleCrop()
                .into(binding.imageOrganizationAvatar);
        binding.buttonOrganization.setOnClickListener(v -> openUrl(GITHUB_ORGANIZATION));

        List<Contributor> members = Arrays.asList(
                new Contributor("afeimod", R.string.about_member, "https://github.com/afeimod"),
                new Contributor("ewt45", R.string.about_member, "https://github.com/ewt45"),
                new Contributor("hostei33", R.string.about_member, "https://github.com/hostei33"),
                new Contributor("longjunyu2", R.string.about_member,
                        "https://github.com/longjunyu2"),
                new Contributor("moze30", R.string.about_member, "https://github.com/moze30"),
                new Contributor("nostalgia296", R.string.about_member,
                        "https://github.com/nostalgia296"),
                new Contributor("Waim908", R.string.about_member, "https://github.com/Waim908")
        );
        addContributors(binding.containerCommunity, members);
    }

    private void addContributors(@NonNull LinearLayout container,
                                 @NonNull List<Contributor> contributors) {
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        int spacing = (int) (4 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < contributors.size(); i++) {
            Contributor contributor = contributors.get(i);
            ItemAboutContributorBinding item = ItemAboutContributorBinding.inflate(inflater);
            item.textName.setText(contributor.name);
            item.textRole.setText(contributor.roleResId);
            item.getRoot().setOnClickListener(v -> openUrl(contributor.url));
            Glide.with(this)
                    .load("https://github.com/" + contributor.name + ".png")
                    .circleCrop()
                    .placeholder(R.drawable.ic_star_outlined)
                    .error(R.drawable.ic_star_outlined)
                    .into(item.imageAvatar);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                params.topMargin = spacing;
            }
            container.addView(item.getRoot(), params);
        }
    }

    private void setupActions() {
        binding.itemAcknowledgements.setOnClickListener(v ->
                new AcknowledgementsDialogFragment().show(getParentFragmentManager(), null));
        binding.itemLicense.setOnClickListener(v ->
                new LicenseDialogFragment().show(getParentFragmentManager(), null));
        binding.itemGithub.setOnClickListener(v -> openUrl(GITHUB_ORGANIZATION));
        binding.itemReportIssue.setOnClickListener(v -> openUrl(GITHUB_ISSUES));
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
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private static class Contributor {

        final String name;
        @StringRes
        final int roleResId;
        final String url;

        Contributor(@NonNull String name, @StringRes int roleResId, @NonNull String url) {
            this.name = name;
            this.roleResId = roleResId;
            this.url = url;
        }
    }
}
