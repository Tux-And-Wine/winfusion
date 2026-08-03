package com.winfusion.core.env;

import androidx.annotation.NonNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 环境变量集合。
 * 以有序 Map 形式保存键值对，支持 "NAME=VALUE NAME2=VALUE2" 字符串与对象互转。
 */
public class EnvVars implements Iterable<String> {

    private final LinkedHashMap<String, String> data = new LinkedHashMap<>();

    public EnvVars() {
    }

    public EnvVars(@NonNull String values) {
        putAll(values);
    }

    public void put(@NonNull String name, @NonNull String value) {
        data.put(name, value);
    }

    public void putAll(@NonNull String values) {
        if (values.isEmpty())
            return;
        String trimmed = values.trim();
        if (trimmed.startsWith("{")) {
            try {
                JsonObject json = JsonParser.parseString(trimmed).getAsJsonObject();
                for (Map.Entry<String, com.google.gson.JsonElement> entry : json.entrySet())
                    if (entry.getValue().isJsonPrimitive())
                        data.put(entry.getKey(), entry.getValue().getAsString());
                return;
            } catch (RuntimeException ignored) {
            }
        }
        String[] parts = trimmed.split(" ");
        for (String part : parts) {
            int index = part.indexOf('=');
            if (index <= 0)
                continue;
            String name = part.substring(0, index);
            data.put(name, part.substring(index + 1));
        }
    }

    public void putAll(@NonNull EnvVars envVars) {
        data.putAll(envVars.data);
    }

    @NonNull
    public String get(@NonNull String name) {
        return data.getOrDefault(name, "");
    }

    public void remove(@NonNull String name) {
        data.remove(name);
    }

    public boolean has(@NonNull String name) {
        return data.containsKey(name);
    }

    public void clear() {
        data.clear();
    }

    public boolean isEmpty() {
        return data.isEmpty();
    }

    public int size() {
        return data.size();
    }

    @NonNull
    @Override
    public String toString() {
        JsonObject json = new JsonObject();
        for (Map.Entry<String, String> entry : data.entrySet())
            json.addProperty(entry.getKey(), entry.getValue());
        return json.toString();
    }

    @NonNull
    public String[] toStringArray() {
        String[] stringArray = new String[data.size()];
        int index = 0;
        for (String key : data.keySet())
            stringArray[index++] = key + "=" + data.get(key);
        return stringArray;
    }

    @NonNull
    @Override
    public Iterator<String> iterator() {
        return data.keySet().iterator();
    }
}
