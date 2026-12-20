package com.winfusion.core.env;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 环境变量预设定义表。
 *
 * <p>这里集中管理“已知环境变量”的默认值与全部可选预设值，同时是新建容器默认环境变量的
 * 唯一来源（由 {@link #buildDefaultEnvVars()} 生成），替代原先写在 Constants 中的
 * DEFAULT_ENV_VARS 字符串，避免同一份默认值出现两处不一致的定义。</p>
 *
 * <p>新增一个变量的格式（每个参数按顺序对应）：</p>
 * <pre>
 * new Preset(
 *     "变量名",                          // name             ：变量名，匹配时不区分大小写
 *     "默认值",                          // defaultValue     ：新建容器写入该变量时的值；
 *                                          //                   没有默认值则填 ""，此时即使
 *                                          //                   includeInDefault=true 也不会加入默认环境变量
 *     Arrays.asList("预设A", "预设B"),     // values           ：全部可选预设值；
 *                                          //                   没有预设则传 Collections.&lt;String&gt;emptyList()，
 *                                          //                   此时该变量只作为默认值来源，点击直接进入编辑
 *     false,                            // multi            ：是否多选；true 时按 separator 拼接后生效
 *     ",",                              // separator        ：多选时的分隔符（单选填 ""）
 *     true                              // includeInDefault ：是否随新建容器自动加入默认环境变量
 * )
 * </pre>
 */
public final class EnvVarPresets {

    /**
     * 手柄 API 通道选择的环境变量名。
     * <p>
     * wine 侧（{@code wf_gamepad_api_enabled()}）只认这个名字，宿主侧把它当字符串用；
     * 值本身由「容器设置 → 输入 → 手柄 API」这一项提供，不再是环境变量行。
     * </p>
     */
    public static final String GAMEPAD_API = "WINFUSION_GAMEPAD_API";

    /** Wine 同步方式相关的两个环境变量名，值与互斥关系由「Wine → 同步方式」设置项决定。 */
    public static final String WINEESYNC = "WINEESYNC";
    public static final String WINENTSYNC = "WINENTSYNC";

    /**
     * MangoHud 自己的 HUD 默认配置串。
     * <p>
     * 容器设置里的「MangoHud 参数」也以它为默认值；两者共用一份，避免设置项和
     * 环境变量预设各写一套、改一处漏一处。
     * </p>
     */
    public static final String DEFAULT_MANGOHUD_CONFIG =
            "fps,frame_timing=0,ram,gpu_name,vulkan_driver,cpu_mhz,arch,exec_name,swap,"
            + "font_size=24,engine_version,position=top-left,background_alpha=0.0,hud_no_margin";

    private EnvVarPresets() {
    }

    /** 单个变量的预设配置。 */
    public static final class Preset {

        @NonNull
        public final String name;
        @NonNull
        public final String defaultValue;
        @NonNull
        public final List<String> values;
        /** 是否支持多选。 */
        public final boolean multi;
        /** 多选时的分隔符（单选时为空）。 */
        @NonNull
        public final String separator;
        /** 是否随新建容器自动加入默认环境变量。 */
        public final boolean includeInDefault;

        Preset(@NonNull String name, @NonNull String defaultValue,
               @NonNull List<String> values, boolean multi, @NonNull String separator,
               boolean includeInDefault) {
            this.name = name;
            this.defaultValue = defaultValue;
            this.values = values;
            this.multi = multi;
            this.separator = separator;
            this.includeInDefault = includeInDefault;
        }
    }

    /** 预设配置表：每个变量的默认值与全部预设值。 */
    private static final List<Preset> PRESETS = Collections.unmodifiableList(Arrays.asList(
            // 随新建容器加入默认环境变量的变量（顺序即默认字符串顺序）

            // 布尔型变量：预设即自身的两种取值
            new Preset("mesa_glthread", "true",
                    Arrays.asList("true", "false"), false, "", true),
            new Preset("MESA_SHADER_CACHE_DISABLE", "false",
                    Arrays.asList("false", "true"), false, "", true),

            // 只有默认值、暂无预设的变量（values 留空）
            new Preset("MESA_SHADER_CACHE_MAX_SIZE", "512MB",
                    Collections.<String>emptyList(), false, "", true),

            new Preset("ZINK_DESCRIPTORS", "lazy",
                    Arrays.asList("auto", "lazy", "cached", "notemplates"), false, "", true),
            new Preset("ZINK_DEBUG", "compact",
                    Arrays.asList("nir", "spirv", "tgsi", "validation", "sync", "compact", "noreorder"),
                    true, ",", true),
            new Preset("TU_DEBUG", "sysmem,noconform",
                    Arrays.asList("sysmem", "gmem", "nobin", "forcebin", "noubwc", "nolrz",
                            "flushall", "syncdraw", "rast_order", "noconform", "startup", "nir",
                            "nofsdt", "layout", "nomultipos", "nolrzfc", "perf", "perfcc",
                            "push_consts_per_stage", "unaligned_store", "log_skip_gmem_ops",
                            "dynamic", "bos", "3d_load", "fdm", "rd"),
                    true, ",", true),
            new Preset("MESA_VK_WSI_PRESENT_MODE", "mailbox",
                    Arrays.asList("fifo", "relaxed", "mailbox", "immediate"), false, "", true),
            new Preset("vblank_mode", "0",
                    Arrays.asList("0", "1", "2", "3"), false, "", true),
            new Preset("MESA_DEBUG", "silent",
                    Arrays.asList("silent", "flush", "incomplete_tex", "incomplete_fbo", "context"),
                    false, "", true),
            new Preset("MESA_NO_ERROR", "1",
                    Arrays.asList("1", "0"), false, "", true),
            // 强制 Mesa 上报的 OpenGL 版本。默认按兼容特性 4.6 上报，避免部分游戏
            // 因拿不到高版本上下文而拒绝启动或降级渲染路径。
            new Preset("MESA_GL_VERSION_OVERRIDE", "4.6COMPAT",
                    Arrays.asList("4.6COMPAT", "3.3COMPAT", "4.5", "4.6", "3.3", "3.2", "2.1"),
                    false, "", true),
            // WINEESYNC 已经收进「容器设置 → Wine → 同步方式」，不再随新建容器写进
            // 环境变量列表。老容器里残留的这一行由 SettingWrapper 兜底读取，启动时
            // 也会被设置项覆盖；保存设置页时由 pruneWineSyncEnvVars 清掉。
            new Preset(WINEESYNC, "1",
                    Arrays.asList("1", "0"), false, "", false),
            // winfusion 手柄走哪条 API。xinput 与 dinput 两条通道默认都开着，同一只手柄会被
            // 游戏看见两次；更糟的是设备的存在性只由这个通道决定，选错了游戏会一直以为有手柄
            // （切到手柄输入模式、键鼠失效）。none 等于把 winfusion 手柄整体关掉——失控时用它。
            // 这项已经做成「容器设置 → 输入 → 手柄 API」里的一个选项，值由设置项在启动时注入
            // （见 Launcher.startShell），所以这里 includeInDefault=false：新建容器不再往环境
            // 变量列表里写这一行。老容器里手工存过这一行的仍会被读一次（见 SettingWrapper）。
            // 由 wine 侧 dlls/winfusion_gamepad/wf_gamepad.h 的 wf_gamepad_api_enabled() 读。
            new Preset(GAMEPAD_API, "both",
                    Arrays.asList("both", "xinput", "dinput", "none"), false, "", false),
            // 视频解码：让 Wine 的 mfplat 不再创建 Media Foundation 的 DXGI device manager
            // （MFCreateDXGIDeviceManager 直接返回 E_NOTIMPL），Unity H264 一类游戏解码
            // 卡死/黑屏时用它绕开；只有带 winlator 补丁的 wine 认这个变量。
            // 注意 Wine 侧只判断「变量存在且非空」，所以填 0 并不等于关闭，要关掉得删掉这一行。
            new Preset("WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER", "1",
                    Arrays.asList("1", "0"), false, "", true),
            // MANGOHUD 与 MANGOHUD_CONFIG 不再作为容器环境变量预设：开关与配置串已经
            // 迁到「显示 → 性能监控」页（ContainerDisplayMangohudHud / MangohudConfig），
            // 由 LaunchPlan 统一下发，这里再留一份等于同一件事有两个入口，
            // 改了一边另一边看不出来。
            new Preset("DXVK_ASYNC", "1",
                    Arrays.asList("1", "0"), false, "", true),
            new Preset("GST_DEBUG", "0",
                    Arrays.asList("0", "1", "2", "3", "4", "5"), false, "", true),
            new Preset("DXVK_HUD", "devinfo,fps,gpuload,version,api",
                    Arrays.asList("devinfo", "fps", "frametimes", "submissions", "drawcalls",
                            "pipelines", "descriptors", "memory", "gpuload", "version", "api",
                            "cs", "compiler", "samplers"),
                    true, ",", true),
            // Mesa Gallium 的 HUD（OpenGL / zink 侧）
            new Preset("GALLIUM_HUD", "simple,fps",
                    Arrays.asList("simple,fps", "fps"), false, "", true),

            // 有预设值、但不随新建容器加入默认环境变量的变量
            new Preset("DXVK_LOG_LEVEL", "",
                    Arrays.asList("none", "error", "warn", "info", "debug"), false, "", false),
            // winfusion WSI（libvulkan_wrapper 的 wayland 后端）的日志等级，Wrapper 驱动
            // 专属。常态由「调试设置 → WSI 日志等级」在启动时注入，默认 none（见
            // SettingKeys.DebugWsiLog），这里只登记候选值：想在单个容器上长期固定一档，
            // 或临时开逐帧轨迹又不想动全局设置时，从这里加一行——用户环境变量最后合并，
            // 盖得住 app 的注入，而且它不看驱动选型，选驱动包时也会带上（只是没人读）。
            new Preset("WF_WSI_LOG_LEVEL", "",
                    Arrays.asList("none", "error", "info", "trace"), false, "", false),
            new Preset("MESA_VK_WSI_DEBUG", "",
                    Arrays.asList("-sw", "sw"), false, "", false),
            // 强制 Mesa 上报的 Vulkan 版本。默认不设置，需要时从预设里选一档。
            new Preset("MESA_VK_VERSION_OVERRIDE", "",
                    Arrays.asList("1.1", "1.2", "1.3", "1.4"), false, "", false),
            // winfusion WSI（libvulkan_wrapper）的 AHB blit 开关：容器侧只判断变量有值，
            // 填 0 也等于启用，要关闭得删掉这一行。不随新建容器加入环境变量列表。
            new Preset("WSI_AHB_BLIT", "",
                    Arrays.asList("1"), false, "", false),
            new Preset("ZINK_CONTEXT_THREADED", "",
                    Arrays.asList("0", "1"), false, "", false),

            // 示例：有预设值但无默认值，且不随新建容器加入默认环境变量的变量
            new Preset("WINEFSYNC", "",
                    Arrays.asList("0", "1"), false, "", false)
    ));

    /**
     * 全部预设变量名，顺序与预设表一致。
     * <p>
     * 给「新建环境变量」时的候选下拉用：这些名字又长又难记，让人从列表里挑比手打
     * 靠谱。只给名字，不带说明 —— 预设表里本来就没有描述字段，硬编一套说明等于把
     * 同一个变量的定义写在两处。
     * </p>
     *
     * @return 预设变量名数组
     */
    @NonNull
    public static String[] getPresetNames() {
        String[] names = new String[PRESETS.size()];
        for (int i = 0; i < PRESETS.size(); i++)
            names[i] = PRESETS.get(i).name;
        return names;
    }

    /**
     * 按变量名查找预设配置（不区分大小写）。
     *
     * @param name 变量名
     * @return 预设配置，未登记时返回 null
     */
    @Nullable
    public static Preset find(@NonNull String name) {
        for (Preset preset : PRESETS) {
            if (preset.name.equalsIgnoreCase(name.trim()))
                return preset;
        }
        return null;
    }

    /**
     * 生成新建容器默认环境变量字符串。
     * <p>
     * 只收集 {@link Preset#includeInDefault} 为 true 且带默认值的变量，
     * 以 {@code "NAME=value "} 形式依次拼接。
     * </p>
     *
     * @return 默认环境变量字符串
     */
    @NonNull
    public static String buildDefaultEnvVars() {
        StringBuilder builder = new StringBuilder();
        for (Preset preset : PRESETS) {
            if (preset.includeInDefault && !preset.defaultValue.isEmpty())
                builder.append(preset.name).append('=').append(preset.defaultValue).append(' ');
        }
        return builder.toString();
    }
}
