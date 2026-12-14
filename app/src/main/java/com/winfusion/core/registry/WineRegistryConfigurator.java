package com.winfusion.core.registry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.registry.data.BaseHexData;
import com.winfusion.core.registry.data.BinaryData;
import com.winfusion.core.registry.data.DataType;
import com.winfusion.core.registry.data.DoubleWordData;
import com.winfusion.core.registry.data.QuadWordData;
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

    /** 着色器模型上限：六个阶段各一个键，wine 分别读。 */
    private static final String[] MAX_SHADER_MODEL_KEYS = {
            "MaxShaderModelVS", "MaxShaderModelHS", "MaxShaderModelDS",
            "MaxShaderModelGS", "MaxShaderModelPS", "MaxShaderModelCS"
    };
    private static final String SAMPLE_COUNT = "SampleCount";
    private static final String MULTISAMPLE_TEXTURES = "MultisampleTextures";
    private static final String FFP_HLSL = "ffp_hlsl";
    private static final String STRICT_SHADER_MATH = "strict_shader_math";

    /** Wine 自己的配置根键，{@code Version} 等值在它下面。 */
    private static final String WINE_KEY = "Software\\Wine";
    /** Windows 版本名（REG_SZ），取值见 wine 的 {@code ntdll/version.c}。 */
    private static final String WINDOWS_VERSION = "Version";

    /** 假墙钟的配置键，ntdll 与 wineserver 都读它（{@code patches/time}）。 */
    private static final String CLOCK_KEY = "Software\\Wine\\Clock";
    /** 墙钟偏移（REG_QWORD，单位秒，可为负），缺失即不伪造。 */
    private static final String REALTIME_OFFSET = "RealtimeOffset";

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

    /**
     * 两个 DMO 类各自所在的模块。
     *
     * <p>{@code InprocServer32} 只回答「哪个模块里能问到 DllGetClassObject」，与最终加载的是
     * 微软那份实现还是 wine 内建实现无关 —— 后者由 {@code DllOverrides} 决定。因此原生与
     * 内建两档写的是同一条路径：原生档下这个文件被 {@code wmdecoder.tzst} 覆盖成微软的，
     * 内建档下由 {@code restoreBuiltinDlls} 换回 wine 自带的，指路不需要跟着变。</p>
     *
     * <p>不能指 {@code winegstreamer.dll}：{@code {82D353DF-…}} 与 {@code {2EEB4ADF-…}}
     * 自 wine 9.16 起分别归 {@code wmvdecod} / {@code wmadmod}（上游 {@code 2d92d14de5d}
     * 把 WMV 解码 DMO 从 winegstreamer 搬到了独立模块，WMA 同理），而 winegstreamer 的
     * {@code DllGetClassObject} 只认自己的 {@code wg_*} 系列 GUID，其余一律回
     * {@code CLASS_E_CLASSNOTAVAILABLE}。</p>
     */
    private static final String WMDECODER_WMADMOD_PATH = "C:\\windows\\syswow64\\wmadmod.dll";
    private static final String WMDECODER_WMVDECOD_PATH = "C:\\windows\\syswow64\\wmvdecod.dll";

    /** {@code InprocServer32} 下的线程模型值，以及两个 DMO 类共同的取值。 */
    private static final String INPROC_THREADING_MODEL = "ThreadingModel";
    private static final String INPROC_THREADING_BOTH = "Both";

    /** 服务表所在的键。{@code CurrentControlSet} 是符号链接，真正要写的是它指向的 ControlSet00N。 */
    private static final String CONTROL_SET_KEY = "System\\CurrentControlSet";
    private static final String CONTROL_SET_PREFIX = "System\\ControlSet00";
    private static final String SERVICES_KEY = "Services";
    /**
     * 符号链接键里存目标路径的那个值。
     *
     * <p>wine 把 REG_LINK 的目标写成这个命名值，类型 {@code hex(6)}，内容是 UTF-16LE 的
     * {@code \\Registry\\Machine\\System\\ControlSet001}，不是键的默认值。</p>
     */
    private static final String SYMBOLIC_LINK_VALUE = "SymbolicLinkValue";
    /** 服务启动方式：2 自动、3 手动、4 禁用（与 {@code SERVICE_DISABLED} 一致）。 */
    private static final int SERVICE_START_DISABLED = 4;
    /** 每个服务项下面那个 DWORD 值的名字。 */
    private static final String SERVICE_START_VALUE = "Start";

    /**
     * 「基本」档就要关掉的服务，冒号后是 Wine 建前缀时给的默认 Start。
     *
     * <p>都是与游戏无关却会常驻的组件：计划任务、事件日志、打印、更新、WMI、蓝牙，
     * 以及 RPC / 网络存储这类被游戏拉起来就没再放下的。清单与 winlator 的那份一致，
     * 照着它的实测结果挑的 —— 关掉之后能省下的内存与启动时间比较明显，
     * 而游戏本身要用的（音频、DirectX 相关、驱动）都不在里面。</p>
     */
    private static final String[] SERVICES_CORE = {
            "BITS:3", "Eventlog:2", "HTTP:3", "LanmanServer:3", "NDIS:2", "PlugPlay:2",
            "RpcSs:3", "scardsvr:3", "Schedule:3", "Spooler:3", "StiSvc:3", "TermService:3",
            "Winmgmt:3", "wuauserv:3", "winebth:3"
    };

    /**
     * 只有「激进」档才关的服务。
     *
     * <p>这三个会被别的东西依赖：{@code nsiproxy} 是网络栈的驱动服务，{@code MSIServer} 是
     * 安装 MSI 包用的，{@code FontCache} 是字体缓存。关掉之后装东西、重建字体缓存会失败，
     * 所以单独一档，不跟着「基本」一起关。</p>
     */
    private static final String[] SERVICES_EXTRA = {
            "nsiproxy:2", "MSIServer:3", "FontCache:3"
    };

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
     *     <li>Windows Media 解码器：{@code InprocServer32} 固定指向
     *     {@code wmadmod.dll} / {@code wmvdecod.dll}，两档一致；加载哪一份实现由
     *     {@code DllOverrides} 决定（见 {@link #WMDECODER_WMADMOD_PATH}）。</li>
     * </ul>
     * 仅在该组件的选择发生变化时由启动流程调用，故这里不比较「变化前后」，
     * 而是比较「目标值与现值」，完全一致时不写回。
     * </p>
     *
     * @param systemRegPath system.reg 文件路径
     * @param identifier    组件标识，只处理 {@code directsound} 与 {@code wmdecoder}
     * @param useNative     该组件是否选择原生实现；只对 {@code directsound} 有意义，
     *                      Windows Media 解码器的注册表项与档位无关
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
            changed = applyWmDecoderKeys(registry);

        if (changed)
            new WineRegExporter(registry).export(systemRegPath, WineRegExporter.RegType.System);
    }

    /**
     * 按服务档位改写前缀 {@code system.reg} 里各服务的 {@code Start}。
     *
     * <p>
     * 服务表在 {@code HKLM\System\CurrentControlSet\Services\<名字>} 下面，每个服务一个
     * {@code Start}（DWORD）：2 自动、3 手动、4 禁用。{@code CurrentControlSet} 本身是个
     * 符号链接（指向 {@code ControlSet001}），必须顺着链接写真正的那一支 —— 直接往链接键
     * 底下 {@code createItem} 会把它退化成普通键，整个服务表就废了。
     * </p>
     * <p>
     * 三档的行为见 {@code SettingOptions.ServicesLevel}：正常把每一项写回它的默认值
     * （所以从别的档切回来能恢复），基本关掉 {@link #SERVICES_CORE}，激进连
     * {@link #SERVICES_EXTRA} 一起关。缺的服务（前缀里没有那一项）直接跳过，不新建键：
     * 建一个只有 {@code Start} 的空服务项，wine 起来会当成坏配置。
     * </p>
     * <p>
     * 只在值真的变了时回写文件，每次启动调用都不会产生无谓的写盘。
     * </p>
     *
     * @param systemRegPath system.reg 文件路径
     * @param level         服务档位取值：{@code normal} / {@code essential} / {@code aggressive}
     * @return 是否修改了注册表
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static boolean applyServiceStartTypes(@NonNull Path systemRegPath,
                                                 @NonNull String level)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(systemRegPath))
            return false;

        Registry registry = new WineRegParser().parse(systemRegPath, StandardCharsets.UTF_8);
        RegistryKey servicesKey = resolveServicesKey(registry);
        if (servicesKey == null)
            return false;

        boolean disableCore = "essential".equals(level) || "aggressive".equals(level);
        boolean disableExtra = "aggressive".equals(level);

        boolean changed = applyServiceStartTypes(registry, servicesKey, SERVICES_CORE, disableCore);
        changed |= applyServiceStartTypes(registry, servicesKey, SERVICES_EXTRA, disableExtra);

        if (changed)
            new WineRegExporter(registry).export(systemRegPath, WineRegExporter.RegType.System);
        return changed;
    }

    /**
     * 给一组服务写 {@code Start}。
     *
     * @param registry    已解析的注册表
     * @param servicesKey 服务表所在的键（{@code ...\ControlSet00N\Services}）
     * @param services    {@code 名字:默认值} 形式的清单
     * @param disable     true 表示这一组全部写成禁用，false 表示写回各自的默认值
     * @return 是否修改了注册表
     */
    private static boolean applyServiceStartTypes(@NonNull Registry registry,
                                                  @NonNull RegistryKey servicesKey,
                                                  @NonNull String[] services,
                                                  boolean disable) {
        boolean changed = false;
        for (String service : services) {
            int separator = service.indexOf(':');
            String name = service.substring(0, separator);
            int defaultStart = Integer.parseInt(service.substring(separator + 1));
            RegistryItemContext context = registry.getItemContext(servicesKey.resolve(name));
            if (context == null)
                continue;
            changed |= putDwordIfChanged(context, SERVICE_START_VALUE,
                    disable ? SERVICE_START_DISABLED : defaultStart);
        }
        return changed;
    }

    /**
     * 找到真正装着服务表的 {@code ...\ControlSet00N\Services}。
     *
     * <p>
     * 先从 {@code System\CurrentControlSet} 这个链接键的 {@code SymbolicLinkValue} 里取目标路径
     * （wine 写成 {@code \Registry\Machine\System\ControlSet001}，REG_LINK / UTF-16LE），
     * 取不到再按 {@code ControlSet001..005} 逐个试 —— 链接坏了但分支还在的情况也能写对。
     * </p>
     *
     * @param registry 已解析的注册表
     * @return Services 键；找不到返回 null
     */
    @Nullable
    private static RegistryKey resolveServicesKey(@NonNull Registry registry) {
        RegistryKey current = RegistryKeys.getHkeyLocalMachine().resolve(CONTROL_SET_KEY);
        RegistryItemContext context = registry.getItemContext(current);
        if (context != null) {
            RegistryData link = context.getValue(SYMBOLIC_LINK_VALUE);
            if (link instanceof BaseHexData linkData) {
                String target = normalizeLinkTarget(decodeUtf16Le(linkData.toBytes()));
                if (target != null) {
                    RegistryKey key = RegistryKeys.getHkeyLocalMachine()
                            .resolve(target).resolve(SERVICES_KEY);
                    if (registry.hasItem(key))
                        return key;
                }
            }
        }

        for (int i = 1; i <= 5; i++) {
            RegistryKey key = RegistryKeys.getHkeyLocalMachine()
                    .resolve(CONTROL_SET_PREFIX + i).resolve(SERVICES_KEY);
            if (registry.hasItem(key))
                return key;
        }
        return null;
    }

    /**
     * 把 {@code SymbolicLinkValue} 的原始字节按 UTF-16LE 解成字符串。
     *
     * <p>wine 写这个值时不带结尾的 NUL，但别的实现可能带，所以尾部的一串 {@code \0} 一起去掉。</p>
     *
     * @param bytes REG_LINK 的原始字节
     * @return 解出来的字符串
     */
    @NonNull
    private static String decodeUtf16Le(@NonNull byte[] bytes) {
        String raw = new String(bytes, StandardCharsets.UTF_16LE);
        int length = raw.length();
        while (length > 0 && raw.charAt(length - 1) == '\0')
            length--;
        return raw.substring(0, length);
    }

    /**
     * 把链接目标换成注册表内部的相对键。
     *
     * <p>{@code \Registry\Machine\System\ControlSet001} 去掉根与 {@code Registry\Machine\}
     * 前缀就是 {@code System\ControlSet001}。</p>
     *
     * @param raw 链接键的默认值
     * @return 相对键；认不出来返回 null
     */
    @Nullable
    private static String normalizeLinkTarget(@NonNull String raw) {
        String target = raw.trim();
        while (target.startsWith("\\"))
            target = target.substring(1);

        String machinePrefix = "Registry\\Machine\\";
        if (target.regionMatches(true, 0, machinePrefix, 0, machinePrefix.length()))
            target = target.substring(machinePrefix.length());

        return target.isEmpty() ? null : target;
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
    /**
     * 读 wined3d 三组设置在前缀里的实际值。
     *
     * <p>用来判断这些值有没有被设置页之外的东西改过（用户导入游戏的 {@code .reg}、
     * 手工 regedit 等）。读不到、值类型不对、或前缀里没有对应的键时，对应项按「默认」
     * 返回，与 wined3d 自己的行为一致。</p>
     *
     * @param userRegPath user.reg 文件路径
     * @return 长度 3 的数组：着色器模型上限、强制采样数、FFP 是否走 HLSL（0/1）
     * @throws IOException       如果读取注册表文件失败
     * @throws RegistryException 如果解析注册表失败
     */
    @NonNull
    public static int[] readWined3dSettings(@NonNull Path userRegPath)
            throws IOException, RegistryException {
        int[] values = {0, 0, 0};
        if (!Files.isRegularFile(userRegPath))
            return values;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryItemContext context =
                registry.getItemContext(RegistryKeys.getHkeyCurrentUser().resolve(DIRECT3D_KEY));
        if (context == null)
            return values;

        // 六个 MaxShaderModel* 正常应当一致，取顶点阶段那个作代表；用非 0 的最小值兜底，
        // 避免只写了其中一个阶段的旧配置被读成「不限制」
        values[0] = readDwordOrZero(context, MAX_SHADER_MODEL_KEYS[0]);
        if (values[0] == 0) {
            for (String shaderModelKey : MAX_SHADER_MODEL_KEYS) {
                int value = readDwordOrZero(context, shaderModelKey);
                if (value != 0 && (values[0] == 0 || value < values[0]))
                    values[0] = value;
            }
        }

        values[1] = readDwordOrZero(context, SAMPLE_COUNT);
        values[2] = readDwordOrZero(context, FFP_HLSL) != 0 ? 1 : 0;
        return values;
    }

    /** 读一个 DWORD 值，读不到或类型不符时返回 0。 */
    private static int readDwordOrZero(@NonNull RegistryItemContext context,
                                       @NonNull String name) {
        RegistryData data = context.getValue(name);
        if (data == null || !data.isData(DataType.REG_DWORD))
            return 0;
        return ((DoubleWordData) data).toSignedInt();
    }

    public static void applyDirect3DSettings(@NonNull Path userRegPath,
                                             @Nullable Integer csmt,
                                             @Nullable String renderer,
                                             @Nullable String shaderBackend,
                                             @Nullable Integer videoMemoryMb,
                                             @Nullable Integer strictShaderMath,
                                             @Nullable Integer maxShaderModel,
                                             @Nullable Integer sampleCount,
                                             @Nullable Integer ffpHlsl)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(userRegPath))
            return;
        // wined3d 会拒绝非正的显存值并打一条 ERR，这种情况按「不写」处理
        if (videoMemoryMb != null && videoMemoryMb <= 0)
            videoMemoryMb = null;
        // 0 在这三项里都表示「不限制 / 不强制」，按「不写」处理
        if (maxShaderModel != null && maxShaderModel <= 0)
            maxShaderModel = null;
        if (sampleCount != null && sampleCount <= 0)
            sampleCount = null;

        Registry registry = new WineRegParser().parse(userRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyCurrentUser().resolve(DIRECT3D_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null) {
            // 全是「不写」就没必要凭空建一个空键
            if (csmt == null && renderer == null && shaderBackend == null
                    && videoMemoryMb == null && strictShaderMath == null
                    && maxShaderModel == null && sampleCount == null && ffpHlsl == null)
                return;
            context = registry.createItem(key);
        }

        boolean changed = putDwordOrDelete(context, CSMT, csmt);
        changed |= putStringOrDelete(context, RENDERER, renderer);
        changed |= putStringOrDelete(context, SHADER_BACKEND, shaderBackend);
        changed |= putStringOrDelete(context, VIDEO_MEMORY_SIZE,
                videoMemoryMb == null ? null : String.valueOf(videoMemoryMb));
        changed |= putDwordOrDelete(context, STRICT_SHADER_MATH, strictShaderMath);
        for (String shaderModelKey : MAX_SHADER_MODEL_KEYS)
            changed |= putDwordOrDelete(context, shaderModelKey, maxShaderModel);
        changed |= putDwordOrDelete(context, SAMPLE_COUNT, sampleCount);
        // 强制采样数时一并打开多重采样纹理，否则 SampleCount 只影响交换链，纹理仍不采样
        changed |= putDwordOrDelete(context, MULTISAMPLE_TEXTURES,
                sampleCount == null ? null : Integer.valueOf(1));
        changed |= putDwordOrDelete(context, FFP_HLSL, ffpHlsl);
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
     * 按容器的「虚拟时间」改写前缀 {@code system.reg} 里的墙钟偏移。
     * <p>
     * wine 侧只在启动时读一次 {@code HKLM\Software\Wine\Clock} 的
     * {@code RealtimeOffset}（REG_QWORD，单位秒，可为负）：ntdll 在
     * {@code dlls/ntdll/unix/env.c} 读它并偏移 {@code NtQuerySystemTime}，
     * wineserver 在 {@code server/registry.c} 读同一个值偏移它自己的钟。
     * 两边读同一个键，所以这里只管写一处。键值不存在就是不伪造，wine 用真实时间。
     * </p>
     * <p>
     * 偏移是「启动那一刻算出来的常数」，进程内不再变 —— 恒定偏移才安全，
     * 见 {@code patches/time/patch.sh}。因此每次启动都要重算重写，与
     * {@link #applyServiceStartTypes} 同样必须排在 {@code WineServerUtils.stop()} 之后。
     * </p>
     *
     * @param systemRegPath system.reg 文件路径
     * @param offsetSeconds 墙钟偏移秒数；null 表示不伪造，删掉那个键值
     * @return 是否修改了注册表
     * @throws IOException       如果读写注册表文件失败
     * @throws RegistryException 如果解析或导出注册表失败
     */
    public static boolean applyClockOffset(@NonNull Path systemRegPath,
                                           @Nullable Long offsetSeconds)
            throws IOException, RegistryException {
        if (!Files.isRegularFile(systemRegPath))
            return false;

        Registry registry = new WineRegParser().parse(systemRegPath, StandardCharsets.UTF_8);
        RegistryKey key = RegistryKeys.getHkeyLocalMachine().resolve(CLOCK_KEY);
        RegistryItemContext context = registry.getItemContext(key);
        if (context == null) {
            // 不伪造而键本来就没有：这是最常见的状态，别为它建键写盘
            if (offsetSeconds == null)
                return false;
            context = registry.createItem(key);
        }

        boolean changed = putQwordOrDelete(context, REALTIME_OFFSET, offsetSeconds);
        if (changed)
            new WineRegExporter(registry).export(systemRegPath, WineRegExporter.RegType.System);
        return changed;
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
     * 写入或删除命名 QWORD 值。
     *
     * @param value 为 null 时删除该值；本来就不存在则不动
     * @return 是否修改了注册表
     */
    private static boolean putQwordOrDelete(@NonNull RegistryItemContext context,
                                            @NonNull String name,
                                            @Nullable Long value) {
        if (value == null) {
            if (!context.hasValue(name))
                return false;
            context.deleteValue(name);
            return true;
        }
        return putQwordIfChanged(context, name, value);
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
     * <p>两档写同一条路径，见 {@link #WMDECODER_WMADMOD_PATH} 的说明。</p>
     *
     * @return 是否修改了注册表
     */
    private static boolean applyWmDecoderKeys(@NonNull Registry registry) {
        boolean changed = false;
        changed |= putInprocServerIfChanged(registry,
                RegistryKeys.getHkeyLocalMachine().resolve(WMDECODER_WMADMOD_KEY), WMDECODER_WMADMOD_PATH);
        changed |= putInprocServerIfChanged(registry,
                RegistryKeys.getHkeyLocalMachine().resolve(WMDECODER_WMVDECOD_KEY), WMDECODER_WMVDECOD_PATH);
        return changed;
    }

    /**
     * 写入一条 {@code InprocServer32} 项，与现值一致时不改动。
     *
     * <p>默认值是 dll 路径；同时补上 {@code ThreadingModel = Both}。两个 DMO 类在 wine 的
     * idl 里都是 {@code threading(both)}（{@code dlls/wmvdecod/wmvdecod.idl}、
     * {@code dlls/wmadmod/wmadmod.idl}）。缺这个值时 wine 会按 {@code ThreadingModel_No}
     * 处理（{@code combase/apartment.c:get_threading_model}），从 MTA 创建会改走 host
     * apartment 的编组路径 —— 而 quartz 的 DMO wrapper 正是在图线程里建它的。</p>
     *
     * @return 是否修改了注册表
     */
    private static boolean putInprocServerIfChanged(@NonNull Registry registry,
                                                    @NonNull RegistryKey key,
                                                    @NonNull String value) {
        RegistryItemContext context = registry.getItemContext(key);
        boolean changed = false;
        if (context == null) {
            context = registry.createItem(key);
            changed = true;
        }

        RegistryData data = context.getDefaultValue();
        String current = data != null && data.isData(DataType.REG_SZ)
                ? data.getAsString().getString() : null;
        if (!value.equals(current)) {
            context.setDefaultValue(new StringData(value));
            changed = true;
        }
        changed |= putStringIfChanged(context, INPROC_THREADING_MODEL, INPROC_THREADING_BOTH);
        return changed;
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
     * 只在值真的变了时写入命名 QWORD 值。
     *
     * @return 是否修改了注册表
     */
    private static boolean putQwordIfChanged(@NonNull RegistryItemContext context,
                                             @NonNull String name,
                                             long value) {
        RegistryData data = context.getValue(name);
        if (data != null && data.isData(DataType.REG_QWORD)
                && value == ((QuadWordData) data).toSignedLong())
            return false;
        context.putValue(name, new QuadWordData(value));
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
