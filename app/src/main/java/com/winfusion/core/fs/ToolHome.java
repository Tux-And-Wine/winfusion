package com.winfusion.core.fs;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * rootfs 里那些「工具进程」共用的临时 HOME。
 * <p>
 * 这些进程（GStreamer 工具页、MIDI 测试页拉起的 FluidSynth 与它的 PulseAudio 后端）跑的都是
 * rootfs 里的 bionic 二进制，它们把自己当普通 Linux 程序、会往 {@code HOME} 里写自己的东西：
 * GStreamer 的注册表缓存、PulseAudio 的配置与认证 cookie。这里给它们一个统一、只属于 App
 * 私有的落脚点：
 * </p>
 * <ul>
 *   <li>与容器主目录（{@code rootfs/home/tux}）分开 —— 工具进程写坏了也不影响容器与用户数据；</li>
 *   <li>GStreamer 与 PulseAudio 用<b>同一个目录</b>：清理只有一个动作，不会清了一半；
 *       而且 PulseAudio 的守护进程与客户端（FluidSynth、winepulse）只要 HOME 一致，
 *       就能读到同一个 {@code .config/pulse/cookie}，这是它们能否连上的前提。</li>
 *   <li>它纯粹是临时的：{@link #purge(Context)} 可以整个清掉，用之前再 {@link #ensure(Context)}
 *       建出来。注册表缓存、cookie 被删掉只会让下一次稍微慢一点，不会丢用户数据。</li>
 * </ul>
 */
public final class ToolHome {

    private static final String TAG = "ToolHome";

    /** 共享临时 HOME 的目录名（位于 App 私有 files 目录下）。 */
    private static final String DIR_NAME = "tools";

    /**
     * 早期 GStreamer 工具专用的 HOME 目录名。
     * <p>
     * 那时 gst 独占一个 {@code files/gst}；改成共享目录后它就是一堆没人再读的遗留文件，
     * 因此 {@link #purge(Context)} 顺手把它也删掉。
     * </p>
     */
    private static final String LEGACY_GST_DIR_NAME = "gst";

    private ToolHome() {
    }

    /**
     * 共享临时 HOME 目录（不保证已存在，使用前先 {@link #ensure(Context)}）。
     */
    @NonNull
    public static Path getDir(@NonNull Context context) {
        return context.getFilesDir().toPath().resolve(DIR_NAME);
    }

    /**
     * 创建共享临时 HOME（幂等）。
     *
     * @throws IOException 目录创建失败
     */
    public static void ensure(@NonNull Context context) throws IOException {
        Files.createDirectories(getDir(context));
    }

    /**
     * 清掉共享临时 HOME 里的全部内容，并顺带删掉遗留的 GStreamer 专用 HOME。
     * <p>
     * <b>调用前必须确认已经没有工具进程在用这个目录</b>：里面可能躺着 PulseAudio 的 socket
     * 之类的运行时文件，进程还活着时删掉会当场出错。删除失败只记日志 ——
     * 这是收尾动作，不该让调用方失败。
     * </p>
     */
    public static void purge(@NonNull Context context) {
        Path home = getDir(context);
        try {
            FileUtils.clearDirectory(home);
        } catch (Exception e) {
            Log.w(TAG, "Failed to purge " + home, e);
        }

        Path legacyGstHome = context.getFilesDir().toPath().resolve(LEGACY_GST_DIR_NAME);
        try {
            if (Files.isDirectory(legacyGstHome))
                FileUtils.deleteDirectories(legacyGstHome);
        } catch (Exception e) {
            Log.w(TAG, "Failed to delete the legacy GStreamer home " + legacyGstHome, e);
        }
    }
}
