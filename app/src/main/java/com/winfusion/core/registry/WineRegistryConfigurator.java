package com.winfusion.core.registry;

import androidx.annotation.NonNull;

import com.winfusion.core.registry.data.BinaryData;
import com.winfusion.core.registry.data.DataType;
import com.winfusion.core.registry.data.DoubleWordData;
import com.winfusion.core.registry.data.RegistryData;
import com.winfusion.core.registry.data.StringData;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.core.registry.exporter.WineRegExporter;
import com.winfusion.core.registry.parser.WineRegParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

/**
 * Wine 注册表配置器。
 * <p>
 * wine 前缀由 wineboot 创建后，注册表（system.reg / user.reg）为全新默认值。
 * 本类在默认注册表之上写入所需的配置项，例如 DirectX 包装器（DXVK / VKD3D）的
 * {@code Software\Wine\DllOverrides}，使 Wine 优先加载原生 DLL 而不是内置 wined3d。
 * Wine 函数库的 DllOverrides 见 {@link #applyDllOverrides}，原生 DirectSound 与 Windows
 * Media 解码器所需的 CLSID 键见 {@link #applyWinComponentKeys}。
 * </p>
 * 复用 {@link WineRegParser} / {@link WineRegExporter} 完成读写，仅在值发生变化时写回。
 * 具体的库清单由 {@link WineDllOverrides}（{@code builtin/wineprefix/wine_dll_overrides.json}）提供。
 */
public final class WineRegistryConfigurator {

    private static final String DLL_OVERRIDES_KEY = "Software\\Wine\\DllOverrides";
    private static final String DRIVERS_KEY = "Software\\Wine\\Drivers";
    private static final String AUDIO_VALUE = "Audio";

    /**
     * wined3d 自己的设置键（{@code HKEY_CURRENT_USER}）。
     * <p>
     * 显卡伪装的 PCI 号就写在这里：{@code wined3d_main.c} 里那行
     * {@code RegOpenKeyA(HKEY_CURRENT_USER, "Software\\Wine\\Direct3D", &hkey)}。
     * </p>
     */
    private static final String DIRECT3D_KEY = "Software\\Wine\\Direct3D";
    /** 覆盖 PCI 厂商号（DWORD，16 位有效）。 */
    private static final String VIDEO_PCI_VENDOR_ID = "VideoPciVendorID";
    /** 覆盖 PCI 设备号（DWORD，16 位有效）。 */
    private static final String VIDEO_PCI_DEVICE_ID = "VideoPciDeviceID";

    /**
     * 原生 DirectSound 需要注册的 Wave Audio Renderer 类。
     * 64 位与 32 位各一份（32 位在 {@code Wow6432Node} 下）。
     */
    private static final String DIRECTSOUND_CLSID =
            "Software\\Classes\\CLSID\\{083863F1-70DE-11D0-BD40-00A0C911CE86}" +
                    "\\Instance\\{E30629D1-27E5-11CE-875D-00608CB78066}";
    private static final String DIRECTSOUND_CLSID_WOW64 =
            "Software\\Classes\\Wow6432Node\\CLSID\\{083863F1-70DE-11D0-BD40-00A0C911CE86}" +
                    "\\Instance\\{E30629D1-27E5-11CE-875D-00608CB78066}";
    /** DirectSound 的 {@code FilterData}，二进制值，内容固定。 */
    private static final String DIRECTSOUND_FILTER_DATA_HEX =
            "020000000000800001000000000000003070693302000000000000000100000000000000000000" +
                    "00307479330000000038000000480000006175647300001000800000aa00389b710100000000" +
                    "001000800000aa00389b71";
    private static final String DIRECTSOUND_CLSID_VALUE = "{E30629D1-27E5-11CE-875D-00608CB78066}";
    private static final String DIRECTSOUND_FRIENDLY_NAME = "Wave Audio Renderer";

    /** Windows Media 解码器的两个 InprocServer32 项（32 位）。 */
    private static final String WMDECODER_WMADMOD_KEY =
            "Software\\Classes\\Wow6432Node\\CLSID\\{2EEB4ADF-4578-4D10-BCA7-BB955F56320A}" +
                    "\\InprocServer32";
    private static final String WMDECODER_WMVDECOD_KEY =
            "Software\\Classes\\Wow6432Node\\CLSID\\{82D353DF-90BD-4382-8BC2-3F6192B76E34}" +
                    "\\InprocServer32";
    private static final String WMDECODER_NATIVE_WMADMOD = "C:\\windows\\syswow64\\wmadmod.dll";
    private static final String WMDECODER_NATIVE_WMVDECOD = "C:\\windows\\syswow64\\wmvdecod.dll";
    private static final String WMDECODER_BUILTIN = "C:\\windows\\syswow64\\winegstreamer.dll";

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
     * @param driver      音频驱动名称（如 "pulse"、"aaudio"）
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

