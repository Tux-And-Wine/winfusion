package com.winfusion.core.gpu;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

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
 * 两个必须照它源码来的格式约束（错一个字符就静默失效）：
 * </p>
 * <ul>
 *     <li><b>PCI 号必须正好 4 位十六进制、不带 {@code 0x}</b>：{@code parsePciId()} 先判
 *     {@code str.size() != 4} 就直接返回 -1（即「不覆盖」），所以 {@code 6c0} 这种三位写法无效；</li>
 *     <li><b>带空格的值必须加双引号</b>：{@code parseUserConfigLine()} 在引号外遇到空白就截断，
 *     所以 {@code dxgi.customDeviceDesc = NVIDIA GeForce GTX 480} 只会读到 {@code NVIDIA}。
 *     引号本身会被剥掉，不算进值里。</li>
 * </ul>
 * <p>
 * 文件位置：{@code <前缀>/dxvk.conf}，由 {@code LaunchPlan} 用 {@code DXVK_CONFIG_FILE} 指过去
 * （DXVK 只认这个环境变量或进程工作目录下的 {@code dxvk.conf}，而工作目录不确定，只能显式指）。
 * 关闭伪装时删掉这个文件，DXVK 便按真实设备报。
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
    public static boolean write(@NonNull Path prefixDir, @NonNull WfGpuPreset gpu) throws IOException {
        String vendorId = hexId(gpu.vid());
        String deviceId = hexId(gpu.did());
        String content = COMMENT
                + "\n"
                + "dxgi.customVendorId = " + vendorId + "\n"
                + "dxgi.customDeviceId = " + deviceId + "\n"
                + "dxgi.customDeviceDesc = \"" + gpu.name() + "\"\n"
                + "d3d9.customVendorId = " + vendorId + "\n"
                + "d3d9.customDeviceId = " + deviceId + "\n"
                + "d3d9.customDeviceDesc = \"" + gpu.name() + "\"\n";

        Path file = path(prefixDir);
        if (Files.isRegularFile(file)) {
            String current = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (content.equals(current))
                return false;
        }
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return true;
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

    /** 4 位小写十六进制，不带 {@code 0x}（DXVK 的 {@code parsePciId()} 只认这种）。 */
    @NonNull
    private static String hexId(int id) {
        return String.format(Locale.ENGLISH, "%04x", id & 0xffff);
    }
}
