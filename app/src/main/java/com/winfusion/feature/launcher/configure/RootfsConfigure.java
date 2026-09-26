package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Rootfs;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

public class RootfsConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        installRootfsIfNeeded(context);
        setupEnv(profile);
        createUserHomeSymlink(profile);
    }

    @Override
    public int stageResId() {
        return R.string.rootfs;
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (!RootfsInstaller.needsInstall(context))
            return 0;
        try {
            return RootfsInstaller.getArchiveSize(context);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    private void installRootfsIfNeeded(@NonNull Context context) throws LauncherException {
        if (!RootfsInstaller.needsInstall(context))
            return;
        try {
            RootfsInstaller.install(context, getProgressCallback());
        } catch (IOException | CompressorException e) {
            throw new LauncherException(e);
        }
    }

    private void setupEnv(@NonNull Profile profile) {
        Map<String, String> env = profile.getEnv();
        Rootfs rootfs = profile.getRootfs();

        env.put("HOME", profile.getContainer().getUserHomeDir().toString());
        env.put("USER", Constants.USER_NAME);
        env.put("LOGNAME", Constants.USER_NAME);
        env.put("USERNAME", Constants.USER_NAME);
        env.put("LD_LIBRARY_PATH", rootfs.getRootfsDir().resolve("usr/lib").toString()
                + ":/system/" + getSystemLibDir()
                + ":/vendor/" + getSystemLibDir());
        env.put("XDG_RUNTIME_DIR", rootfs.getTmpDir().toString());
        // 隐藏变量：不写进容器环境变量列表（EnvVarsActivity 只编辑 ContainerEnvVarsList），
        // 由这里在容器启动前无条件注入，供容器内的程序识别自己跑在哪个桌面上。
        // startShell() 在整条 Configure 链之后才应用那份列表，所以用户自设同名项仍可覆盖它。
        env.put("XDG_CURRENT_DESKTOP", "tuxdesktop");
        // GStreamer：HOME 已在上面给出，插件注册表缓存据此写到 $HOME/.cache/gstreamer-1.0；
        // 插件目录显式指向 rootfs——编译期默认路径也在该处，显式声明以便 prefix 变化后仍可用。
        // Wine（winegstreamer）与手工执行的 gst-inspect/gst-play 共用这套路径。
        env.put("GST_PLUGIN_SYSTEM_PATH_1_0",
                rootfs.getRootfsDir().resolve("usr/lib/gstreamer-1.0").toString());
        // for fontconfig
        env.put("FONTCONFIG_PATH", rootfs.getRootfsDir().resolve("usr/etc/fonts").toString());
        env.put("FONTCONFIG_FILE", rootfs.getRootfsDir().resolve("usr/etc/fonts/fonts.conf").toString());
        env.put("FONTCONFIG_CACHE", rootfs.getRootfsDir().resolve("usr/var/cache/fontconfig").toString());

        String locale = resolveWineLocale(profile.getSettingWrapper().getContainerInfoRegion());
        env.put("LANG", locale);
        env.put("LC_ALL", locale);
        env.put("LANGUAGE", locale);
    }

    private void createUserHomeSymlink(@NonNull Profile profile) throws LauncherException {
        try {
            profile.getRootfs().createUserHomeSymlink(profile.getContainer().getHomeDir());
        } catch (IOException e) {
            throw new LauncherException("Failed to create user home symlink.", e);
        }
    }

    private static String resolveWineLocale(@NonNull String region) {
        if (region != null && !region.isEmpty() &&
                region.matches("[a-zA-Z]{2,3}_[a-zA-Z]{2}"))
            return region + ".UTF-8";
        return resolveWineLocale();
    }

    private static String resolveWineLocale() {
        Locale locale = Locale.getDefault();
        String language = locale.getLanguage();
        String country = locale.getCountry();
        String name;
        if ("zh".equals(language) && !"TW".equals(country) && !"HK".equals(country))
            name = "zh_CN";
        else if ("en".equals(language) || language.isEmpty())
            name = "en_US";
        else if (country.isEmpty())
            name = language;
        else
            name = language + "_" + country;
        return name + ".UTF-8";
    }

    @NonNull
    private static String getSystemLibDir() {
        String abi = Build.SUPPORTED_ABIS[0];
        return abi.contains("64") ? "lib64" : "lib";
    }
}