    /**
     * 应用 Wine 函数库的额外注册表项。
     * <p>
     * 只有 DirectSound 与 Windows Media 解码器需要：前者靠
     * {@code Wave Audio Renderer} 的 CLSID 项声明音频渲染器，后者靠
     * {@code InprocServer32} 指到具体的解码库。两种都写在 system.reg
     * （{@code HKEY_LOCAL_MACHINE\Software\Classes}）下，32 位项位于 {@code Wow6432Node}。
     * </p>
     * <ul>
     *     <li>DirectSound 原生：写入 CLSID / FilterData / FriendlyName；非原生（内建或
     *     游戏自带）：整个键删除，由 Wine 自己的实现顶上；</li>
     *     <li>Windows Media 解码器原生：{@code InprocServer32} 指向
     *     {@code wmadmod.dll} / {@code wmvdecod.dll}；非原生：指向 {@code winegstreamer.dll}。</li>
     * </ul>
     * 仅在该组件的选择发生变化时由启动流程调用，故这里不比较「变化前后」，
     * 而是比较「目标值与现值」，完全一致时不写回。
     * </p>
     *
     * @param systemRegPath system.reg 文件路径
     * @param identifier    组件标识，只处理 {@code directsound} 与 {@code wmdecoder}
     * @param useNative     该组件是否选择原生实现
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyWinComponentKeys(@NonNull Path systemRegPath,
                                             @NonNull String identifier,
                                             boolean useNative)
            throws IOException, RegistryException {
        if (!identifier.equals("directsound") && !identifier.equals("wmdecoder"))
            return;
        if (!Files.isRegularFile(systemRegPath))
            return;

        Registry registry = new WineRegParser().parse(systemRegPath, StandardCharsets.UTF_8);
        boolean changed;
        if (identifier.equals("directsound"))
            changed = applyDirectSoundKeys(registry, useNative);
        else
            changed = applyWmDecoderKeys(registry, useNative);

        if (changed)
            new WineRegExporter(registry).export(systemRegPath, WineRegExporter.RegType.System);
    }

    /**
     * 写入显卡伪装用的 PCI 号，供 wined3d 换掉真实设备。
     * <p>
     * 写的是 {@code HKEY_CURRENT_USER\Software\Wine\Direct3D} 下的
     * {@code VideoPciVendorID} 与 {@code VideoPciDeviceID}。wined3d 在
     * {@code wined3d_main.c} 里读这两个值，再拿它们去自己的显卡表里查一条记录
     * （{@code wined3d_get_user_override_gpu_description}），查到就用那条记录的设备描述、
     * 厂商号、设备号与显存替换掉真实显卡；查不到只报一句 "Invalid GPU override" 并退回真实
     * 显卡。因此 {@code vid} / {@code did} 必须取自表中真实存在的一对，
     * 见 {@link com.winfusion.core.gpu.WfGpuPreset}。
     * </p>
     * <p>
     * 必须是 {@code HKEY_CURRENT_USER} 而不是 {@code HKEY_LOCAL_MACHINE}：wined3d 读的是 HKCU。
     * 也因此这两个值落在前缀的 {@code user.reg} 里。
     * </p>
     * <p>
     * 只在值发生变化时写回文件。两个值缺一不可 —— 只覆盖其中一个时，wined3d 会拿「一半真一半假」
     * 的组合去查表，几乎必然查不到，等于没写。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @param vid         PCI 厂商号，如 {@code 0x10de}
     * @param did         PCI 设备号，如 {@code 0x06c0}
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyGpuIdentity(@NonNull Path userRegPath, int vid, int did)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DIRECT3D_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            context = registry.createItem(key);

        boolean changed = putDwordIfChanged(context, VIDEO_PCI_VENDOR_ID, vid);
        changed |= putDwordIfChanged(context, VIDEO_PCI_DEVICE_ID, did);
        if (changed)
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 清掉显卡伪装，让程序重新看到真实设备。
     * <p>
     * 只是删掉 {@code VideoPciVendorID} / {@code VideoPciDeviceID} 两个值，不删
     * {@code Software\Wine\Direct3D} 这个键：那底下还可能有别的设置在，删键会连带清掉。
     * 两个值都不存在时 wined3d 根本不去查覆盖表，按真实设备跑。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void clearGpuIdentity(@NonNull Path userRegPath)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DIRECT3D_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            return;

        boolean changed = false;
        for (String name : new String[]{VIDEO_PCI_VENDOR_ID, VIDEO_PCI_DEVICE_ID}) {
            if (context.hasValue(name)) {
                context.deleteValue(name);
                changed = true;
            }
        }
        if (changed)
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 同步原生 DirectSound 的 Wave Audio Renderer 项。
     *
     * @return 是否修改了注册表
     */
    private static boolean applyDirectSoundKeys(@NonNull Registry registry, boolean useNative) {
        RegistryKey key64 = RegistryKeys.getHkeyLocalMachine().resolve(DIRECTSOUND_CLSID);
        RegistryKey key32 = RegistryKeys.getHkeyLocalMachine().resolve(DIRECTSOUND_CLSID_WOW64);

        if (!useNative) {
            // 内建实现不需要这两个项：留着会让 Wine 以为存在原生的渲染器
            boolean deleted = false;
            for (RegistryKey key : new RegistryKey[]{key64, key32}) {
                if (registry.hasItem(key)) {
                    registry.deleteItem(key);
                    deleted = true;
                }
            }
            return deleted;
        }

        byte[] filterData = decodeHex(DIRECTSOUND_FILTER_DATA_HEX);
        boolean changed = false;
        for (RegistryKey key : new RegistryKey[]{key64, key32}) {
            RegistryItemContext context = registry.getItemContext(key);
            if (context == null) {
                context = registry.createItem(key);
                changed = true;
            }
            changed |= putStringIfChanged(context, "CLSID", DIRECTSOUND_CLSID_VALUE);
            changed |= putBinaryIfChanged(context, "FilterData", filterData);
            changed |= putStringIfChanged(context, "FriendlyName", DIRECTSOUND_FRIENDLY_NAME);
        }
        return changed;
    }

