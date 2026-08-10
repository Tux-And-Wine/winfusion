package com.winfusion.feature.manager;

import static com.winfusion.feature.manager.Constants.BuiltinSoundfont;
import static com.winfusion.feature.manager.Constants.BuiltinSoundfontAsset;
import static com.winfusion.feature.manager.Constants.BuiltinVersion;
import static com.winfusion.feature.manager.Constants.BuiltinWfpPackages;
import static com.winfusion.feature.manager.Constants.Cache;
import static com.winfusion.feature.manager.Constants.Contents;
import static com.winfusion.feature.manager.Constants.Soundfont;
import static com.winfusion.feature.manager.Constants.Wfp;
import static com.winfusion.feature.manager.Constants.WfpProfile;
import static com.winfusion.feature.manager.Constants.contentDirs;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.application.WinfusionApplication;
import com.winfusion.core.compression.ArchiveType;
import com.winfusion.core.compression.ArchiveTypeDetector;
import com.winfusion.core.compression.CompressCallback;
import com.winfusion.core.compression.TarCompressor;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.soundfont.SoundFontInfo;
import com.winfusion.core.soundfont.SoundFontParser;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpParser;
import com.winfusion.feature.content.model.BaseContentModel;
import com.winfusion.feature.content.model.SoundfontModel;
import com.winfusion.feature.content.model.WfpModel;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.UriUtils;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class ContentManager {

    private static final String TAG = "ContentsManager";
    private static ContentManager instance;

    private final Path contentsPath;

    private ContentManager() {
        contentsPath = Paths.get(WinfusionApplication.getInstance().getFilesDir().getAbsolutePath(), Contents);
    }

    @NonNull
    public static ContentManager getInstance() {
        if (instance == null)
            instance = new ContentManager();

        return instance;
    }

    @NonNull
    public List<BaseContentModel> generateModels() {
        createContentDirs();
        installBuiltinSoundfont();
        ArrayList<BaseContentModel> models = new ArrayList<>();
        generateSoundfontModels(models);
        generateWfpModels(models);
        return models;
    }

    @Nullable
    public SoundfontInstaller installSoundfont(@NonNull Uri source) {
        try (InputStream stream = WinfusionApplication.getInstance().getContentResolver().openInputStream(source)) {
            SoundFontParser parser = new SoundFontParser();
            if (stream == null)
                return null;

            parser.load(stream);

            SoundFontInfo info = parser.getInfo();
            if (info == null)
                return null;

            String fileName = UriUtils.getFileNameFromUri(WinfusionApplication.getInstance(), source);
            Path path = contentsPath.resolve(Soundfont).resolve(fileName);

            return new SoundfontInstaller(info, source, path);
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            return null;
        }
    }

    public void uninstallSoundfont(@NonNull String fileName) {
        try {
            Files.delete(contentsPath.resolve(Soundfont).resolve(fileName));
        } catch (IOException e) {
            Log.d(TAG, "Failed to uninstall soundfont: " + e.getMessage());
        }
    }

    @NonNull
    public WfpInstaller installWfp(@NonNull Uri source) throws IOException, CompressorException,
            WfpParser.BadWfpFormatException, WfpAlreadyExistsException {

        com.winfusion.core.wfp.Wfp wfp;
        ArchiveType type = ArchiveTypeDetector.detect(WinfusionApplication.getInstance(), source);
        if (type == null)
            throw new CompressorException("Unknown archive type.");

        try (InputStream inputStream = TarCompressor.extractFile(type, source, Paths.get(WfpProfile),
                WinfusionApplication.getInstance())) {

            wfp = WfpParser.parse(inputStream);
        }

        if (!checkWfpUnique(wfp))
            throw new WfpAlreadyExistsException(wfp);

        Path cachePath = contentsPath.resolve(Cache).resolve(UUID.randomUUID().toString());
        Files.createDirectories(cachePath);
        wfp.setWfpHome(cachePath.toAbsolutePath().toString());

        TarCompressor.extract(type, source, cachePath, null, WinfusionApplication.getInstance());

        return new WfpInstaller(wfp, contentsPath);
    }

    public void installBuiltinWfp(@NonNull String path, @NonNull Context context,
                                  @Nullable CompressCallback callback) throws IOException,
            CompressorException, WfpParser.BadWfpFormatException {
        installBuiltinWfp(path, "1", context, callback);
    }

    private void installBuiltinWfp(@NonNull String path, @NonNull String version,
                                   @NonNull Context context, @Nullable CompressCallback callback)
            throws IOException, CompressorException, WfpParser.BadWfpFormatException {

        ArchiveType type;
        try (InputStream inputStream = context.getAssets().open(path)) {
            type = ArchiveTypeDetector.detect(inputStream);
            if (type == null)
                throw new CompressorException("Unknown archive type.");
        }

        Path cachePath = contentsPath.resolve(Cache).resolve(UUID.randomUUID().toString());
        Files.createDirectories(cachePath);
        try {
            try (InputStream inputStream = context.getAssets().open(path)) {
                TarCompressor.extract(type, inputStream, cachePath,
                        FileUtils.getAssetFileSize(context, path), callback);
            }

            com.winfusion.core.wfp.Wfp wfp = WfpParser.parse(cachePath.resolve(WfpProfile));
            Files.write(cachePath.resolve(BuiltinVersion), version.getBytes(StandardCharsets.UTF_8));
            Path wfpHome = getWfpHomeById(wfp.toIdentifier());
            Path backupPath = contentsPath.resolve(Cache).resolve(
                    wfpHome.getFileName() + ".backup-" + UUID.randomUUID());
            Files.createDirectories(wfpHome.getParent());
            boolean backedUp = false;
            try {
                if (Files.exists(wfpHome)) {
                    Files.move(wfpHome, backupPath, StandardCopyOption.ATOMIC_MOVE);
                    backedUp = true;
                }
                Files.move(cachePath, wfpHome, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                if (backedUp && !Files.exists(wfpHome))
                    Files.move(backupPath, wfpHome, StandardCopyOption.ATOMIC_MOVE);
                throw e;
            }
            if (backedUp) {
                try {
                    FileUtils.deleteDirectories(backupPath);
                } catch (IOException e) {
                    Log.w(TAG, "Failed to remove WFP backup: " + backupPath, e);
                }
            }
        } finally {
            if (Files.exists(cachePath))
                FileUtils.deleteDirectories(cachePath);
        }
    }

    public void uninstallWfp(@NonNull String wfpIdentifier) throws IOException {
        Path wfpHome = getWfpHomeById(wfpIdentifier);
        if (Files.isDirectory(wfpHome))
            FileUtils.deleteDirectories(wfpHome);
    }

    public void installAllBuiltinPackages() {
        installAllBuiltinPackages(null);
    }

    public void installAllBuiltinPackages(@Nullable CompressCallback callback) {
        synchronized (this) {
            long completed = 0;
            for (String packageName : BuiltinWfpPackages) {
                String version = builtinVersion(packageName);
                if (isBuiltinPackageInstalled(packageName, version))
                    continue;
                long size;
                try {
                    size = FileUtils.getAssetFileSize(WinfusionApplication.getInstance(), packageName);
                } catch (IOException e) {
                    Log.e(TAG, "Failed to read builtin package size: " + packageName, e);
                    continue;
                }
                long base = completed;
                try {
                    installBuiltinWfp(packageName, version, WinfusionApplication.getInstance(),
                            callback == null ? null : (source, dest, totalSize, currentRead) ->
                                    callback.onProgress(source, dest, base + size,
                                            base + Math.min(currentRead, size)));
                } catch (IOException | CompressorException | WfpParser.BadWfpFormatException e) {
                    Log.e(TAG, "Failed to install builtin package: " + packageName, e);
                }
                completed += size;
            }
        }
    }

    public long getPendingBuiltinWfpSize(@NonNull Context context) {
        long total = 0;
        synchronized (this) {
            for (String packageName : BuiltinWfpPackages) {
                String version = builtinVersion(packageName);
                if (isBuiltinPackageInstalled(packageName, version))
                    continue;
                try {
                    total += FileUtils.getAssetFileSize(context, packageName);
                } catch (IOException e) {
                    Log.e(TAG, "Failed to read builtin package size: " + packageName, e);
                }
            }
        }
        return total;
    }

    private boolean isBuiltinPackageInstalled(@NonNull String packageName,
                                              @NonNull String version) {
        Path wfpHome = getWfpHomeById(identifierOf(packageName));
        if (!Files.isRegularFile(wfpHome.resolve(WfpProfile)))
            return false;
        if (version.equals("1"))
            return true;
        try {
            return version.equals(new String(Files.readAllBytes(wfpHome.resolve(BuiltinVersion)),
                    StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    @NonNull
    private static String builtinVersion(@NonNull String packageName) {
        if (packageName.endsWith("wine-10.5_x86_64.wfp"))
            return "10";
        return packageName.endsWith("mesa-26.2.0.wfp") ? "3" : "1";
    }

    private static String identifierOf(@NonNull String packageName) {
        String fileName = packageName.substring(packageName.lastIndexOf('/') + 1);
        return fileName.substring(0, fileName.length() - ".wfp".length());
    }

    public boolean checkWfpUnique(@NonNull Wfp wfp) {
        return !Files.isRegularFile(getWfpHomeById(wfp.toIdentifier()).resolve(WfpProfile));
    }

    public void clearInstallCache() {
        try {
            Path path = contentsPath.resolve(Cache);
            FileUtils.deleteDirectories(path);
            Files.createDirectories(path);
        } catch (IOException e) {
            Log.d(TAG, "Failed to clear install cache: " + e.getMessage());
        }
    }

    @NonNull
    private Path getWfpDir() {
        return contentsPath.resolve(Wfp);
    }

    @NonNull
    private Path getWfpHomeById(@NonNull String id) {
        return getWfpDir().resolve(id);
    }

    private void createContentDirs() {
        for (String dir : contentDirs) {
            Path path = contentsPath.resolve(dir);
            if (!Files.isDirectory(path)) {
                try {
                    if (Files.exists(path))
                        Files.delete(path);
                    Files.createDirectories(path);
                } catch (IOException e) {
                    Log.d(TAG, "Failed to create content dirs.", e);
                }
            }
        }
    }

    private void installBuiltinSoundfont() {
        Path target = contentsPath.resolve(Soundfont).resolve(BuiltinSoundfont);
        if (Files.isRegularFile(target))
            return;

        Path temporary = target.resolveSibling(BuiltinSoundfont + ".tmp");
        try {
            Files.deleteIfExists(temporary);
            FileUtils.copyFileFromAssets(WinfusionApplication.getInstance(),
                    BuiltinSoundfontAsset, temporary);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
            }
            Log.e(TAG, "Failed to install builtin SoundFont.", e);
        }
    }

    private void generateSoundfontModels(@NonNull List<BaseContentModel> list) {
        Path soundfontDir = contentsPath.resolve(Soundfont);

        try (DirectoryStream<Path> paths = Files.newDirectoryStream(soundfontDir)) {
            for (Path path : paths) {
                if (!Files.isRegularFile(path) || (!path.getFileName().toString().endsWith(".sf3") &&
                        !path.getFileName().toString().endsWith(".sf2")))
                    continue;

                SoundfontModel soundfontModel = buildSoundfontModelFromFile(path);
                if (soundfontModel == null)
                    continue;

                list.add(soundfontModel);
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read soundfont dir.");
        }
    }

    @Nullable
    private SoundfontModel buildSoundfontModelFromFile(@NonNull Path filePath) {
        SoundFontParser parser = new SoundFontParser();

        try (FileInputStream stream = new FileInputStream(filePath.toFile())) {
            parser.load(stream);
        } catch (IOException | SoundFontParser.SoundFont2ParserException e) {
            return null;
        }

        SoundFontInfo info = parser.getInfo();
        if (info == null)
            return null;

        String fileName = filePath.getFileName().toString();
        SoundfontModel model = new SoundfontModel(fileName, info);
        model.setTitle(fileName);
        model.setBuiltin(fileName.equals(BuiltinSoundfont));

        return model;
    }

    private void generateWfpModels(@NonNull List<BaseContentModel> list) {
        Path wfpDir = getWfpDir();

        try (DirectoryStream<Path> paths = Files.newDirectoryStream(wfpDir)) {
            for (Path path : paths) {
                if (!Files.isDirectory(path))
                    continue;

                Path profile = path.resolve(WfpProfile);
                if (!Files.isRegularFile(profile))
                    continue;

                BaseContentModel model = generateWfpModelFromFile(profile);
                if (model == null)
                    continue;

                list.add(model);
            }
        } catch (IOException e) {
            Log.d(TAG, "Failed to read wfp dir.");
        }
    }

    @Nullable
    private BaseContentModel generateWfpModelFromFile(@NonNull Path profile) {
        com.winfusion.core.wfp.Wfp wfp;

        try {
            wfp = WfpParser.parse(profile);
        } catch (IOException | WfpParser.BadWfpFormatException e) {
            Log.d(TAG, "Failed to load wfp profile: " + e.getMessage());
            return null;
        }

        WfpModel model = new WfpModel(wfp);
        model.setTitle(wfp.getName());

        return model;
    }

    public static class SoundfontInstaller implements Installable {

        private final SoundFontInfo info;
        private final Uri source;
        private final Path path;

        public SoundfontInstaller(@NonNull SoundFontInfo info, @NonNull Uri source, @NonNull Path path) {
            this.info = info;
            this.source = source;
            this.path = path;
        }

        @Override
        public void install() throws InstallFailedException {
            try {
                UriUtils.copyFileFromUri(WinfusionApplication.getInstance(), source, path);
            } catch (IOException e) {
                throw new InstallFailedException(e);
            }
        }

        @NonNull
        public SoundFontInfo getInfo() {
            return info;
        }
    }

    public static class WfpInstaller implements Installable {

        private final com.winfusion.core.wfp.Wfp wfp;
        private final Path contentsPath;

        public WfpInstaller(@NonNull Wfp wfp, @NonNull Path contentsPath) {
            this.wfp = wfp;
            this.contentsPath = contentsPath;
        }

        @Override
        public void install() throws InstallFailedException {
            try {
                Path target = contentsPath.resolve(Wfp).resolve(wfp.toIdentifier());
                Files.move(Paths.get(wfp.getWfpHome()), target);
            } catch (IOException e) {
                throw new InstallFailedException(e);
            }
        }

        @NonNull
        public Wfp getWfp() {
            return wfp;
        }
    }

    public static class WfpAlreadyExistsException extends Exception {

        public WfpAlreadyExistsException(@NonNull Wfp wfp) {
            super("Wfp already exists: " + wfp.toIdentifier());
        }
    }
}
