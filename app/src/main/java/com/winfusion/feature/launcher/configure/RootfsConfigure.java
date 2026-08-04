package com.winfusion.feature.launcher.configure;

import static android.content.Context.MODE_PRIVATE;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public class RootfsConfigure extends Configure {

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        installRootfsIfNeeded(profile, context);
        setupEnv(profile);
    }

    @Override
    public int stageResId() {
        return R.string.rootfs;
    }

    @Override
    public long getArchiveSize(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {
        if (!needsInstall(profile, context))
            return 0;
        try {
            return FileUtils.getAssetFileSize(context, Constants.ROOTFS_PACKAGE_NAME);
        } catch (IOException e) {
            throw new LauncherException(e);
        }
    }

    private boolean needsInstall(@NonNull Profile profile, @NonNull Context context) {
        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        Path rootfsDir = profile.getRootfs().getRootfsDir();
        return !Objects.equals(sp.getString(Constants.KEY_BUILTIN_ROOTFS_VERSION, null),
                Constants.BUILTIN_ROOTFS_VERSION) ||
                !Files.isRegularFile(rootfsDir.resolve("usr/lib/libvulkan.so"));
    }

    private void installRootfsIfNeeded(@NonNull Profile profile, @NonNull Context context)
            throws LauncherException {

        SharedPreferences sp = context.getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
        Rootfs rootfs = profile.getRootfs();
        if (needsInstall(profile, context)) {
            sp.edit().remove(Constants.KEY_BUILTIN_ROOTFS_VERSION).commit();
            try (InputStream inStream = context.getAssets().open(Constants.ROOTFS_PACKAGE_NAME)) {
                if (Files.isDirectory(rootfs.getRootfsDir()))
                    FileUtils.deleteDirectories(rootfs.getRootfsDir());
                TarCompressor.extract(ArchiveType.TAR_XZ, inStream, profile.getFilesDir(),
                        FileUtils.getAssetFileSize(context, Constants.ROOTFS_PACKAGE_NAME),
                        getProgressCallback());
            } catch (Exception e) {
                throw new LauncherException(e);
            }

            SharedPreferences.Editor editor = sp.edit();
            editor.putString(Constants.KEY_BUILTIN_ROOTFS_VERSION, Constants.BUILTIN_ROOTFS_VERSION);
            editor.apply();
        }
    }

    private void setupEnv(@NonNull Profile profile) {
        Map<String, String> env = profile.getEnv();
        Rootfs rootfs = profile.getRootfs();

        env.put("HOME", profile.getContainer().getUserHomeDir().toString());
        env.put("USER", Constants.USER_NAME);
        env.put("LD_LIBRARY_PATH", rootfs.getRootfsDir().resolve("usr/lib").toString());
        // for fontconfig
        env.put("FONTCONFIG_PATH", rootfs.getRootfsDir().resolve("usr/etc/fonts").toString());
        env.put("FONTCONFIG_FILE", rootfs.getRootfsDir().resolve("usr/etc/fonts/fonts.conf").toString());
        env.put("FONTCONFIG_CACHE", rootfs.getRootfsDir().resolve("usr/var/cache/fontconfig").toString());

        String locale = resolveWineLocale(profile.getSettingWrapper().getContainerInfoRegion());
        env.put("LANG", locale);
        env.put("LC_ALL", locale);
        env.put("LANGUAGE", locale);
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
}
