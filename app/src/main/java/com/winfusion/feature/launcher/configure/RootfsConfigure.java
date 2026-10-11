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
import java.nio.file.Path;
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
        Path rootfsDir = rootfs.getRootfsDir();
        Path home = profile.getContainer().getUserHomeDir();

        env.put("HOME", home.toString());
        env.put("USER", Constants.USER_NAME);
        env.put("LOGNAME", Constants.USER_NAME);
        env.put("USERNAME", Constants.USER_NAME);
        env.put("LD_LIBRARY_PATH", rootfsDir.resolve("usr/lib").toString()
                + ":/system/" + getSystemLibDir()
                + ":/vendor/" + getSystemLibDir());
        env.put("XDG_RUNTIME_DIR", rootfs.getTmpDir().toString());
        // 隐藏变量：标准 XDG Base Directory 的路径部分。容器里的资源都在 rootfs 下，而规范给的
        // 默认值在 Android 上无一可用：XDG_DATA_DIRS / XDG_CONFIG_DIRS 的默认值
        // （/usr/local/share:/usr/share、/etc/xdg）会指到系统自己的根上，而不是 rootfs；
        // 用户级那几个虽然能经 $HOME 推出来，但字体缓存、回收站、xkb 用户配置这些真正读它们的
        // 地方一律要求"显式给出"，且本项目的 rootfs 里 fonts.conf 自己就写着
        // <dir prefix="xdg">fonts</dir> / <cachedir prefix="xdg">fontconfig</cachedir>。
        // 已知读这组变量的：fontconfig（fccfg.c，四个全读）、libxkbcommon（$XDG_CONFIG_HOME/xkb，
        // context.c）、libpulse（$XDG_CONFIG_HOME/pulse/cookie）、wine 的
        // winemenubuilder / shell32（user-dirs.dirs、回收站）/ appwiz.cpl（插件包缓存）——
        // 后三者是从 Unix 环境整份带进 Windows 环境的（ntdll/unix/env.c get_initial_environment），
        // 所以这里写 Unix 绝对路径即可，它们自己会用 \\??\\unix 前缀去访问。
        env.put("XDG_DATA_HOME", home.resolve(".local/share").toString());
        env.put("XDG_CONFIG_HOME", home.resolve(".config").toString());
        env.put("XDG_CACHE_HOME", home.resolve(".cache").toString());
        env.put("XDG_STATE_HOME", home.resolve(".local/state").toString());
        env.put("XDG_DATA_DIRS", rootfsDir.resolve("usr/local/share").toString()
                + ":" + rootfsDir.resolve("usr/share"));
        // 注：rootfs 当前并没有 usr/etc/xdg（没有系统级 xdg 配置），显式指过去只是
        // 为了不留默认的 /etc/xdg——那会落到 Android 自己的 /etc 上。
        env.put("XDG_CONFIG_DIRS", rootfsDir.resolve("usr/etc/xdg").toString());
        // 隐藏变量：不写进容器环境变量列表（EnvVarsActivity 只编辑 ContainerEnvVarsList），
        // 由这里在容器启动前无条件注入，供容器内的程序识别自己跑在哪个桌面上。
        // startShell() 在整条 Configure 链之后才应用那份列表，所以用户自设同名项仍可覆盖它。
        env.put("XDG_CURRENT_DESKTOP", "tuxdesktop");
        // GStreamer：HOME 已在上面给出，插件注册表缓存据此写到 $HOME/.cache/gstreamer-1.0；
        // 插件目录显式指向 rootfs——编译期默认路径也在该处，显式声明以便 prefix 变化后仍可用。
        // Wine（winegstreamer）与手工执行的 gst-inspect/gst-play 共用这套路径。
        env.put("GST_PLUGIN_SYSTEM_PATH_1_0",
                rootfsDir.resolve("usr/lib/gstreamer-1.0").toString());
        // for fontconfig：fontconfig 只认 FONTCONFIG_PATH / FONTCONFIG_FILE（见 rootfs 内
        // usr/lib/libfontconfig.so 的字符串表：FILE/PATH/SYSROOT/USE_MMAP/NO_CHECK_CACHE_VERSION/
        // WARN_INVALID_ATTRS）。缓存位置不在它的变量表里——fonts.conf 用
        // <cachedir prefix="xdg">fontconfig</cachedir> 从 XDG_CACHE_HOME 推，
        // 所以原先那行 FONTCONFIG_CACHE 是个空操作，已去掉。
        env.put("FONTCONFIG_PATH", rootfsDir.resolve("usr/etc/fonts").toString());
        env.put("FONTCONFIG_FILE", rootfsDir.resolve("usr/etc/fonts/fonts.conf").toString());
        // 隐藏变量：winebrowser 在没有 Windows 浏览器时，要把 http/https/mailto 交给 rootfs 里的
        // usr/bin/open，而 rootfs 并不挂在 /，只能拼绝对路径。给出 rootfs 根目录，
        // 免得把 /data/data/<包名>/files/rootfs 硬编进 wine（包名一变就失配）。
        env.put("WINFUSION_ROOTFS_DIR", rootfsDir.toString());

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
