package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.content.Context;
import android.os.Bundle;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.gst.GstToolsActivity;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.midi.MidiTestActivity;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SwitchModel;
import com.winfusion.feature.setting.model.action.ActivityAction;
import com.winfusion.feature.setting.model.action.ExecuteAction;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 全局调试设置项提供器。
 * <p>
 * 页面按 MD3 的分组列表写法切成三块，每块前面一行分组标题，块内每行一张卡片：
 * </p>
 * <ul>
 *   <li>日志：总开关、Wine 调试频道、Box64 日志级别、DXVK 日志等级、WSI 日志等级、
 *   写日志文件、wineboot 日志；</li>
 *   <li>工具：GStreamer 工具、MIDI 测试（跳转页面）；</li>
 *   <li>维护：重装 Rootfs、重装字体与光标主题、导入 tar 包、重装 wine、重新解包 Box64、
 *   重新解包 Mesa 驱动、重新解包容器组件（都是就地执行）。</li>
 * </ul>
 * <p>
 * 日志那一组由总开关统管：总开关关掉时，组内各项置灰不可改（{@code BaseModel#setDisabled}）。
 * 维护那组全是会动到 rootfs 的动作，放在最下面，免得滑动时误触。
 * </p>
 */
public class DebugSettingsProvider implements SettingsProvider {

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE | FLAG_SHOW_DESCRIPTION;
    private static final int FLAG_DETAIL = FLAG_NORMAL | FLAG_SHOW_DETAILS;

    /**
     * 受日志总开关管辖的项。总开关关掉时这些项置灰不可改 —— 它们的值会原样留着，
     * 只是启动时不再生效，重新打开总开关就恢复原来的设置。
     */
    private static final String[] LOG_ITEM_KEYS = {
            SettingKeys.DebugWineChannels.key(),
            SettingKeys.DebugBox64Log.key(),
            SettingKeys.DebugDxvkLog.key(),
            SettingKeys.DebugWsiLog.key(),
            SettingKeys.DebugWriteLogFile.key(),
            SettingKeys.DebugWinebootLog.key()
    };

    private GroupModel root;
    private final Context context;
    private final Config config;
    private final Runnable rootfsReinstallRequest;
    private final Runnable rootfsExtraReinstallRequest;
    private final Runnable archiveImportRequest;
    private final Runnable wineReinstallRequest;
    private final Consumer<String> builtinReinstallRequest;
    private final Runnable reextractWinComponentsRequest;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    /**
     * 构造函数。
     *
     * @param context                     上下文对象
     * @param rootfsReinstallRequest      点击“重装 Rootfs”时要执行的逻辑，
     *                                    由界面层负责确认与进度展示
     * @param rootfsExtraReinstallRequest 点击“重装字体与光标主题”时要执行的逻辑，
     *                                    只重解内置补充包，同样由界面层确认与展示进度
     * @param archiveImportRequest        点击“导入 tar 包”时要执行的逻辑，
     *                                    由界面层先让用户选文件、确认后再解压
     * @param wineReinstallRequest        点击“重装 wine”时要执行的逻辑，同样由界面层负责确认与进度展示
     * @param builtinReinstallRequest     点击“重新解包 Box64 / Mesa 驱动”时要执行的逻辑，
     *                                    参数为组件标识（{@code BuiltinManager.COMPONENT_*}），
     *                                    确认与进度同样由界面层负责
     * @param reextractWinComponentsRequest 点击“重新解包容器组件”时要执行的逻辑，由界面层先让用户选容器
     */
    public DebugSettingsProvider(@NonNull Context context,
                                 @NonNull Runnable rootfsReinstallRequest,
                                 @NonNull Runnable rootfsExtraReinstallRequest,
                                 @NonNull Runnable archiveImportRequest,
                                 @NonNull Runnable wineReinstallRequest,
                                 @NonNull Consumer<String> builtinReinstallRequest,
                                 @NonNull Runnable reextractWinComponentsRequest) {
        this.context = context;
        this.config = DebugSettingsConfig.getInstance().getConfig();
        this.rootfsReinstallRequest = rootfsReinstallRequest;
        this.rootfsExtraReinstallRequest = rootfsExtraReinstallRequest;
        this.archiveImportRequest = archiveImportRequest;
        this.wineReinstallRequest = wineReinstallRequest;
        this.builtinReinstallRequest = builtinReinstallRequest;
        this.reextractWinComponentsRequest = reextractWinComponentsRequest;
        build();
    }

    @NonNull
    @Override
    public GroupModel root() {
        return root;
    }

    @NonNull
    @Override
    public Map<String, BaseModel> models() {
        return modelMap;
    }

    private void build() {
        root = new GroupModel.Builder(SettingKeys.Debug.key())
                .setTitle(R.string.debug_settings)
                .setChildrenKeys(
                        SettingKeys.LabelDebugLogging.key(),
                        SettingKeys.DebugLogEnabled.key(),
                        SettingKeys.DebugWineChannels.key(),
                        SettingKeys.DebugBox64Log.key(),
                        SettingKeys.DebugDxvkLog.key(),
                        SettingKeys.DebugWsiLog.key(),
                        SettingKeys.DebugWriteLogFile.key(),
                        SettingKeys.DebugWinebootLog.key(),
                        SettingKeys.LabelDebugTools.key(),
                        SettingKeys.DebugGstTools.key(),
                        SettingKeys.DebugMidiTest.key(),
                        SettingKeys.LabelDebugMaintenance.key(),
                        SettingKeys.DebugReinstallRootfs.key(),
                        SettingKeys.DebugReinstallRootfsExtra.key(),
                        SettingKeys.DebugImportArchive.key(),
                        SettingKeys.DebugReinstallWine.key(),
                        SettingKeys.DebugReinstallBox64.key(),
                        SettingKeys.DebugReinstallMesa.key(),
                        SettingKeys.DebugReextractWinComponents.key()
                )
                .create();
        add(root);

        // debug -> 分组标题
        add(new LabelModel.Builder(SettingKeys.LabelDebugLogging.key(),
                R.string.section_debug_logging).create());
        add(new LabelModel.Builder(SettingKeys.LabelDebugTools.key(),
                R.string.section_debug_tools).create());
        add(new LabelModel.Builder(SettingKeys.LabelDebugMaintenance.key(),
                R.string.section_debug_maintenance).create());

        // debug -> 日志总开关。它决定同组其余各项能不能改，见 applyLogEnabledState()
        SwitchModel logEnabled = new SwitchModel.Builder(SettingKeys.DebugLogEnabled.key(), config)
                .setTitle(R.string.log_enabled)
                .setDescription(R.string.log_enabled_description)
                .setFlags(FLAG_NORMAL)
                .create();
        // 具体注入哪些变量、值会不会丢，收进详情：列表上只留「关闭后同组各项置灰」这一句。
        logEnabled.setDetailId(R.string.log_enabled_detail);
        logEnabled.setAfterValueChange(() ->
                applyLogEnabledState(logEnabled.getValue().getAsBool()));
        add(logEnabled);

        // debug -> wine debug channels
        MultiSelectModel wineChannels = new MultiSelectModel.Builder(
                SettingKeys.DebugWineChannels.key(), config)
                .setTitle(R.string.wine_debug)
                .setDescription(R.string.wine_debug_description)
                .setFlags(FLAG_DETAIL)
                .setChoiceNames(WINE_DEBUG_CHANNELS)
                .setChoiceValues(WINE_DEBUG_CHANNELS)
                // 静态表装不下 wine 的全部写法：relay 要带过滤器，新版还会删频道。
                // 允许自定义后，表里没有的串也能加进去。
                .setCustomValueAllowed(true)
                .create();
        // 频道选空会怎样、-all 与 +all 的代价，收进详情。
        wineChannels.setDetailId(R.string.wine_debug_detail);
        add(wineChannels);

        // debug -> box64 log level
        add(
                new SingleChoiceModel.Builder(SettingKeys.DebugBox64Log.key(), config)
                        .setTitle(R.string.box64_log)
                        .setDescription(R.string.box64_log_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.box64LogLevelNames)
                        .setChoiceValuesId(R.array.box64LogLevelValues)
                        .create()
        );

        // debug -> dxvk log level
        add(
                new SingleChoiceModel.Builder(SettingKeys.DebugDxvkLog.key(), config)
                        .setTitle(R.string.dxvk_log)
                        .setDescription(R.string.dxvk_log_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNamesId(R.array.dxvkLogLevelNames)
                        .setChoiceValuesId(R.array.dxvkLogLevelValues)
                        .create()
        );

        // debug -> winfusion wsi log level
        SingleChoiceModel wsiLog = new SingleChoiceModel.Builder(SettingKeys.DebugWsiLog.key(), config)
                .setTitle(R.string.wsi_log)
                .setDescription(R.string.wsi_log_description)
                .setFlags(FLAG_DETAIL)
                .setChoiceNamesId(R.array.wsiLogLevelNames)
                .setChoiceValuesId(R.array.wsiLogLevelValues)
                .create();
        // 四档各含什么、trace 的代价，收进详情：列表上只留「谁读这个变量」。
        wsiLog.setDetailId(R.string.wsi_log_detail);
        add(wsiLog);

        // debug -> write log to file
        add(
                new SwitchModel.Builder(SettingKeys.DebugWriteLogFile.key(), config)
                        .setTitle(R.string.write_log_file)
                        .setDescription(R.string.write_log_file_description)
                        .setFlags(FLAG_NORMAL)
                        .create()
        );

        // debug -> wineboot log
        add(
                new SwitchModel.Builder(SettingKeys.DebugWinebootLog.key(), config)
                        .setTitle(R.string.wineboot_log)
                        .setDescription(R.string.wineboot_log_description)
                        .setFlags(FLAG_NORMAL)
                        .create()
        );

        // debug -> reinstall rootfs
        // 纯动作项：点击即在当前页执行，不跳转、不落配置（详见 ExecuteAction）。
        add(
                new ActionModel.Builder(SettingKeys.DebugReinstallRootfs.key())
                        .setTitle(R.string.reinstall_rootfs)
                        .setDescription(R.string.reinstall_rootfs_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(rootfsReinstallRequest))
                        .create()
        );

        // debug -> reinstall rootfs-extra（字体与光标主题）
        // 同为纯动作项，但只重解内置补充包：整包重装会连 rootfs/opt/wine 一起重解，
        // 而"字体和光标主题被删了"不需要付那个代价。
        ActionModel rootfsExtraReinstall = new ActionModel.Builder(
                SettingKeys.DebugReinstallRootfsExtra.key())
                .setTitle(R.string.reinstall_rootfs_extra)
                .setDescription(R.string.reinstall_rootfs_extra_description)
                .setFlags(FLAG_DETAIL)
                .setActions(new ExecuteAction(rootfsExtraReinstallRequest))
                .create();
        // 落点、会不会动到用户自己导的主题、前缀字体何时补回来，收进详情。
        rootfsExtraReinstall.setDetailId(R.string.reinstall_rootfs_extra_detail);
        add(rootfsExtraReinstall);

        // debug -> import a tar produced by the build system
        // 与“重装 Rootfs”同类的纯动作项，只是包来自用户选择的文件：把构建系统
        // pkgs/ 下的包直接解到 rootfs 上，省掉“重打 rootfs.tzst 再整包重装”这一圈。
        add(
                new ActionModel.Builder(SettingKeys.DebugImportArchive.key())
                        .setTitle(R.string.import_archive)
                        .setDescription(R.string.import_archive_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(archiveImportRequest))
                        .create()
        );

        // debug -> reinstall wine
        // 与「重装 Rootfs」同类的纯动作项：只删 rootfs/opt/wine/<版本> 再解压，
        // 不动 rootfs 本体与容器，用于「wine 改了但版本号没变」时手动换掉旧产物。
        add(
                new ActionModel.Builder(SettingKeys.DebugReinstallWine.key())
                        .setTitle(R.string.reinstall_wine)
                        .setDescription(R.string.reinstall_wine_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(wineReinstallRequest))
                        .create()
        );

        // debug -> reinstall box64
        // 与「重装 wine」同类的纯动作项：清掉 box64 的版本记录，让 ensureBox64 把旧产物
        // 删掉重解压一遍。box64 在设备上只有一份目录，按「版本记录一致就跳过」判定，
        // 内置包改了内容而版本号没变时旧产物不会被替换，只能由这里手动触发。
        add(
                new ActionModel.Builder(SettingKeys.DebugReinstallBox64.key())
                        .setTitle(R.string.reinstall_box64)
                        .setDescription(R.string.reinstall_box64_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(() ->
                                builtinReinstallRequest.accept(BuiltinManager.COMPONENT_BOX64)))
                        .create()
        );

        // debug -> reinstall mesa
        // 同上，mesa 还牵涉 rootfs/opt/mesa 这条软链，由 ensureMesa 一并重建。
        add(
                new ActionModel.Builder(SettingKeys.DebugReinstallMesa.key())
                        .setTitle(R.string.reinstall_mesa)
                        .setDescription(R.string.reinstall_mesa_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(() ->
                                builtinReinstallRequest.accept(BuiltinManager.COMPONENT_MESA)))
                        .create()
        );

        // debug -> re-extract win components
        // 与「重装 wine」同类的纯动作项：强制忽略前缀里的 .wincomponents 记录，
        // 按当前选择把目标容器的原生组件重装一遍。用于组件包内容改了但标识没变
        // （例如原生库换了实现）时 —— 那种情况下正常启动会因「选择与记录一致」整段跳过。
        // 目标是哪个容器由界面层先弹选择框决定，这里只负责发起。
        add(
                new ActionModel.Builder(SettingKeys.DebugReextractWinComponents.key())
                        .setTitle(R.string.reextract_win_components)
                        .setDescription(R.string.reextract_win_components_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ExecuteAction(reextractWinComponentsRequest))
                        .create()
        );

        // debug -> gstreamer tools
        // 跳转到独立页面：需要一份可搜索的插件列表与多选，设置页的模型表达不了。
        add(
                new ActionModel.Builder(SettingKeys.DebugGstTools.key())
                        .setTitle(R.string.gst_tools)
                        .setDescription(R.string.gst_tools_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ActivityAction(new Bundle(), GstToolsActivity.class))
                        .create()
        );

        // debug -> midi test
        // 与 GStreamer 工具同理：要一块能按的钢琴键盘，设置页的模型表达不了。
        add(
                new ActionModel.Builder(SettingKeys.DebugMidiTest.key())
                        .setTitle(R.string.midi_test)
                        .setDescription(R.string.midi_test_description)
                        .setFlags(FLAG_NORMAL)
                        .setActions(new ActivityAction(new Bundle(), MidiTestActivity.class))
                        .create()
        );

        // 组装完成后再按总开关的当前值算一遍禁用态：这里的模型是整页共用的唯一实例，
        // 先算好，等列表绑定时读到的就是对的。
        applyLogEnabledState(logEnabled.getValue().getAsBool());
    }

    /**
     * 按日志总开关刷新同组各项的禁用态。
     * <p>
     * 被禁用的项只是「暂时改不了」，值原样保留：重新打开总开关，之前的频道选择与
     * 级别设置都还在。这也是为什么用禁用而不是隐藏 —— 隐藏会让人以为设置被清掉了。
     * </p>
     *
     * @param enabled 总开关是否为开
     */
    private void applyLogEnabledState(boolean enabled) {
        for (String key : LOG_ITEM_KEYS) {
            BaseModel item = modelMap.get(key);
            if (item != null)
                item.setDisabled(!enabled);
        }
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }

    /**
     * 可选的 Wine 调试频道（WINEDEBUG 通道名）。
     * <p>
     * 列表来源：Wine 的 wine_debug_channels.json 全量频道，
     * 并对照 wine-bionic 源码（WINE_DEFAULT/WINE_DECLARE_DEBUG_CHANNEL）补齐
     * 实际存在的频道（含 esync、wfhelper 等自有频道），剔除无效频道名。
     * err/warn/fixme 为调试类别而非频道，保留以便按级别输出；不含 trace（全局 trace 等同 +all）。
     * wfhelper 是 winfusionhelper.exe 的频道名：wine 的频道名长度上限是 14 字符
     * （__wine_debug_channel.name 为 char[15]，带编译期断言），装不下程序名本身。
     * winegstreamer 没有独立的 WINEDEBUG 频道，它的日志走 quartz / mfplat / wmvcore /
     * wmadec / winediag；GStreamer 自身的 WINE 类别由 GST_DEBUG 控制，不在这里选。
     * </p>
     */
    private static final String[] WINE_DEBUG_CHANNELS = {
            "err", "warn", "fixme", "loaddll",
            "accel", "acledit", "aclui", "actctx", "activeds", "actxprxy", "adpcm", "adsldp",
            "aaudio", "advapi", "advpack", "alsa", "amsi", "android", "animate", "appbar", "apphelp",
            "appwizcpl", "appx", "arp", "asmshader", "aspi", "aspnet_regiis", "atl", "atlthunk",
            "atmlib", "atom", "attrib", "authz", "avicap", "avifile", "avrt",
            "bcrypt", "bidi", "bitblt", "bitmap", "bluetooth", "bluetoothapis", "browseui", "button",
            "bytecodewriter", "cabarc", "cabinet", "cacls", "capi", "capture", "cards", "cdosys",
            "cdrom", "certutil", "chain", "chcp", "class", "clipboard", "clipping", "clusapi",
            "cmd", "combase", "combo", "comboex", "comm", "commctrl", "commdlg", "compstui",
            "comsvcs", "concrt", "connect", "connectivity", "console", "context", "coreaudio", "cred",
            "credentials", "credui", "crypt", "cryptasn", "cryptdlg", "cryptext", "cryptnet", "crypto",
            "cryptui", "ctapi32", "cursor", "d2d", "d3d", "d3d10", "d3d10core",
            "d3d11", "d3d12", "d3d8", "d3d9", "d3d_bytecode", "d3d_decl", "d3d_perf", "d3d_shader",
            "d3d_sync", "d3dcompiler", "d3drm", "d3dx", "d3dxof", "d3dxof_dump", "d3dxof_parsing", "data",
            "dataexchange", "datetime", "davclnt", "dbus", "dbgeng", "dbghelp", "dbghelp_coff", "dbghelp_dwarf", "dbghelp_macho",
            "dbghelp_msc", "dbghelp_pdb", "dbghelp_stabs", "dbghelp_symt", "dc", "dciman", "dcomp", "ddeml",
            "ddraw", "ddrawex", "debug_buffer", "debugstr", "deskcpl", "devenum", "dhcpcsvc", "dhtmled",
            "dialog", "diasymreader", "dib", "difxapi", "dinput", "dism", "display", "dll",
            "dllhost", "dmband", "dmcompos", "dmfile", "dmfileraw", "dmime", "dmloader", "dmo",
            "dmobj", "dmscript", "dmstyle", "dmsynth", "dmusic", "dmusic32", "dnsapi", "dosmem",
            "dpa", "dplay", "dplaysvr", "dpnet", "dpnhpast", "dpnhupnp", "dpnsvr", "dpvoice",
            "dpvsetup", "driver", "dsa", "dsdmo", "dsound", "dsound3d", "dsquery",
            "dssenh", "dsuiext", "dswave", "dwmapi", "dwrite", "dwrite_file", "dx8vb", "dxcore",
            "dxdiag", "dxgi", "dxgkrnl", "dxgmms1", "dxtrans", "dxva2", "eax", "edit", "eject", "enhmetafile", "enumeration",
            "environ", "esync", "event", "eventlog", "evr", "exec",
            "explorer", "explorerframe", "extrac32", "faultrep", "fc", "file", "find", "findstr",
            "fixup", "fltlib", "fltmgr", "fluidsynth", "font", "fontcache", "fontsub", "fps",
            "frametime", "fsutil", "fusion", "fwpuclnt", "g711", "gamebar", "gameux", "gamingtcui",
            "gdi", "gdiplus", "gecko", "geolocator", "gl_compat", "global", "globalmem",
            "glu", "graphics", "gsm", "handle", "header", "heap", "hid", "hlink",
            "hnetcfg", "hook", "hostname", "hotkey", "htmlhelp", "http", "hvsi", "icacls",
            "iccvid", "icm", "icmui", "icon", "ieframe", "iertutil", "image", "imagehlp",
            "imagelist", "imm", "imports", "inetcomm", "inetcpl", "inetmib1", "infosoft", "inkobj",
            "input", "inseng", "int", "int21", "int31", "io", "ipaddress", "iphlpapi",
            "ir50_32", "itss", "joycpl", "jpeg", "jscript", "jscript_disas", "jsproxy", "kerberos",
            "kernelbase", "key", "keyboard", "klist", "ksecdd", "lanman", "listbox", "listview",
            "loadperf", "local", "locale", "localspl", "localui", "macdrv", "magnification",
            "makecab", "manipulation", "mapi", "mci", "mciavi", "mcicda", "mcimidi", "mciqtz",
            "mciwave", "mdi", "media", "mediacontrol", "menu", "menubuilder", "message",
            "messaging", "metafile", "mfplat", "mgmtapi", "midi", "mlang", "mmc",
            "mmdevapi", "mmio", "mmsys", "mmtime", "model", "module", "mofcomp", "monthcal",
            "mountmgr", "mp3dmod", "mpeg3", "mpr", "mprapi", "msacm", "msado15", "msasn1",
            "mscms", "mscoree", "msctf", "msctfmonitor", "msdasql", "msdmo", "msdrm", "msftedit",
            "msg", "msgbox", "mshtml", "msi", "msidb", "msident", "msiexec", "msimg32",
            "msimtf", "msinfo", "msisip", "msisys", "msnet", "msopc", "mspatcha",
            "msrle32", "msscript", "mssign", "mstask", "msttsengine", "msvcirt", "msvcm", "msvcp",
            "msvcrt", "msvidc32", "msvideo", "mswsock", "msxml", "nativefont", "ncrypt", "nddeapi",
            "ndis", "net", "netapi32", "netbios", "netcfgx", "netio", "netprofm", "netsh",
            "netstat", "netutils", "ngen", "ninput", "nls", "nsi", "nstc",
            "ntdll", "ntdsapi", "ntlm", "ntoskrnl", "ntprint", "objsel", "odbc", "ole",
            "oleacc", "oledb", "oledlg", "olemalloc", "olepicture", "oleview", "onlineid", "opencl",
            "opengl", "oss", "packager", "pager", "palette", "parsed_shader", "path", "pdh",
            "perception", "pid", "pidgen", "pidl", "ping", "plugplay", "pnputil",
            "powermgnt", "powershell", "powrprof", "print", "printui", "prntvpt", "process", "profile",
            "progress", "propsheet", "propsys", "psdrv", "pstores", "pulse", "qmgr", "quartz",
            "query", "qwave", "ras", "rasdlg", "rawinput", "rebar", "recyclebin", "reg",
            "regasm", "regedit", "regini", "region", "regsvcs", "regsvr32", "relay", "resource",
            "richedit", "richedit_check", "richedit_lists", "richedit_style", "robocopy", "rometadata", "rpc", "rpcss",
            "rstrtmgr", "rtutils", "rundll", "rundll32", "sapi", "sc", "schannel", "schedsvc",
            "schtasks", "scrobj", "scroll", "scrrun", "scsiport", "sdbinst", "secur32", "security",
            "seh", "selector", "sensapi", "server", "service", "setupapi", "setx", "sfc",
            "shcore", "shdocvw", "shell", "shlctrl", "shutdown", "slc", "smbios", "snmpapi",
            "snoop", "sort", "sound", "speech", "spoolss", "spoolsv", "sspicli", "start",
            "static", "statusbar", "sti", "storage", "stress", "string", "subst", "svchost",
            "svcmodelreg", "sxs", "sync", "synchronous", "syscall", "syslevel", "syslink", "system",
            "systemid", "systeminfo", "systray", "t2embed", "tab", "tape", "tapi", "task",
            "taskdialog", "taskkill", "tasklist", "taskschd", "tbs", "tdh", "tdi", "termsv",
            "text", "theme_scroll", "thread", "threadname", "threadpool", "thunk", "tiff", "timestamp",
            "toolbar", "toolhelp", "tooltips", "trackbar", "traffic", "treeview", "twain", "twinapi",
            "typelib", "ui", "uianimation", "uiautomation", "uiribbon", "uninstaller", "uniscribe",
            "unwind", "updown", "updspapi", "url", "urlmon", "usb", "usbd", "user", "userenv",
            "uxtheme", "variant", "vbscript", "vbscript_disas", "vcomp", "vcruntime", "vdmdbg",
            "ver", "virtdisk", "virtual", "virtual_ranges", "vkd3d", "volume", "vssapi", "vulkan", "vxd",
            "wavemap", "waylanddrv", "wbemdisp", "wbemprox", "web", "webservices", "websocket",
            "wer", "wevtapi", "wevtutil", "wfhelper", "wgl", "where", "whoami", "wia",
            "wimgapi", "win", "win32k", "wincodecs", "wineboot", "winebrowser", "winebth", "winecfg", "winedbg", "winediag",
            "winemapi", "winemine", "winemsibuilder", "wineusb", "winevdm", "wing",
            "winhelp", "winhttp", "wininet", "winmgmt", "winmm", "winprint", "winscard", "winsock",
            "winspool", "winsta", "winstation", "winstring", "wintab", "wintab32", "wintrust", "wintypes",
            "winusb", "wlanapi", "wldap32", "wldp", "wmadec", "wmi", "wmic", "wmiutils",
            "wmp", "wmplayer", "wmvcore", "wnet", "wofutil", "wordpad", "wow", "wpc",
            "wpcap", "wscript", "wsdapi", "wshom", "wsnmp32", "wtsapi", "wuapi", "wuauserv",
            "wusa", "x11drv", "xaml", "xaudio2", "xcopy", "xdnd", "xim", "xinput",
            "xmlhttp", "xmllite", "xolehlp", "xrandr", "xrender", "xtajit", "xvidmode",
};
}
