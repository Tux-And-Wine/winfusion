package com.winfusion.feature.content.model;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.Wfp;

public class WfpModel extends BaseContentModel {

    private final Wfp wfp;
    private boolean installed = true;

    public WfpModel(@NonNull Wfp wfp) {
        this.wfp = wfp;
    }

    public boolean isInstalled() {
        return installed;
    }

    public void setInstalled(boolean installed) {
        this.installed = installed;
    }

    @NonNull
    public Wfp getWfp() {
        return wfp;
    }
}
