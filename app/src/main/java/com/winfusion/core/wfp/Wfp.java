package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

public class Wfp {

    private String wfpHome;
    private WfpType wfpType = WfpType.Unknown;
    private String name;
    private String by;
    private String url;
    private String details;
    private List<WfpFile> files;

    @Nullable
    public String getWfpHome() {
        return wfpHome;
    }

    @NonNull
    public WfpType getWfpType() {
        return wfpType;
    }

    @Nullable
    public String getName() {
        return name;
    }

    @Nullable
    public String getBy() {
        return by;
    }

    @Nullable
    public String getUrl() {
        return url;
    }

    @Nullable
    public String getDetails() {
        return details;
    }

    @Nullable
    public List<WfpFile> getFiles() {
        return files;
    }

    /**
     * 是否为散布型包（定义了文件映射）。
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

    public void setName(@Nullable String name) {
        this.name = name;
    }

    public void setBy(@Nullable String by) {
        this.by = by;
    }

    public void setUrl(@Nullable String url) {
        this.url = url;
    }

    public void setDetails(@NonNull String details) {
        this.details = details;
    }

    public void setFiles(@Nullable List<WfpFile> files) {
        this.files = files;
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
}
