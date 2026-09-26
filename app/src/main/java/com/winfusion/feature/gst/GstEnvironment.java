package com.winfusion.feature.gst;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;

import com.winfusion.core.fs.ToolHome;
import com.winfusion.feature.manager.Rootfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * rootfs 内 GStreamer 工具的运行环境。
 * <p>
 * 与容器环境（{@code RootfsConfigure}）有四处刻意的差异：
 * </p>
 * <ul>
 *   <li>{@code HOME} 指向 App 私有目录下的共享临时 home（{@link ToolHome}），而不是容器主目录。
 *       GStreamer 只把这里当作注册表缓存的落脚点，用独立目录可以让工具与容器的
 *       {@code winegstreamer} 各自持有一份缓存，互不干扰、也绝不碰用户数据。
 *       MIDI 测试页的 PulseAudio 后端用的是同一个目录，于是「临时文件清干净」只有一个入口。</li>
 *   <li>{@code GST_REGISTRY_1_0} 显式指定注册表文件。查 libgstreamer 源码
 *       （{@code gstregistry.c} 的 {@code ensure_current_registry()}）可知路径优先取
 *       {@code GST_REGISTRY_1_0}，其次 {@code GST_REGISTRY}，最后才回落到
 *       {@code $XDG_CACHE_HOME/gstreamer-1.0/registry.<arch>.bin}。显式指定后
 *       即使设备上 glib 的 XDG 目录推导行为有差异，缓存位置也是确定的。</li>
 *   <li>{@code GST_PLUGIN_SCANNER_1_0} 显式指向 rootfs 里的插件扫描器，
 *       避免依赖编译期写死的 prefix。</li>
 *   <li>{@code LANG}/{@code LC_ALL} 固定为 {@code C}。容器里这两个变量按用户选择的
 *       区域设置（服务 Wine），而工具页需要稳定可解析的英文输出——
 *       {@code GstInspectParser} 依赖 {@code Total count:} 这样的英文前缀，
 *       且根因正是 bionic 无法真正转区，索性在此钉死。</li>
 * </ul>
 */
public final class GstEnvironment {

    /** 注册表缓存文件名，供 {@code GST_REGISTRY_1_0} 使用。 */
    private static final String REGISTRY_FILE_NAME = "registry.aarch64.bin";

    private static final String INSPECT_BINARY_NAME = "gst-inspect-1.0";
    private static final String LAUNCH_BINARY_NAME = "gst-launch-1.0";
    private static final String PLUGIN_DIR_RELATIVE_PATH = "usr/lib/gstreamer-1.0";
    private static final String BIN_DIR_RELATIVE_PATH = "usr/bin";
    private static final String SCANNER_RELATIVE_PATH = "usr/libexec/gstreamer-1.0/gst-plugin-scanner";

    private GstEnvironment() {
    }

    /**
     * 获取 GStreamer 工具的 HOME 目录（不保证已存在，使用前调用 {@link #ensureHome}）。
     * <p>
     * 就是 rootfs 工具共用的那个临时 home（{@link ToolHome#getDir}），不是 gst 专属目录。
     * </p>
     */
    @NonNull
    public static Path getHomeDir(@NonNull Context context) {
        return ToolHome.getDir(context);
    }

    /**
     * 获取注册表缓存文件路径。
     */
    @NonNull
    public static Path getRegistryFile(@NonNull Context context) {
        return getHomeDir(context).resolve(REGISTRY_FILE_NAME);
    }

    /**
     * 获取 rootfs 内的插件目录。
     */
    @NonNull
    public static Path getPluginDir() {
        return Rootfs.INSTANCE.getRootfsDir().resolve(PLUGIN_DIR_RELATIVE_PATH);
    }

    /**
     * 获取 rootfs 内的 gst-inspect-1.0 路径。
     */
    @NonNull
    public static Path getInspectBinary() {
        return Rootfs.INSTANCE.getRootfsDir().resolve(BIN_DIR_RELATIVE_PATH)
                .resolve(INSPECT_BINARY_NAME);
    }

