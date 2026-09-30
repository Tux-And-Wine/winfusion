package com.winfusion.core.registry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wine 函数库清单数据。
 * <p>
 * 由 {@code builtin/wineprefix/wincomponents/wincomponents.json} 加载，每个组件记录：
 * <ul>
 *     <li>{@code dlnames}：该组件管理的库名列表（不含 {@code .dll} 后缀，个别条目本身就是
 *     {@code .exe} 文件名）；</li>
 *     <li>{@code restoreBuiltinDlls}：选「内建」时是否有内置实现可还原。为 {@code true} 时
 *     从 Wine 本体把内置库复制回前缀；为 {@code false} 时（如 vcrun2005，Wine 没有同名的
 *     内置库）只能把已装入的原生文件删掉。</li>
 * </ul>
 * 组件的声明顺序即界面与安装顺序。
 * </p>
 */
public final class WinComponents {

    private final Map<String, Component> components;
    private final List<String> identifiers;

    public WinComponents(@NonNull Map<String, Component> components) {
        this.components = Collections.unmodifiableMap(new LinkedHashMap<>(components));
        this.identifiers = Collections.unmodifiableList(new ArrayList<>(components.keySet()));
    }

    /**
     * 获取全部组件标识，顺序与清单一致。
     *
     * @return 组件标识列表
     */
    @NonNull
    public List<String> getIdentifiers() {
        return identifiers;
    }

    /**
     * 获取指定组件的配置。
     *
     * @param identifier 组件标识
     * @return 组件配置；清单中不存在时返回 null
     */
    @Nullable
    public Component getComponent(@NonNull String identifier) {
        return components.get(identifier);
    }

    /**
     * 判断清单中是否包含指定组件。
     *
     * @param identifier 组件标识
     * @return 包含则返回 true
     */
    public boolean hasComponent(@NonNull String identifier) {
        return components.containsKey(identifier);
    }

    /**
     * 单个组件的配置。
     */
    public static final class Component {

        private final List<String> dllNames;
        private final boolean restoreBuiltinDlls;

        public Component(@NonNull List<String> dllNames, boolean restoreBuiltinDlls) {
            this.dllNames = Collections.unmodifiableList(new ArrayList<>(dllNames));
            this.restoreBuiltinDlls = restoreBuiltinDlls;
        }

        /**
         * 获取该组件管理的库名列表。
         *
         * @return 库名列表（不含 {@code .dll} 后缀）
         */
        @NonNull
        public List<String> getDllNames() {
            return dllNames;
        }

        /**
         * 判断内建模式下是否有可还原的内置实现。
         *
         * @return 可还原则返回 true，此时应把 Wine 本体中的内置库复制回前缀；
         * 否则只能删除已装入的文件
         */
        public boolean isRestoreBuiltinDlls() {
            return restoreBuiltinDlls;
        }
    }
}
