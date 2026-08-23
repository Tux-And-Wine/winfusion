package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class Wfp {

    private String wfpHome;
    private WfpType wfpType = WfpType.Unknown;
    private String name;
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
