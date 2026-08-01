package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class Wfp {

    public enum Source {
        external,
        builtin
    }

    public static final int VERSION_1 = 1;
    public static final int VERSION_2 = 2;

    private String wfpHome;
    private WfpType wfpType = WfpType.Unknown;
    private Source source = Source.builtin;
    private int schemaVersion;

    // version 1
    private String name;
    private String author;
    private String comment;
    private String packageCopyright;
    private String packageLicense;
    private String libraryCopyright;
    private String libraryLicense;
    private String details;
    private Map<String, String> property = new TreeMap<>();

    // version 2
    private String versionName;
    private int versionCode;
    private String description;
    private List<WfpFile> files;
    private WfpHints hints;

    @Nullable
    public String getWfpHome() {
        return wfpHome;
    }

    @NonNull
    public WfpType getWfpType() {
        return wfpType;
    }

    @NonNull
    public Source getSource() {
        return source;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    @Nullable
    public String getName() {
        return name;
    }

    @Nullable
    public String getAuthor() {
        return author;
    }

    @Nullable
    public String getComment() {
        return comment;
    }

    @Nullable
    public String getPackageCopyright() {
        return packageCopyright;
    }

    @Nullable
    public String getPackageLicense() {
        return packageLicense;
    }

    @Nullable
    public String getLibraryCopyright() {
        return libraryCopyright;
    }

    @Nullable
    public String getLibraryLicense() {
        return libraryLicense;
    }

    @Nullable
    public String getDetails() {
        return details;
    }

    @NonNull
    public Map<String, String> getProperty() {
        return property;
    }

    @Nullable
    public String getVersionName() {
        return versionName;
    }

    public int getVersionCode() {
        return versionCode;
    }

    @Nullable
    public String getDescription() {
        return description;
    }

    @Nullable
    public List<WfpFile> getFiles() {
        return files;
    }

    @Nullable
    public WfpHints getHints() {
        return hints;
    }

    /**
     * 是否为散布型包（定义了文件映射）。
     *
     * @return 如果有文件映射则返回 true，否则返回 false
     */
    public boolean hasFileMapping() {
        return files != null && !files.isEmpty();
    }

    public void setWfpHome(@Nullable String wfpHome) {
        this.wfpHome = wfpHome;
    }

    public void setWfpType(@NonNull WfpType wfpType) {
        this.wfpType = wfpType;
    }

    public void setSource(@NonNull Source source) {
        this.source = source;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public void setName(@Nullable String name) {
        this.name = name;
    }

    public void setAuthor(@Nullable String author) {
        this.author = author;
    }

    public void setComment(@Nullable String comment) {
        this.comment = comment;
    }

    public void setPackageCopyright(@Nullable String packageCopyright) {
        this.packageCopyright = packageCopyright;
    }

    public void setPackageLicense(@Nullable String packageLicense) {
        this.packageLicense = packageLicense;
    }

    public void setLibraryCopyright(@Nullable String libraryCopyright) {
        this.libraryCopyright = libraryCopyright;
    }

    public void setLibraryLicense(@Nullable String libraryLicense) {
        this.libraryLicense = libraryLicense;
    }

    public void setDetails(@NonNull String details) {
        this.details = details;
    }

    public void setProperty(@NonNull Map<String, String> property) {
        this.property = property;
    }

    public void setVersionName(@Nullable String versionName) {
        this.versionName = versionName;
    }

    public void setVersionCode(int versionCode) {
        this.versionCode = versionCode;
    }

    public void setDescription(@Nullable String description) {
        this.description = description;
    }

    public void setFiles(@Nullable List<WfpFile> files) {
        this.files = files;
    }

    public void setHints(@Nullable WfpHints hints) {
        this.hints = hints;
    }

    @NonNull
    public String toIdentifier() {
        return name;
    }

    /**
     * 文件映射项。
     * 描述包内文件散布到目标位置的规则。
     */
    public static class WfpFile {

        public enum Mode {
            Copy,
            Symlink
        }

        private String source;
        private String target;
        private Mode mode = Mode.Copy;

        public WfpFile(@NonNull String source, @NonNull String target, @NonNull Mode mode) {
            this.source = source;
            this.target = target;
            this.mode = mode;
        }

        @NonNull
        public String getSource() {
            return source;
        }

        @NonNull
        public String getTarget() {
            return target;
        }

        @NonNull
        public Mode getMode() {
            return mode;
        }
    }

    /**
     * 类型专属安装提示。
     */
    public static class WfpHints {

        private String wineBinPath;
        private String wineLibPath;
        private String driverIcd;
        private Map<String, String> driverEnv = new TreeMap<>();

        @Nullable
        public String getWineBinPath() {
            return wineBinPath;
        }

        public void setWineBinPath(@Nullable String wineBinPath) {
            this.wineBinPath = wineBinPath;
        }

        @Nullable
        public String getWineLibPath() {
            return wineLibPath;
        }

        public void setWineLibPath(@Nullable String wineLibPath) {
            this.wineLibPath = wineLibPath;
        }

        @Nullable
        public String getDriverIcd() {
            return driverIcd;
        }

        public void setDriverIcd(@Nullable String driverIcd) {
            this.driverIcd = driverIcd;
        }

        @NonNull
        public Map<String, String> getDriverEnv() {
            return driverEnv;
        }

        public void setDriverEnv(@NonNull Map<String, String> driverEnv) {
            this.driverEnv = driverEnv;
        }
    }
}
