package com.winfusion.core.env;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Wine 函数库选择集合。
 * <p>
 * 以「组件标识=取值」形式保存每个组件当前的实现选择，字符串形如
 * {@code direct3d=1,directsound=0,...}。取值见 {@link Mode}：{@code 1} 使用原生
 * Windows 库，{@code 0} 内建优先，{@code 2} 只认磁盘上的原生库（游戏自带），
 * {@code 3} 只认 Wine 内建实现；未出现的组件按内建优先（{@code 0}）论处。
 * 顺序按写入顺序保留，设置页写回时即为清单顺序。
 * </p>
 */
public final class WinComponentsSelection {

    private final LinkedHashMap<String, Mode> data = new LinkedHashMap<>();

    public WinComponentsSelection() {
    }

    public WinComponentsSelection(@NonNull String values) {
        putAll(values);
    }

    /**
     * 解析并合并一段选择字符串，已存在的组件会被覆盖。
     *
     * @param values 选择字符串，形如 {@code direct3d=1,directsound=0}
     */
    public void putAll(@NonNull String values) {
        for (String item : values.split(",")) {
            int index = item.indexOf('=');
            if (index <= 0)
                continue;
            String identifier = item.substring(0, index).trim();
            String value = item.substring(index + 1).trim();
            if (identifier.isEmpty() || value.isEmpty())
                continue;
            data.put(identifier, Mode.fromValue(value));
        }
    }

    /**
     * 设置一个组件的选择。
     *
     * @param identifier 组件标识
     * @param mode       实现选择
     */
    public void put(@NonNull String identifier, @NonNull Mode mode) {
        data.put(identifier, mode);
    }

    /**
     * 判断是否包含指定组件的选择。
     *
     * @param identifier 组件标识
     * @return 包含则返回 true
     */
    public boolean contains(@NonNull String identifier) {
        return data.containsKey(identifier);
    }

    /**
     * 获取指定组件的实现选择。
     *
     * @param identifier 组件标识
     * @return 该组件的选择；未出现时按内建（{@link Mode#BUILTIN}）论处
     */
    @NonNull
    public Mode getMode(@NonNull String identifier) {
        return data.getOrDefault(identifier, Mode.BUILTIN);
    }

    /**
     * 获取全部组件标识，顺序与写入顺序一致。
     *
     * @return 组件标识集合（不可修改）
     */
    @NonNull
    public Set<String> getIdentifiers() {
        return Collections.unmodifiableSet(data.keySet());
    }

    public boolean isEmpty() {
        return data.isEmpty();
    }

    @NonNull
    @Override
    public String toString() {
        StringJoiner joiner = new StringJoiner(",");
        for (Map.Entry<String, Mode> entry : data.entrySet())
            joiner.add(entry.getKey() + "=" + entry.getValue().getValue());
        return joiner.toString();
    }

    /**
     * 单个组件的实现选择。
     */
    public enum Mode {

        /** 内建优先：还原内置库；注册表不写覆盖项，等效 Wine 默认的 {@code builtin,native} 顺序。 */
        BUILTIN("0"),
        /** 原生优先：解压官方组件包，注册表写 {@code native,builtin}。 */
        NATIVE("1"),
        /** 只认原生库（游戏自带）：不替换任何文件，注册表只写 {@code native}。 */
        GAME("2"),
        /** 只认 Wine 内建实现：还原内置库，注册表写 {@code builtin}，不回落到原生库。 */
        BUILTIN_ONLY("3");

        private final String value;

        Mode(@NonNull String value) {
            this.value = value;
        }

        /**
         * 获取配置与记录文件中使用的取值。
         *
         * @return 取值字符串
         */
        @NonNull
        public String getValue() {
            return value;
        }

        /**
         * 解析取值；未知值一律按 {@link #BUILTIN} 处理（兼容旧配置与旧记录）。
         *
         * @param value 取值字符串
         * @return 对应的实现选择
         */
        @NonNull
        public static Mode fromValue(@NonNull String value) {
            return switch (value) {
                case "1" -> NATIVE;
                case "2" -> GAME;
                case "3" -> BUILTIN_ONLY;
                default -> BUILTIN;
            };
        }
    }
}
