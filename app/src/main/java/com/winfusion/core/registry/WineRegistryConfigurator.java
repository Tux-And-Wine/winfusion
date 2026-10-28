package com.winfusion.core.registry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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

    /** wined3d 的其它设置项，与上面两个同在 {@link #DIRECT3D_KEY} 下。 */
    private static final String CSMT = "csmt";
    private static final String RENDERER = "renderer";
    private static final String SHADER_BACKEND = "shader_backend";
    /** 显存大小。wined3d 用 {@code atoi} 读它，因此写字符串而不是 DWORD。 */
    private static final String VIDEO_MEMORY_SIZE = "VideoMemorySize";
    private static final String STRICT_SHADER_MATH = "strict_shader_math";

    /** Wine 自己的配置根键，{@code Version} 等值在它下面。 */
    private static final String WINE_KEY = "Software\\Wine";
    /** Windows 版本名（REG_SZ），取值见 wine 的 {@code ntdll/version.c}。 */
    private static final String WINDOWS_VERSION = "Version";

    /** DirectInput 的配置键。 */
    private static final String DIRECTINPUT_KEY = "Software\\Wine\\DirectInput";
    /** 鼠标锁定行为，wine 只认 {@code disable} 与 {@code force}。 */
    private static final String MOUSE_WARP_OVERRIDE = "MouseWarpOverride";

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
     * 同步 wined3d 的运行设置（{@code HKCU\Software\Wine\Direct3D}）。
     * <p>
     * 全部是可选值，{@code null} 表示「不写」：该值会从注册表里删掉，退回 wine 自己的默认。
     * 之所以用删除而不是写一个中性值，是因为 wined3d 只在自己认得的值上分支
     * （见 {@code wined3d_main.c} 里那串 {@code get_config_key}），写个不认识的字符串
     * 与不写效果相同，但会在注册表里留一条谁也看不懂的垃圾。
     * </p>
     * <p>
     * 各项的含义与取值范围都以 {@code wined3d_main.c} 为准：
     * </p>
     * <ul>
     *     <li>{@code csmt}：DWORD 位标志，{@code 0x1} 开多线程命令流、{@code 0x2} 强制串行化；</li>
     *     <li>{@code renderer}：{@code gl} / {@code vulkan} / {@code gdi}（{@code no3d} 同义）；</li>
     *     <li>{@code shader_backend}：{@code glsl} / {@code glsl-vkd3d}；</li>
     *     <li>{@code VideoMemorySize}：字符串，{@code atoi} 读，单位 MiB，必须大于 0；</li>
     *     <li>{@code strict_shader_math}：DWORD，非 0 即开启。</li>
     * </ul>
     * <p>
     * 这一组只对 wined3d 生效。DirectX 包装器选了 DXVK / VKD3D 时它们是原生 DLL，不读注册表。
     * </p>
     *
     * @param userRegPath       user.reg 文件路径
     * @param csmt              CSMT 位标志，null 表示不写
     * @param renderer          渲染器，null 表示不写
     * @param shaderBackend     着色器后端，null 表示不写
     * @param videoMemoryMb     显存大小（MiB），null 或非正数表示不写
     * @param strictShaderMath  严格着色器数学（0/1），null 表示不写
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyDirect3DSettings(@NonNull Path userRegPath,
                                             @Nullable Integer csmt,
                                             @Nullable String renderer,
                                             @Nullable String shaderBackend,
                                             @Nullable Integer videoMemoryMb,
                                             @Nullable Integer strictShaderMath)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;
        // wined3d 会拒绝非正的显存值并打一条 ERR，这种情况按「不写」处理
        if (videoMemoryMb != null && videoMemoryMb <= 0)
            videoMemoryMb = null;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DIRECT3D_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null) {
            // 全是「不写」就没必要凭空建一个空键
            if (csmt == null && renderer == null && shaderBackend == null
                    && videoMemoryMb == null && strictShaderMath == null)
                return;
            context = registry.createItem(key);
        }

        boolean changed = putDwordOrDelete(context, CSMT, csmt);
        changed |= putStringOrDelete(context, RENDERER, renderer);
        changed |= putStringOrDelete(context, SHADER_BACKEND, shaderBackend);
        changed |= putStringOrDelete(context, VIDEO_MEMORY_SIZE,
                videoMemoryMb == null ? null : String.valueOf(videoMemoryMb));
        changed |= putDwordOrDelete(context, STRICT_SHADER_MATH, strictShaderMath);
        if (changed)
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 设置容器报告给程序的 Windows 版本（{@code HKCU\Software\Wine\Version}）。
     * <p>
     * wine 在 {@code ntdll/version.c} 里拿这个字符串去 {@code version_names} 表里查，
     * 查不到会打一条 ERR 并退回默认的 win10。所以这里不做任何校验以外的加工，
     * 写错的名字由调用方负责（设置页只提供表里存在的选项）。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @param version     版本名（如 {@code win7}），null 表示删掉该值、退回 wine 默认
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyWindowsVersion(@NonNull Path userRegPath, @Nullable String version)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(WINE_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null) {
            if (version == null)
                return;
            context = registry.createItem(key);
        }
        if (putStringOrDelete(context, WINDOWS_VERSION, version))
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 设置 DirectInput 的鼠标锁定行为
     * （{@code HKCU\Software\Wine\DirectInput\MouseWarpOverride}）。
     * <p>
     * wine 在 {@code dlls/dinput/mouse.c} 里只认 {@code disable} 与 {@code force}，
     * 其它任何值（含缺失）都按「启用」处理。
     * </p>
     *
     * @param userRegPath user.reg 文件路径
     * @param value       {@code enable} / {@code disable} / {@code force}，null 表示删掉该值
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static void applyMouseWarp(@NonNull Path userRegPath, @Nullable String value)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DIRECTINPUT_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null) {
            if (value == null)
                return;
            context = registry.createItem(key);
        }
        if (putStringOrDelete(context, MOUSE_WARP_OVERRIDE, value))
            new WineRegExporter(registry).export(userRegPath, WineRegExporter.RegType.User);
    }

    /**
     * 写入或删除命名字符串值。
     *
     * @param value 为 null 时删除该值；本来就不存在则不动
     * @return 是否修改了注册表
     */
    private static boolean putStringOrDelete(@NonNull RegistryItemContext context,
                                             @NonNull String name,
                                             @Nullable String value) {
        if (value == null) {
            if (!context.hasValue(name))
                return false;
            context.deleteValue(name);
            return true;
        }
        return putStringIfChanged(context, name, value);
    }

    /**
     * 写入或删除命名 DWORD 值。
     *
     * @param value 为 null 时删除该值；本来就不存在则不动
     * @return 是否修改了注册表
     */
    private static boolean putDwordOrDelete(@NonNull RegistryItemContext context,
                                            @NonNull String name,
                                            @Nullable Integer value) {
        if (value == null) {
            if (!context.hasValue(name))
                return false;
            context.deleteValue(name);
            return true;
        }
        return putDwordIfChanged(context, name, value);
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
