package com.winfusion.core.fex;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.fex.exception.FEXProfileBadFormatException;

import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * FEX 预设解析器，格式与 Box64 预设一致：
 * {@code [{"name": "...", "items": [{"key": "...", "value": "..."}]}]}。
 */
public final class FEXPresetParser {

    private static final String Name = "name";
    private static final String Items = "items";
    private static final String Key = "key";
    private static final String Value = "value";

    private FEXPresetParser() {
    }

    @NonNull
    public static List<FEXPreset> parse(@NonNull Path path) throws IOException,
            FEXProfileBadFormatException {
        try (InputStream inputStream = Files.newInputStream(path)) {
            return parse(inputStream);
        }
    }

    @NonNull
    public static List<FEXPreset> parse(@NonNull Uri uri, @NonNull Context context)
            throws IOException, FEXProfileBadFormatException {
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
            if (inputStream == null)
                throw new FileNotFoundException("Failed to open uri: " + uri);
            return parse(inputStream);
        }
    }

    @NonNull
    public static List<FEXPreset> parseFromAssets(@NonNull String path, @NonNull Context context)
            throws IOException, FEXProfileBadFormatException {
        try (InputStream inputStream = context.getAssets().open(path)) {
            return parse(inputStream);
        }
    }

    @NonNull
    public static List<FEXPreset> parse(@NonNull InputStream inputStream) throws IOException,
            FEXProfileBadFormatException {
        JsonElement json;
        try (InputStreamReader reader = new InputStreamReader(inputStream)) {
            json = JsonParser.parseReader(reader);
            return buildPresets(json);
        } catch (RuntimeException e) {
            throw new FEXProfileBadFormatException(e);
        }
    }

    public static void save(@NonNull Path path, @NonNull List<FEXPreset> fexPresets)
            throws IOException {
        JsonArray presetArray = new JsonArray();
        for (FEXPreset fexPreset : fexPresets)
            presetArray.add(buildJsonFromPreset(fexPreset));
        save(path, presetArray);
    }

    public static void save(@NonNull Path path, @NonNull FEXPreset fexPreset) throws IOException {
        save(path, buildJsonFromPreset(fexPreset));
    }

    private static void save(@NonNull Path path, @NonNull JsonElement json) throws IOException {
        try (FileWriter writer = new FileWriter(path.toFile())) {
            Gson gson = new GsonBuilder().setPrettyPrinting().create();
            gson.toJson(json, writer);
        }
    }

    @NonNull
    private static List<FEXPreset> buildPresets(@NonNull JsonElement json)
            throws FEXProfileBadFormatException {
        ArrayList<FEXPreset> presets = new ArrayList<>();

        if (json.isJsonArray()) {
            JsonArray array = json.getAsJsonArray();
            for (JsonElement element : array) {
                try {
                    presets.add(buildPreset(element.getAsJsonObject()));
                } catch (RuntimeException e) {
                    throw new FEXProfileBadFormatException(e);
                }
            }
        } else if (json.isJsonObject()) {
            presets.add(buildPreset(json.getAsJsonObject()));
        } else {
            throw new FEXProfileBadFormatException("json element is not an array nor object.");
        }

        return presets;
    }

    @NonNull
    private static FEXPreset buildPreset(@NonNull JsonObject json) {
        FEXPreset preset = new FEXPreset();
        JsonArray itemArray = json.get(Items).getAsJsonArray();

        preset.setName(json.get(Name).getAsString());
        for (JsonElement itemElement : itemArray) {
            JsonObject itemObject = itemElement.getAsJsonObject();
            EnvItem item = new EnvItem(itemObject.get(Key).getAsString(),
                    itemObject.get(Value).getAsString());
            preset.addEnvItem(item);
        }

        return preset;
    }

    @NonNull
    private static JsonObject buildJsonFromPreset(@NonNull FEXPreset fexPreset) {
        JsonObject json = new JsonObject();
        JsonArray itemArray = new JsonArray();

        json.add(Name, new JsonPrimitive(fexPreset.getName()));
        for (EnvItem item : fexPreset.getEnvItems()) {
            JsonObject itemObject = new JsonObject();
            itemObject.add(Key, new JsonPrimitive(item.getKey()));
            itemObject.add(Value, new JsonPrimitive(item.getValue()));
            itemArray.add(itemObject);
        }
        json.add(Items, itemArray);

        return json;
    }
}
