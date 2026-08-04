package com.winfusion.core.registry;

import androidx.annotation.NonNull;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.winfusion.core.registry.exception.RegistryException;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Wine 默认 DllOverrides 配置解析器。
 * <p>
 * 从 {@code builtin/wineprefix/wine_dll_overrides.json} 读取清单，JSON 结构：
 * <pre>
 * {
 *   "default": {
 *     "dinput": "builtin,native",
 *     ...
 *   },
 *   "direct3d": {
 *     "dx8_11": ["d3d8", "d3d9", ...],
 *     "dx12": ["d3d12", "d3d12core"]
 *   }
 * }
 * </pre>
 * </p>
 */
public final class WineDllOverridesParser {

    private static final String DEFAULT = "default";
    private static final String DIRECT3D = "direct3d";

    private WineDllOverridesParser() {
    }

    @NonNull
    public static WineDllOverrides parseFromAssets(@NonNull String path,
                                                   @NonNull Context context)
            throws IOException, RegistryException {
        try (InputStream inputStream = context.getAssets().open(path)) {
            return parse(inputStream);
        }
    }

    @NonNull
    public static WineDllOverrides parse(@NonNull InputStream inputStream)
            throws IOException, RegistryException {
        JsonElement json;
        try (InputStreamReader reader = new InputStreamReader(inputStream)) {
            json = JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            throw new RegistryException("Failed to parse Wine DLL overrides config.", e);
        }
        if (!json.isJsonObject())
            throw new RegistryException("Wine DLL overrides config must be a JSON object.");

        JsonObject root = json.getAsJsonObject();
        JsonObject defaultsGroup = root.has(DEFAULT) ? root.getAsJsonObject(DEFAULT) : new JsonObject();
        JsonObject direct3dGroup = root.has(DIRECT3D) ? root.getAsJsonObject(DIRECT3D) : new JsonObject();
        Map<String, String> defaults = parseDefaults(defaultsGroup);
        Map<String, List<String>> direct3d = parseDirect3d(direct3dGroup);
        return new WineDllOverrides(defaults, direct3d);
    }

    @NonNull
    private static Map<String, String> parseDefaults(@NonNull JsonObject group) {
        Map<String, String> defaults = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : group.entrySet())
            defaults.put(entry.getKey(), entry.getValue().getAsString());
        return defaults;
    }

    @NonNull
    private static Map<String, List<String>> parseDirect3d(@NonNull JsonObject group) {
        Map<String, List<String>> direct3d = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : group.entrySet()) {
            List<String> libs = new ArrayList<>();
            for (JsonElement element : entry.getValue().getAsJsonArray())
                libs.add(element.getAsString());
            direct3d.put(entry.getKey(), libs);
        }
        return direct3d;
    }
}
