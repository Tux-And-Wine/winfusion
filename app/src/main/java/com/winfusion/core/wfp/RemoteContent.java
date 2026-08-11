package com.winfusion.core.wfp;

import androidx.annotation.NonNull;

public class RemoteContent {

    private final WfpType type;
    private final String name;
    private final String remoteUrl;

    public RemoteContent(@NonNull WfpType type, @NonNull String name,
                         @NonNull String remoteUrl) {
        this.type = type;
        this.name = name;
        this.remoteUrl = remoteUrl;
    }

    @NonNull
    public WfpType getType() {
        return type;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getRemoteUrl() {
        return remoteUrl;
    }
}
