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
import java.util.Map;

/**
 * Wine 注册表配置器。
 * <p>
 * wine 前缀由 wineboot 创建后，注册表（system.reg / user.reg）为全新默认值。
 * 本类在默认注册表之上写入所需的配置项，例如 DirectX 包装器（DXVK / VKD3D）的
 * {@code Software\Wine\DllOverrides}，使 Wine 优先加载原生 DLL 而不是内置 wined3d。
 * </p>
 * 复用 {@link WineRegParser} / {@link WineRegExporter} 完成读写，仅在值发生变化时写回。
 * 具体的库清单由 {@link WineDllOverrides}（{@code builtin/wineprefix/wine_dll_overrides.json}）提供。
 */
public final class WineRegistryConfigurator {

    private static final String DLL_OVERRIDES_KEY = "Software\\Wine\\DllOverrides";
    private static final String DRIVERS_KEY = "Software\\Wine\\Drivers";
    private static final String AUDIO_VALUE = "Audio";

    private WineRegistryConfigurator() {
    }

    /**
     * 批量应用 DllOverrides。
     * <p>
     * 映射的键为库名（不带 {@code .dll} 后缀），值为覆盖优先级字符串
     * （如 {@code native,builtin}）；值为 {@code null} 时删除该库的覆盖，
     * 恢复为 Wine 默认加载行为。仅在值发生变化时写回注册表文件。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @param overrides   库名到覆盖值的映射
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyDllOverrides(@NonNull Path userRegPath,
                                         @NonNull Map<String, String> overrides)
            throws IOException, RegistryException {
        if (overrides.isEmpty())
            return;
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DLL_OVERRIDES_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            context = registry.createItem(key);

        if (applyOverrides(context, overrides))
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 设置 Wine 音频驱动。
     * <p>
     * 写入 {@code HKEY_CURRENT_USER\Software\Wine\Drivers} 下的 {@code Audio} 值，
     * 告诉 Wine 使用指定的音频驱动（如 {@code alsa}）。
     * 仅在值发生变化时写回注册表文件。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @param driver      音频驱动名称（如 "alsa"、"pulse"）
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyAudioDriver(@NonNull Path userRegPath,
                                         @NonNull String driver)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DRIVERS_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            context = registry.createItem(key);

        RegistryData data = context.getValue(AUDIO_VALUE);
        String current = data != null && data.isData(DataType.REG_SZ)
                ? data.getAsString().getString() : null;
        if (!driver.equals(current)) {
            context.putValue(AUDIO_VALUE, new StringData(driver));
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
        }
    }

    private static boolean applyOverrides(@NonNull RegistryItemContext context,
                                          @NonNull Map<String, String> overrides) {
        boolean changed = false;
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            String lib = entry.getKey();
            String value = entry.getValue();
            if (value == null) {
                if (context.hasValue(lib)) {
                    context.deleteValue(lib);
                    changed = true;
                }
                continue;
            }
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
