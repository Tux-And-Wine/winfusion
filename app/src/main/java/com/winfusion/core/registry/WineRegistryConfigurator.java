package com.winfusion.core.registry;

import androidx.annotation.NonNull;

import com.winfusion.core.registry.data.DataType;
import com.winfusion.core.registry.data.RegistryData;
import com.winfusion.core.registry.data.StringData;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.registry.parser.WineRegParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wine 注册表配置器。
 * <p>
 * wine 前缀由 wineboot 创建后，注册表（system.reg / user.reg）为全新默认值。
 * 本类在默认注册表之上写入所需的配置项，例如 DirectX 包装器（DXVK / VKD3D）的
 * {@code Software\Wine\DllOverrides}，使 Wine 优先加载原生 DLL 而不是内置 wined3d。
 * </p>
 * 复用 {@link WineRegParser} / {@link WineRegExporter} 完成读写，仅在值发生变化时写回。
 */
public final class WineRegistryConfigurator {

    private static final String DLL_OVERRIDES_KEY = "Software\\Wine\\DllOverrides";
    private static final String[] DX8_11_LIBS = {"d3d8", "d3d9", "d3d10", "d3d10_1",
            "d3d10core", "d3d11", "dxgi", "ddraw"};
    private static final String[] DX12_LIBS = {"d3d12", "d3d12core"};
    private static final String NATIVE = "native,builtin";
    private static final String BUILTIN = "builtin";

    private WineRegistryConfigurator() {
    }

    /**
     * 应用 D3D 库的 DllOverrides。
     *
     * @param userRegPath  user.reg 文件路径
     * @param dx8_11Native DX8-11 是否使用原生包装器（如 DXVK）
     * @param dx12Native   DX12 是否使用原生包装器（如 VKD3D）
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyDirect3DLibOverrides(@NonNull Path userRegPath,
                                                 boolean dx8_11Native, boolean dx12Native)
            throws IOException, RegistryException {

        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DLL_OVERRIDES_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            context = registry.createItem(key);

        boolean changed = applyOverrides(context, DX8_11_LIBS, dx8_11Native ? NATIVE : BUILTIN);
        changed |= applyOverrides(context, DX12_LIBS, dx12Native ? NATIVE : BUILTIN);

        if (changed)
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    private static boolean applyOverrides(@NonNull RegistryItemContext context,
                                          @NonNull String[] libs, @NonNull String value) {
        boolean changed = false;
        for (String lib : libs) {
            RegistryData data = context.getValue(lib);
            String current = data != null && data.isData(DataType.REG_SZ)
                    ? data.getAsString().getString() : null;
            if (!value.equals(current)) {
                context.putValue(lib, new StringData(value));
                changed = true;
            }
        }
        return changed;
    }
}
