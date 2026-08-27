package com.winfusion.feature.setting.provider;

import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DESCRIPTION;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_DETAILS;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_ICON;
import static com.winfusion.feature.setting.model.Constants.FLAG_SHOW_TITLE;

import android.content.Context;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SwitchModel;

import java.util.HashMap;
import java.util.Map;

/**
 * 全局调试设置项提供器。
 * <p>
 * 提供 Wine 调试频道（多选）、Box64 日志级别、是否写入日志文件三项设置。
 * </p>
 */
public class DebugSettingsProvider implements SettingsProvider {

    private static final int FLAG_NORMAL = FLAG_SHOW_ICON | FLAG_SHOW_TITLE | FLAG_SHOW_DESCRIPTION;
    private static final int FLAG_DETAIL = FLAG_NORMAL | FLAG_SHOW_DETAILS;

    private GroupModel root;
    private final Context context;
    private final Config config;
    private final HashMap<String, BaseModel> modelMap = new HashMap<>();

    public DebugSettingsProvider(@NonNull Context context) {
        this.context = context;
        this.config = DebugSettingsConfig.getInstance().getConfig();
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
                        SettingKeys.DebugWineChannels.key(),
                        SettingKeys.DebugBox64Log.key(),
                        SettingKeys.DebugWriteLogFile.key(),
                        SettingKeys.DebugWinebootLog.key()
                )
                .create();
        add(root);

        // debug -> wine debug channels
        add(
                new MultiSelectModel.Builder(SettingKeys.DebugWineChannels.key(), config)
                        .setTitle(R.string.wine_debug)
                        .setDescription(R.string.wine_debug_description)
                        .setFlags(FLAG_DETAIL)
                        .setChoiceNames(WINE_DEBUG_CHANNELS)
                        .setChoiceValues(WINE_DEBUG_CHANNELS)
                        .create()
        );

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
    }

    private void add(@NonNull BaseModel model) {
        if (modelMap.put(model.getLabelKey(), model) != null)
            throw new IllegalArgumentException("Model has already exists: " + model.getLabelKey());
    }

    /**
     * 可选的 Wine 调试频道（WINEDEBUG 通道名）。
     */
    private static final String[] WINE_DEBUG_CHANNELS = {
            "err", "warn", "fixme", "trace", "winediag",
            "heap", "module", "win", "loaddll", "process", "thread", "sync", "timer",
            "resource", "reg", "registry", "environment", "config", "server", "service",
            "winspool", "seh", "rpc", "rpcrt4", "ole", "ole32", "oleaut32",
            "wininet", "urlmon", "crypt", "crypt32", "schannel",
            "winsock", "ws2_32", "dnsapi", "netapi32", "setupapi",
            "msi", "msiexec", "cabinet", "version",
            "gdi", "gdi32", "gdiplus", "user32", "uxtheme", "comctl32", "comdlg32",
            "shell", "shlwapi", "shell32", "font",
            "d3d", "wined3d", "d3d8", "d3d9", "d3d10", "d3d11", "d3d12", "dxgi", "vkd3d",
            "ddraw", "dinput", "dinput8", "dsound", "dmusic", "dplay", "dplayx",
            "winmm", "mmdevapi", "wasapi", "coreaudio",
            "mscoree", "msvcr80", "msvcrt", "ucrtbase", "vcruntime",
            "ntdll", "kernel32", "winedbg", "dbghelp",
            "mshtml", "jscript", "vbscript", "msxml", "xmllite",
            "quartz", "evr", "mf", "mfplat", "mfsvr", "mferror",
            "media", "gstreamer", "winegstreamer", "winepulse", "winealsa", "wineoss",
            "xinput", "hid", "joy", "opengl", "opengl32", "vulkan",
            "wayland", "x11drv", "winex11", "xrandr", "xrender", "xkb",
            "cursor", "input", "touch", "imm", "keyboard", "mouse", "msctf", "textstor",
            "taskbar", "tray", "window", "menu", "dialog", "message", "accel",
            "property", "listbox", "edit", "button", "combobox", "scrollbar", "trackbar",
            "tab", "updown", "hotkey", "tooltip", "toolbar", "statusbar", "header",
            "rebar", "treeview", "listview", "monthcal", "datetime", "animate", "progress"
    };
}
