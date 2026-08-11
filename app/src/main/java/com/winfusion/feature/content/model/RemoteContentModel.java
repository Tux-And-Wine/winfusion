package com.winfusion.feature.content.model;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.RemoteContent;

public class RemoteContentModel extends BaseContentModel {

    private final RemoteContent content;

    public RemoteContentModel(@NonNull RemoteContent content) {
        this.content = content;
    }

    @NonNull
    public RemoteContent getContent() {
        return content;
    }
}