    /**
     * 同步 Windows Media 解码器的 InprocServer32 项。
     *
     * @return 是否修改了注册表
     */
    private static boolean applyWmDecoderKeys(@NonNull Registry registry, boolean useNative) {
        String wmadmod = useNative ? WMDECODER_NATIVE_WMADMOD : WMDECODER_BUILTIN;
        String wmvdecod = useNative ? WMDECODER_NATIVE_WMVDECOD : WMDECODER_BUILTIN;

        boolean changed = false;
        changed |= putDefaultStringIfChanged(registry,
                RegistryKeys.getHkeyLocalMachine().resolve(WMDECODER_WMADMOD_KEY), wmadmod);
        changed |= putDefaultStringIfChanged(registry,
                RegistryKeys.getHkeyLocalMachine().resolve(WMDECODER_WMVDECOD_KEY), wmvdecod);
        return changed;
    }

    /**
     * 写入项的默认字符串值，与现值一致时不改动。
     *
     * @return 是否修改了注册表
     */
    private static boolean putDefaultStringIfChanged(@NonNull Registry registry,
                                                     @NonNull RegistryKey key,
                                                     @NonNull String value) {
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null)
            context = registry.createItem(key);

        RegistryData data = context.getDefaultValue();
        String current = data != null && data.isData(DataType.REG_SZ)
                ? data.getAsString().getString() : null;
        if (value.equals(current))
            return false;
        context.setDefaultValue(new StringData(value));
        return true;
    }

    /**
     * 写入命名字符串值，与现值一致时不改动。
     *
     * @return 是否修改了注册表
     */
    private static boolean putStringIfChanged(@NonNull RegistryItemContext context,
                                              @NonNull String name,
                                              @NonNull String value) {
        RegistryData data = context.getValue(name);
        String current = data != null && data.isData(DataType.REG_SZ)
                ? data.getAsString().getString() : null;
        if (value.equals(current))
            return false;
        context.putValue(name, new StringData(value));
        return true;
    }

    /**
     * 写入命名二进制值，与现值一致时不改动。
     *
     * @return 是否修改了注册表
     */
    private static boolean putBinaryIfChanged(@NonNull RegistryItemContext context,
                                              @NonNull String name,
                                              @NonNull byte[] value) {
        RegistryData data = context.getValue(name);
        if (data != null && data.isData(DataType.REG_BINARY)
                && Arrays.equals(value, data.toBytes()))
            return false;
        context.putValue(name, new BinaryData(value));
        return true;
    }

    /**
     * 写入命名 DWORD 值，与现值一致时不改动。
     *
     * @return 是否修改了注册表
     */
    private static boolean putDwordIfChanged(@NonNull RegistryItemContext context,
                                             @NonNull String name,
                                             int value) {
        RegistryData data = context.getValue(name);
        if (data != null && data.isData(DataType.REG_DWORD)
                && value == ((DoubleWordData) data).toSignedInt())
            return false;
        context.putValue(name, new DoubleWordData(value));
        return true;
    }

    /**
     * 将连续十六进制字符串解码为字节数组。
     *
     * @param hex 十六进制字符串，长度必须为偶数
     * @return 解码结果
     * @throws IllegalArgumentException 如果长度不是偶数或含有非法字符
     */
    @NonNull
    private static byte[] decodeHex(@NonNull String hex) {
        int length = hex.length();
        if (length % 2 != 0)
            throw new IllegalArgumentException("Hex string length must be even: " + length);

        byte[] bytes = new byte[length / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(hex.charAt(i * 2), 16);
            int low = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (high == -1 || low == -1)
                throw new IllegalArgumentException("Invalid hex string: " + hex);
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }
}
