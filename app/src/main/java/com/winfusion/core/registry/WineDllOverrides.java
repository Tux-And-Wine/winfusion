package com.winfusion.core.registry;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wine 默认 DllOverrides 配置数据。
 * <p>
 * 由 {@code builtin/wineprefix/wine_dll_overrides.json} 加载，包含两类库：
 * <ul>
 *     <li>{@code default}：固定优先级的库（如 xinput / dinput 系列），值直接作为覆盖值写入；</li>
 *     <li>{@code direct3d}：Direct3D 相关库，统一使用 {@code native,builtin} 优先级，
 *     实际生效的实现由前缀中的物理 DLL 决定，分为 {@code dx8_11} 与 {@code dx12} 两组。</li>
 * </ul>
 * </p>
 */
public final class WineDllOverrides {

    private final Map<String, String> defaults;
    private final Map<String, List<String>> direct3d;

    public WineDllOverrides(@NonNull Map<String, String> defaults,
                            @NonNull Map<String, List<String>> direct3d) {
        this.defaults = Collections.unmodifiableMap(new LinkedHashMap<>(defaults));
        Map<String, List<String>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : direct3d.entrySet())
            copy.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        this.direct3d = Collections.unmodifiableMap(copy);
    }

    /**
     * 获取固定优先级的库覆盖映射（库名到覆盖值）。
     */
    @NonNull
    public Map<String, String> getDefaults() {
        return defaults;
    }

    /**
     * 获取按 DirectX 包装器决定优先级的库分组。
     * 键为分组名（如 {@code dx8_11} / {@code dx12}），值为库名列表。
     */
    @NonNull
    public Map<String, List<String>> getDirect3d() {
        return direct3d;
    }

    /**
     * 获取指定分组的库名列表。
     *
     * @param group 分组名，不存在时返回空列表
     */
    @NonNull
    public List<String> getDirect3d(@NonNull String group) {
        List<String> libs = direct3d.get(group);
        return libs != null ? libs : Collections.emptyList();
    }
}