    /**
     * 获取 rootfs 内的 gst-launch-1.0 路径。
     */
    @NonNull
    public static Path getLaunchBinary() {
        return Rootfs.INSTANCE.getRootfsDir().resolve(BIN_DIR_RELATIVE_PATH)
                .resolve(LAUNCH_BINARY_NAME);
    }

    /**
     * 获取 rootfs 内的插件扫描器路径。
     */
    @NonNull
    public static Path getPluginScanner() {
        return Rootfs.INSTANCE.getRootfsDir().resolve(SCANNER_RELATIVE_PATH);
    }

    /**
     * 判断 rootfs 中的 GStreamer 工具是否可用。
     * <p>
     * rootfs 未安装时这些路径都不存在，调用方据此给出「先启动一次容器」的提示。
     * </p>
     */
    public static boolean isAvailable() {
        return Files.isExecutable(getInspectBinary()) && Files.isDirectory(getPluginDir());
    }

    /**
     * 创建 HOME 目录（幂等）。
     *
     * @throws IOException 目录创建失败
     */
    public static void ensureHome(@NonNull Context context) throws IOException {
        ToolHome.ensure(context);
    }

    /**
     * 构造运行 GStreamer 工具所需的环境变量。
     * <p>
     * 只写入需要覆盖/新增的变量，其余继承 App 进程自身（与
     * {@code ShellExecutor} 的 {@code putEnv} 语义一致）。
     * </p>
     *
     * @throws IOException HOME 目录创建失败
     */
    @NonNull
    public static Map<String, String> buildEnv(@NonNull Context context) throws IOException {
        return buildEnv(context, Collections.emptyMap());
    }

    /**
     * 构造环境变量，并追加调用方自己的项。
     * <p>
     * 自检用它注入 {@code GST_DEBUG} / {@code GST_PLUGIN_FEATURE_RANK}。
     * 值为空的项会被跳过（空串会让 gst 收到一个无意义的取值）；同名项以
     * {@code overrides} 为准。
     * </p>
     *
     * @param overrides 额外环境变量
     * @throws IOException HOME 目录创建失败
     */
    @NonNull
    public static Map<String, String> buildEnv(@NonNull Context context,
                                               @NonNull Map<String, String> overrides)
            throws IOException {
        ensureHome(context);
        Rootfs rootfs = Rootfs.INSTANCE;

        HashMap<String, String> env = new HashMap<>();
        env.put("HOME", getHomeDir(context).toString());
        env.put("XDG_RUNTIME_DIR", rootfs.getTmpDir().toString());
        // 强制 C locale：bionic 下 gettext 拿不到可用区域，gst 工具的输出本来就是英文，
        // 显式钉住可以保证解析器依赖的 "Total count:" / "Blacklisted" 等前缀永远成立
        // （父进程若碰巧带着 LANG/LC_ALL，翻译过的汇总行会混进插件清单）。
        // 注意与容器不同：RootfsConfigure 给 Wine 设的是用户选择的区域，这里不能跟着走。
        env.put("LANG", "C");
        env.put("LC_ALL", "C");
        // 输出不带 ANSI 颜色：日志要落文件、清单要被解析，转义序列只会碍事
        env.put("GST_DEBUG_NO_COLOR", "1");
        env.put("LD_LIBRARY_PATH", rootfs.getRootfsDir().resolve("usr/lib").toString()
                + ":/system/" + getSystemLibDir()
                + ":/vendor/" + getSystemLibDir());
        // 插件目录：编译期默认值同样是该目录，显式声明以便 prefix 变化后仍可用
        env.put("GST_PLUGIN_SYSTEM_PATH_1_0", getPluginDir().toString());
        env.put("GST_PLUGIN_SCANNER_1_0", getPluginScanner().toString());
        // 注册表缓存：工具的私有文件，容器里的 winegstreamer 用的是容器 HOME 下的另一份
        env.put("GST_REGISTRY_1_0", getRegistryFile(context).toString());

        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null || name.isEmpty() || value == null || value.isEmpty())
                continue;
            env.put(name, value);
        }
        return env;
    }

    @NonNull
    private static String getSystemLibDir() {
        String abi = Build.SUPPORTED_ABIS[0];
        return abi.contains("64") ? "lib64" : "lib";
    }
}
