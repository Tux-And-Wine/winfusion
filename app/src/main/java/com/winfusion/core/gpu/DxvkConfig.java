package com.winfusion.core.gpu;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 前缀里的 {@code dxvk.conf}，用来把显卡伪装同时喂给 DXVK。
 * <p>
 * 只写注册表是不够的：容器默认用 DXVK 实现 DirectX 8-11，而 DXVK 是原生 DLL，根本不看 wined3d
 * 的注册表项，它直接问 Vulkan 要设备信息，报出来就是真实的移动 GPU。DXVK 自己的覆盖项在
 * {@code src/dxgi/dxgi_options.cpp} 与 {@code src/d3d9/d3d9_options.cpp}：
 * {@code dxgi.customVendorId} / {@code dxgi.customDeviceId} / {@code dxgi.customDeviceDesc}
 * （DXGI，d3d10/11 走这条）与 {@code d3d9.*} 同名三项（d3d9 走这条）。
 * </p>
 * <p>
 * 三个必须照它源码来的格式约束（错一个字符就静默失效）：
 * </p>
 * <ul>
 *     <li><b>PCI 号必须正好 4 位十六进制、不带 {@code 0x}</b>：{@code parsePciId()} 先判
 *     {@code str.size() != 4} 就直接返回 -1（即「不覆盖」），所以 {@code 6c0} 这种三位写法无效；</li>
 *     <li><b>带空格的值必须加双引号</b>：{@code parseUserConfigLine()} 在引号外遇到空白就截断，
 *     所以 {@code dxgi.customDeviceDesc = NVIDIA GeForce GTX 480} 只会读到 {@code NVIDIA}。
 *     引号本身会被剥掉，不算进值里；</li>
 *     <li><b>描述里不能出现双引号</b>：同一个函数在引号内只认 {@code "} 是引号、没有转义概念，
 *     多一个引号就会让后面的配对全乱、值被截断。所以写之前先过一遍 {@link #sanitize}。</li>
 * </ul>
 * <p>
 * 文件位置：{@code <前缀>/dxvk.conf}，由 {@code LaunchPlan} 用 {@code DXVK_CONFIG_FILE} 指过去
 * （DXVK 只认这个环境变量或进程工作目录下的 {@code dxvk.conf}，而工作目录不确定，只能显式指）。
 * 关闭伪装时删掉这个文件，DXVK 便按真实设备报。
 * </p>
 * <p>
 * 与 DXVK 内置的按游戏配置不冲突：{@code DxvkInstance} 构造时是先
 * {@code m_config = Config::getUserConfig()}、再
 * {@code m_config.merge(Config::getAppConfig(...))}，而 {@code merge} 走的是
 * {@code unordered_map::insert}，已有键不会被覆盖（{@code src/dxvk/dxvk_instance.cpp}）。
 * 也就是说这里写的值优先于 DXVK 给个别游戏内置的那几条 {@code customVendorId}（ACS、
 * Elite Dangerous、Far Cry 2 之类）。反过来说，伪装成 AMD 卡时，上面那些「把 vendor 强制成
 * 10de」的内置修复会被这里顶掉，这是伪装本身的代价，不是这里写错。
 * </p>
 */
public final class DxvkConfig {

    /** 文件名，放在 wine 前缀根目录。 */
    public static final String FILE_NAME = "dxvk.conf";

    /** DXVK 读这个环境变量来定位配置文件（{@code src/util/config/config.cpp}）。 */
    public static final String CONFIG_FILE_ENV = "DXVK_CONFIG_FILE";

    private static final String COMMENT =
            "# 由 Winfusion 生成：容器设置 -> 图形 -> 显卡伪装。\n"
            + "# 关闭伪装时这个文件会被删除，DXVK 按真实设备报告。\n"
            + "# 手改这里的内容会在下次启动时被覆盖。\n";

    private DxvkConfig() {
    }

    /** 该前缀下 {@code dxvk.conf} 的路径。 */
    @NonNull
    public static Path path(@NonNull Path prefixDir) {
        return prefixDir.resolve(FILE_NAME);
    }

    /**
     * 写入伪装项。
     * <p>
     * 内容与现有文件一致时不重写：这一处每次启动都会走，重写只是多余的 IO。
     * </p>
     *
     * @param prefixDir wine 前缀目录
     * @param gpu       要伪装成的显卡
     * @return 是否真的写了文件
     */
    public static boolean write(@NonNull Path prefixDir, @Nullable WfGpuPreset gpu,
                                @NonNull Map<String, String> options) throws IOException {
        StringBuilder content = new StringBuilder(COMMENT).append('\n');

        // 伪装那几行排在最前：它们是「程序看到什么设备」的底，和后面按需写入的行为项分开。
        if (gpu != null) {
            String vendorId = hexId(gpu.vid());
            String deviceId = hexId(gpu.did());
            String description = sanitize(gpu.name(), gpu.code());
            content.append("dxgi.customVendorId = ").append(vendorId).append('\n')
                    .append("dxgi.customDeviceId = ").append(deviceId).append('\n')
                    .append("dxgi.customDeviceDesc = \"").append(description).append("\"\n")
                    .append("d3d9.customVendorId = ").append(vendorId).append('\n')
                    .append("d3d9.customDeviceId = ").append(deviceId).append('\n')
                    .append("d3d9.customDeviceDesc = \"").append(description).append("\"\n");
        }

        // 设置项按 key 排序：同一组设置永远生成同一份文本，内容没变时就不重写文件。
        if (!options.isEmpty()) {
            content.append('\n');
            for (Map.Entry<String, String> entry : new TreeMap<>(options).entrySet())
                content.append(entry.getKey()).append(" = ").append(entry.getValue()).append('\n');
        }

        String text = content.toString();
        Path file = path(prefixDir);
        if (Files.isRegularFile(file)
                && text.equals(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)))
            return false;
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
        return true;
    }

    /**
     * 把型号名整理成能放进 {@code dxvk.conf} 双引号里的样子。
     * <p>
     * 不能靠转义解决：{@code parseUserConfigLine()} 在引号内只把 {@code "} 当引号，
     * {@code \} 是普通字符、没有转义概念，所以描述里一旦出现一个引号，后面整段引号配对就乱了，
     * 值会被截断到那个引号之前。当前的型号表里没有带引号的描述（317 条全查过），但型号表是
     * 从 wine 源码生成的，换版本重生成时不能假设它一直干净，所以写之前统一替换掉。
     * </p>
     * <p>
     * 换行同样要去掉：一个值必须在一行内，{@code \r} 还会被 {@code isWhitespace()} 当成空白。
     * 首尾空白也去掉，免得引用号内的空白被原样当成设备描述的一部分。
     * </p>
     *
     * @param name     设备描述
     * @param fallback 清理后为空时的替代值
     */
    @NonNull
    private static String sanitize(@NonNull String name, @NonNull String fallback) {
        StringBuilder builder = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '"')
                builder.append('\'');
            else if (ch != '\r' && ch != '\n')
                builder.append(ch);
        }
        String cleaned = builder.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    /**
     * 删除伪装文件，让 DXVK 回到真实设备。
     *
     * @param prefixDir wine 前缀目录
     * @return 是否删掉了文件
     */
    public static boolean delete(@NonNull Path prefixDir) throws IOException {
        return Files.deleteIfExists(path(prefixDir));
    }

    /**
     * 把「图形 -> DXVK 设置」里那几项翻成 {@code dxvk.conf} 的键值对。
     *
     * <p>值为 0 / {@code none} 的项不写：不写就是「用 DXVK 自己的默认行为」，比写一个
     * 0 或空串安全——写 0 会被当成「上限是 0 帧」这类有效值。</p>
     *
     * @param wrapper 容器设置
     * @return 键值对；没有任何需要写的项时返回空表
     */
    @NonNull
    public static Map<String, String> fromSettings(@NonNull SettingWrapper wrapper) {
        Map<String, String> options = new TreeMap<>();

        int frameRate = wrapper.getContainerGraphicsDxvkFrameRate();
        if (frameRate > 0) {
            // d3d9 与 dxgi 两处都要写：前者管 D3D9 及更早，后者管 D3D10/11。
            options.put("dxgi.maxFrameRate", String.valueOf(frameRate));
            options.put("d3d9.maxFrameRate", String.valueOf(frameRate));
        }

        int maxDeviceMemory = wrapper.getContainerGraphicsDxvkMaxDeviceMemory();
        if (maxDeviceMemory > 0)
            options.put("dxgi.maxDeviceMemory", String.valueOf(maxDeviceMemory));

        int maxFrameLatency = wrapper.getContainerGraphicsDxvkMaxFrameLatency();
        if (maxFrameLatency > 0)
            options.put("dxgi.maxFrameLatency", String.valueOf(maxFrameLatency));

        switch (wrapper.getContainerGraphicsDxvkHideGpu()) {
            case "nvidia" -> options.put("dxgi.hideNvidiaGpu", "True");
            case "amd" -> options.put("dxgi.hideAmdGpu", "True");
            case "intel" -> options.put("dxgi.hideIntelGpu", "True");
            default -> {
                // none：三家都不隐藏，不写任何一项
            }
        }

        return options;
    }

    /** 4 位小写十六进制，不带 {@code 0x}（DXVK 的 {@code parsePciId()} 只认这种）。 */
    @NonNull
    private static String hexId(int id) {
        return String.format(Locale.ENGLISH, "%04x", id & 0xffff);
    }
}
