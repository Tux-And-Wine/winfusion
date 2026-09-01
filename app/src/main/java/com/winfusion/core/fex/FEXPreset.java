package com.winfusion.core.fex;

import androidx.annotation.NonNull;

import com.winfusion.core.box64.EnvItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * FEX 预设。
 *
 * <p>内置预设以固定的 name 标识（{@code stability} / {@code compatibility} 等），
 * 自定义预设以用户命名的 name 标识。每个预设持有若干环境变量（{@link EnvItem}），
 * 运行时按 name 解析。</p>
 */
public class FEXPreset {

    private String name = "";
    private boolean builtin;
    private final TreeSet<EnvItem> envItemSet = new TreeSet<>();

    public FEXPreset() {
    }

    public FEXPreset(@NonNull FEXPreset target) {
        name = target.name;
        builtin = target.builtin;
        for (EnvItem item : target.envItemSet)
            envItemSet.add(new EnvItem(item));
    }

    public void setName(@NonNull String name) {
        this.name = name;
    }

    public void setBuiltin(boolean builtin) {
        this.builtin = builtin;
    }

    @NonNull
    public String getName() {
        return name;
    }

    public boolean isBuiltin() {
        return builtin;
    }

    public boolean addEnvItem(@NonNull EnvItem envItem) {
        return envItemSet.add(envItem);
    }

    public boolean removeEnvItem(@NonNull String key) {
        for (EnvItem item : envItemSet) {
            if (Objects.equals(item.getKey(), key))
                return envItemSet.remove(item);
        }
        return false;
    }

    public void clear() {
        envItemSet.clear();
    }

    @NonNull
    public List<EnvItem> getEnvItems() {
        return new ArrayList<>(envItemSet);
    }
}
