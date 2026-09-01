package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class Wfp {

    private String wfpHome;
    private WfpType wfpType = WfpType.Unknown;
    private String name;
    private String arch;
    private String by;
    private String url;
    private String details;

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

    /**
     * 架构标识（仅 wine 类型包使用），取值 {@code "arm64ec"} / {@code "x86_64"}。
     * 未声明时返回 null。
     */
    @Nullable
    public String getArch() {
        return arch;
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

    public void setWfpHome(@Nullable String wfpHome) {
        this.wfpHome = wfpHome;
    }

    public void setWfpType(@NonNull WfpType wfpType) {
        this.wfpType = wfpType;
    }

    public void setName(@Nullable String name) {
        this.name = name;
    }

    public void setArch(@Nullable String arch) {
        this.arch = arch;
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

    @NonNull
    public String toIdentifier() {
        return name;
    }
}
