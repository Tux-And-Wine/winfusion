package com.winfusion.core.env;

import androidx.annotation.NonNull;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 挂载盘集合。
 * <p>
 * 以有序 Map 形式保存盘符与路径，支持 {@code "D:/path1E:/path2"} 字符串与对象互转。
 * 格式：每个盘为 {@code <盘符>:<绝对路径>}，直接拼接。
 * </p>
 */
public class Drives implements Iterable<String> {

    private final LinkedHashMap<String, String> data = new LinkedHashMap<>();

    public Drives() {
    }

    public Drives(@NonNull String values) {
        putAll(values);
    }

    public void put(@NonNull String letter, @NonNull String path) {
        data.put(letter, path);
    }

    public void putAll(@NonNull String values) {
        if (values.isEmpty())
            return;
        String value = values;
        int index = value.indexOf(':');
        while (index != -1) {
            if (index == 0)
                break;
            String letter = value.substring(index - 1, index);
            int nextIndex = value.indexOf(':', index + 1);
            if (nextIndex == -1) {
                data.put(letter, value.substring(index + 1));
                break;
            }
            data.put(letter, value.substring(index + 1, nextIndex - 1));
            index = nextIndex;
        }
    }

    public void putAll(@NonNull Drives drives) {
        data.putAll(drives.data);
    }

    @NonNull
    public String get(@NonNull String letter) {
        return data.getOrDefault(letter, "");
    }

    public void remove(@NonNull String letter) {
        data.remove(letter);
    }

    public boolean has(@NonNull String letter) {
        return data.containsKey(letter);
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
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : data.entrySet())
            builder.append(entry.getKey()).append(':').append(entry.getValue());
        return builder.toString();
    }

    @NonNull
    @Override
    public Iterator<String> iterator() {
        return data.keySet().iterator();
    }
}
