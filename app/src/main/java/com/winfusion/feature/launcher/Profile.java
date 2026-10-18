package com.winfusion.feature.launcher;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动器的配置类，用于存储启动器在配置阶段的信息。
 */
public class Profile {

    private final LaunchMode mode;
    private final HashMap<String, String> env = new HashMap<>();
    private final SettingWrapper settingWrapper;
    private final Rootfs rootfs = Rootfs.INSTANCE;
    private Container container;
    private Shortcut shortcut;
    private Path wineBinaryPath;
    private Path wineHome;
    /**
     * 本次启动按真实二进制探测到的架构；{@code null} 表示还没探测（见 {@link #isArm64EC()}）。
     */
    private Boolean wineArm64EC;
    private Path box64BinaryPath;
    /**
     * 本次启动要加载的音色库（可能不止一个，按设置里的顺序＝加载顺序）。
     * 空列表表示没有可用的音色库，此时不注入 {@code WINE_MIDI_SOUNDFONT}。
     */
    private final List<Path> soundfontPaths = new ArrayList<>();
    private String execPath;

    public Profile(@NonNull LaunchMode mode, @NonNull String uuid, @NonNull Path filesDir) {

        this.mode = mode;
        switch (mode) {
            case Container -> {
                container = ContainerManager.getInstance().getContainerByUUID(uuid);
                if (container == null)
                    throw new IllegalArgumentException("Invalid container: " + uuid);
                settingWrapper = new SettingWrapper(container.getConfig());
            }
            case Shortcut -> {
                shortcut = ShortcutManager.getInstance().getShortcutByUUID(uuid);
                if (shortcut == null)
                    throw new IllegalArgumentException("Invalid shortcut: " + uuid);
                settingWrapper = new SettingWrapper(shortcut.getConfig());
            }
            default -> {
                settingWrapper = null;
                throw new IllegalArgumentException("Unsupported launch mode: " + mode.name());
            }
        }

        // 记下「上次用的是哪个容器」：容器页据此给那张卡片打标记。写在全局设置里而不是容器
        // 自己的 profile 里 —— 启动链路上改容器配置会和设置页的保存互相踩。
        Container launched = switch (mode) {
            case Container -> container;
            case Shortcut -> shortcut.getContainer();
            case Standalone -> null;
        };
        if (launched != null)
            GlobalSettingsConfig.getInstance().setLastContainerUUID(launched.getUUID());
    }

    /**
     * 设置直接启动的程序路径（DOS 路径）。
     * <p>
     * 设置后从容器启动时会改为运行该程序，而不是默认的 wfm.exe。
     * 用于文件管理器中直接运行 exe。
     * </p>
     *
     * @param execPath DOS 路径，例如 {@code C:\windows\notepad.exe}；空白值视为未设置
     */
    public void setExecPath(@Nullable String execPath) {
        this.execPath = (execPath == null || execPath.isBlank()) ? null : execPath;
    }

    /**
     * 获取直接启动的程序路径（DOS 路径）。
     *
     * @return DOS 路径；未设置时返回 null
     */
    @Nullable
    public String getExecPath() {
        return execPath;
    }

    /**
     * 获取启动器模式。
     * 可能是从容器启动或从快照启动。
     *
     * @return 启动器模式
     */
    @NonNull
    public LaunchMode getMode() {
        return mode;
    }

    /**
     * 获取容器对象。
     *
     * @return 如果启动模式为容器，则返回容器对象，否则返回快照对象持有的容器对象
     */
    @NonNull
    public Container getContainer() {
        return switch (mode) {
            case Container -> container;
            case Shortcut -> shortcut.getContainer();
            case Standalone -> throw new IllegalArgumentException("Not support standalone.");
        };
    }

    /**
     * 获取快照对象。
     *
     * @return 如果启动模式为快照模式，则返回快照对象，否则返回 null
     */
    @Nullable
    public Shortcut getShortcut() {
        return shortcut;
    }

    /**
     * 获取根文件系统对象。
     *
     * @return 根文件系统对象
     */
    @NonNull
    public Rootfs getRootfs() {
        return rootfs;
    }

    /**
     * 获取当前的环境变量。
     *
     * @return 环境变量
     */
    @NonNull
    public Map<String, String> getEnv() {
        return env;
    }

    /**
     * 获取 files 文件夹路径。
     *
     * @return files 路径
     */
    @NonNull
    public Path getFilesDir() {
        return Rootfs.INSTANCE.getFilesDir();
    }

    /**
     * 设置 Wine 可执行文件路径。
     *
     * @param path Wine 可执行文件路径
     */
    public void setWineBinaryPath(@NonNull Path path) {
        wineBinaryPath = path;
    }

    /**
     * 获取 Wine 可执行文件路径。
     *
     * @return Wine 可执行文件路径
     */
    @Nullable
    public Path getWineBinaryPath() {
        return wineBinaryPath;
    }

