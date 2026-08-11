package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

public final class RemoteContentParser {

    @NonNull
    public static List<RemoteContent> parse(@NonNull String json) {
        List<RemoteContent> contents = new ArrayList<>();
        JsonArray array;
        try {
            array = JsonParser.parseString(json).getAsJsonArray();
        } catch (RuntimeException e) {
            return contents;
        }
        for (int i = 0; i < array.size(); i++) {
            RemoteContent content = parseItem(array.get(i).getAsJsonObject());
            if (content != null)
                contents.add(content);
        }
        return contents;
    }

    @Nullable
    private static RemoteContent parseItem(@NonNull JsonObject object) {
        try {
            WfpType type = WfpType.fromId(object.get("type").getAsString());
            String name = object.get("name").getAsString();
            String remoteUrl = object.get("remoteUrl").getAsString();
            return new RemoteContent(type, name, remoteUrl);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
