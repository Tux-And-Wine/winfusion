package com.winfusion.model;

import androidx.annotation.NonNull;

import com.winfusion.feature.manager.Overlay;

public class OverlayProfileModel {

    private final Overlay overlay;

    public OverlayProfileModel(@NonNull Overlay overlay) {
        this.overlay = overlay;
    }

    @NonNull
    public Overlay getOverlay() {
        return overlay;
    }
}
