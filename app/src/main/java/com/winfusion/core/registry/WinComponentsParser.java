package com.winfusion.core.registry;

import android.content.Context;

import androidx.annotation.NonNull;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.winfusion.core.registry.exception.RegistryException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wine 函数库清单解析器。
 * <p>
 * 从 {@code builtin/wineprefix/wincomponents/wincomponents.json} 读取清单，JSON 结构：
 * <pre>
 * {
 *   "direct3d": {
 *     "dlnames": ["d3dx9_24", "d3dx9_25", ...],
 *     "restoreBuiltinDlls": true
 *   },
 *   ...
 * }
 * </pre>
 * 对象成员的书写顺序即组件顺序，解析后原样保留。
 * </p>
 */
public final class WinComponentsParser {

    private static final String DLNAMES = "dlnames";
    private static final String RESTORE_BUILTIN_DLLS = "restoreBuiltinDlls";

    private WinComponentsParser() {
    }

    /**
     * 从 assets 中解析 Wine 函数库清单。
     *
     * @param path    assets 内的路径
     * @param context 上下文对象
     * @return 解析结果
     * @throws IOException       如果读取 assets 失败
     * @throws RegistryException 如果清单格式不合法
     */
    @NonNull
    public static WinComponents parseFromAssets(@NonNull String path, @NonNull Context context)
            throws IOException, RegistryException {
        try (InputStream inputStream = context.getAssets().open(path)) {
            return parse(inputStream);
        }
    }

    /**
     * 解析 Wine 函数库清单。
     *
     * @param inputStream 输入流
     * @return 解析结果
     * @throws IOException       如果读取输入流失败
     * @throws RegistryException 如果清单格式不合法
     */
    @NonNull
    public static WinComponents parse(@NonNull InputStream inputStream)
            throws IOException, RegistryException {
        JsonElement json;
        try (InputStreamReader reader = new InputStreamReader(inputStream)) {
            json = JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            throw new RegistryException("Failed to parse wine libraries config.", e);
        }
        if (!json.isJsonObject())
            throw new RegistryException("Wine libraries config must be a JSON object.");

        Map<String, WinComponents.Component> components = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
            if (!entry.getValue().isJsonObject())
                throw new RegistryException("Component must be a JSON object: " + entry.getKey());
            components.put(entry.getKey(), parseComponent(entry.getKey(), entry.getValue().getAsJsonObject()));
        }
        return new WinComponents(components);
    }

    @NonNull
    private static WinComponents.Component parseComponent(@NonNull String identifier,
                                                          @NonNull JsonObject object)
            throws RegistryException {
        JsonElement dlnamesJson = object.get(DLNAMES);
        if (dlnamesJson == null || !dlnamesJson.isJsonArray())
            throw new RegistryException("Component must have a dlnames array: " + identifier);

        List<String> dllNames = new ArrayList<>();
        for (JsonElement element : dlnamesJson.getAsJsonArray())
            dllNames.add(element.getAsString());

        JsonElement restoreJson = object.get(RESTORE_BUILTIN_DLLS);
        boolean restoreBuiltinDlls = restoreJson != null && restoreJson.getAsBoolean();
        return new WinComponents.Component(dllNames, restoreBuiltinDlls);
    }
}