    /**
     * 设置 Wine 本体目录（lib/wine 所在目录）。
     *
     * @param path Wine 本体目录
     */
    public void setWineHome(@NonNull Path path) {
        wineHome = path;
    }

    /**
     * 获取 Wine 本体目录。
     *
     * @return Wine 本体目录
     */
    @Nullable
    public Path getWineHome() {
        return wineHome;
    }

    /**
     * 设置 Box64 可执行文件路径
     *
     * @param path Box64 可执行文件路径
     */
    public void setBox64BinaryPath(@NonNull Path path) {
        box64BinaryPath = path;
    }

    /**
     * 获取 Box64 的可执行文件路径。
     *
     * @return Box64 的可执行文件路径
     */
    @Nullable
    public Path getBox64BinaryPath() {
        return box64BinaryPath;
    }

    /**
     * 设置本次启动要加载的音色库。
     * <p>
     * 由 {@link com.winfusion.feature.launcher.configure.SoundfontConfigure} 在
     * {@code contents/soundfont} 下逐个校验后回填，这里存的是已经解析好的绝对路径。
     * </p>
     *
     * @param paths 音色库文件路径，按加载顺序
     */
    public void setSoundfontPaths(@NonNull List<Path> paths) {
        soundfontPaths.clear();
        soundfontPaths.addAll(paths);
    }

    /**
     * 获取本次启动要加载的音色库路径。
     *
     * @return 音色库路径列表，可能为空（一个都不可用时）
     */
    @NonNull
    public List<Path> getSoundfontPaths() {
        return soundfontPaths;
    }

    /**
     * 获取设置包装器。
     *
     * @return 设置包装器
     */
    @NonNull
    public SettingWrapper getSettingWrapper() {
        return settingWrapper;
    }

    /**
     * 保存配置到文件。
     */
    public void saveConfig() {
        switch (mode) {
            case Container -> container.saveConfig();
            case Shortcut -> shortcut.saveConfig();
            case Standalone -> throw new IllegalArgumentException("Not support standalone.");
        }
    }

    /**
     * 设置本次启动探测到的 Wine 二进制架构。
     * <p>
     * 由 {@link WineBinaryUtils#resolve(Profile)} 在启动链最前面写入 —— box64 与 FEX
     * 两条路的分派都要读它，因此必须在两者之前完成。
     * </p>
     *
     * @param arm64EC 二进制为 aarch64（true）还是 x86_64（false）
     */
    public void setWineArm64EC(boolean arm64EC) {
        wineArm64EC = arm64EC;
    }

    /**
     * 获取本次启动探测到的架构。
     *
     * @return 探测到的架构；尚未探测时为 {@code null}
     */
    @Nullable
    public Boolean getWineArm64EC() {
        return wineArm64EC;
    }

    /**
     * 判断当前容器/快捷方式使用的是否为 ARM64EC Wine，即「wine 二进制运行在 aarch64 上」。
     * <p>
     * ARM64EC Wine 原生运行在 aarch64 上，通过 ARM64EC ABI 转译 x86_64 PE 模块，
     * 因此不需要 Box64 包装，其 unix 侧位于 {@code lib/wine/aarch64-unix}。
     * </p>
     * <p>
     * <b>以二进制的 ELF 架构为准</b>。还没探测过时这里会<b>自己探测一次</b>
     * （{@link WineBinaryUtils#ensureArchResolved(Profile)}，读 20 字节 ELF 头并缓存到本对象），
     * 因此调用方<b>不需要</b>关心「{@link WineBinaryUtils#resolve(Profile)} 有没有先跑过」；
     * 只有二进制还不在磁盘上（尚未安装）或读不出架构时，才退回版本号标签。
     * </p>
     *
     * @return 该容器的 wine 是否按 aarch64 运行；探不到二进制时按版本标识判断
     * （内置包看 {@code _arm64ec} 后缀，wfp 包看 {@code info.json} 的 arch 字段）
     */
    public boolean isArm64EC() {
        if (wineArm64EC != null)
            return wineArm64EC;

        WineBinaryUtils.ensureArchResolved(this);
        if (wineArm64EC != null)
            return wineArm64EC;
        return isArm64ECWineVersion(settingWrapper.getContainerWineVersion());
    }

    /**
     * 判断给定 Wine 版本标识是否为 ARM64EC 版本。
     * <p>
     * 内置包按版本后缀 {@code _arm64ec} 判断；wfp 包按 info.json 的 arch 字段判断。
     * </p>
     *
     * @param version Wine 版本标识（内置包名或 wfp 的 name）
     * @return 如果该版本是 ARM64EC 则返回 true
     */
    public static boolean isArm64ECWineVersion(@NonNull String version) {
        // 内置包：版本列表写死，直接按后缀判断
        if (BuiltinManager.getCandidateVersions("wine").contains(version))
            return version.endsWith("_arm64ec");
        // wfp 包：读 info.json 的 arch 字段
        Wfp wfp = ContentManager.getInstance().loadWfp(version, WfpType.Wine);
        return wfp != null && "arm64ec".equals(wfp.getArch());
    }
}
