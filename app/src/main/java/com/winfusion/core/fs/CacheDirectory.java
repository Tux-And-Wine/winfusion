package com.winfusion.core.fs;

import androidx.annotation.NonNull;

import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 容器 {@code .cache} 下那几个「启动期缓存」目录，以及它们的指纹判定。
 *
 * <p>
 * 这里的缓存都有一个共同点：内容由「生成它的那套东西」决定，那套东西一变，旧内容就不是
 * 过期，而是<b>错的</b>——DXVK 的 pipeline state cache 与 vkd3d-proton 的 pipeline library
 * 会直接把最后编译出来的管线还原出来，box64 的 DynaCache 更是原样跳回一大段机器码。换了
 * 版本或者换了底层驱动还在读旧缓存，轻则花屏、管线错乱，重则崩在别人的代码里。
 * </p>
 *
 * <p>
 * 判据只能是人明确控制的那几个信号（封装版本号、驱动 id、伪装档位），不做内容探测：
 * 每次启动把这一串拼成指纹写进 {@code .cache/.fingerprints/<名字>}，与上次不同就把对应的
 * 缓存目录整个清空。指纹文件落在缓存目录<b>外面</b>：box64 自己会整理它的 DynaCache 目录
 * （{@code --dynacache-clean} 那套逻辑会清掉它不认识的文件），把标记放进去迟早被它当垃圾删掉，
 * 之后每次启动都会误判成「变了」而反复清缓存。
 * </p>
 *
 * <p>
 * 目录名同时是环境变量里的落点，两处必须来自同一份常量，所以集中在这里定义。
 * </p>
 */
public final class CacheDirectory {

    /** DXVK 的 pipeline state cache，对应 {@code DXVK_STATE_CACHE_PATH}。 */
    public static final String DXVK = "dxvk";

    /** vkd3d-proton 的 pipeline library 磁盘缓存，对应 {@code VKD3D_SHADER_CACHE_PATH}。 */
    public static final String VKD3D = "vkd3d";

    /** box64 的 DynaCache，对应 {@code BOX64_DYNACACHE_FOLDER}。 */
    public static final String BOX64 = "box64";

    /** 指纹文件所在的子目录名（在容器 {@code .cache} 下）。 */
    private static final String MARKER_DIR = ".fingerprints";

    private CacheDirectory() {
    }

    /**
     * 某个缓存在容器 {@code .cache} 下的目录。
     *
     * @param cacheRoot 容器的缓存根目录，即 {@code Container#getCacheDir()}
     * @param name      缓存名，取本类常量
     */
    @NonNull
    public static Path dir(@NonNull Path cacheRoot, @NonNull String name) {
        return cacheRoot.resolve(name);
    }

    /**
     * 按指纹同步一个缓存目录：指纹没变就什么都不做，变了就清空重建。
     *
     * @param cacheRoot   容器的缓存根目录
     * @param name        缓存名，取本类常量
     * @param fingerprint 本次启动的指纹，由生成该缓存的那几个输入拼成
     * @return 是否真的作废了原缓存
     * @throws IOException 读指纹或清理目录失败
     */
    public static boolean sync(@NonNull Path cacheRoot, @NonNull String name,
                               @NonNull String fingerprint) throws IOException {
        Path cache = dir(cacheRoot, name);
        Path marker = cacheRoot.resolve(MARKER_DIR).resolve(name);

        // 指纹要写进文件再读回来比对，值里一旦混进换行，读回的那串就永远对不上 ——
        // 表现是每次启动都清一遍缓存，缓存等于没有。指纹的输入里（预设值、驱动 id）
        // 理论上都是单行，但这里是唯一兜底的地方，压成单行再比。
        String key = fingerprint.replace('\r', ' ').replace('\n', ' ');

        String previous = null;
        if (Files.isRegularFile(marker))
            previous = new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).trim();

        if (key.equals(previous)) {
            // 缓存目录可能被单独删掉过（用户手动清、或者上一次启动在目录建好之前就失败了），
            // 这里补一次：目录不存在时 DXVK / vkd3d 对深一层的路径建不出来，会静默不写缓存。
            Files.createDirectories(cache);
            return false;
        }

        clear(cache);
        Files.createDirectories(cache);
        Files.createDirectories(marker.getParent());
        Files.write(marker, key.getBytes(StandardCharsets.UTF_8));
        return true;
    }

    /**
     * 清空目录内容但保留目录本身。
     *
     * <p>
     * 同名路径是文件（历史遗留、手工乱建）时直接删掉重建，不让它把整个启动流程带崩。
     * </p>
     */
    private static void clear(@NonNull Path path) throws IOException {
        if (Files.exists(path) && !Files.isDirectory(path)) {
            Files.delete(path);
            return;
        }
        FileUtils.clearDirectory(path);
    }
}
