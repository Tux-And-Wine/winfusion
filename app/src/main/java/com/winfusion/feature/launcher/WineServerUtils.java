package com.winfusion.feature.launcher;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.ShellExecutor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Wine 服务进程工具。
 * <p>
 * wineserver 会把注册表缓存在内存中，并异步回写 {@code user.reg} 等文件。若在它存活期间
 * 直接修改注册表文件，改动不会被 wine 读取，还可能在 wineserver 回写时被覆盖。因此凡是
 * 要直接编辑注册表文件的场景，都必须先结束 wineserver，让注册表落盘并让后续 wine 进程
 * 重新从磁盘加载。
 * </p>
 * <p>
 * <b>容器停止时必须真的结束它</b>，否则整棵 wine 进程树（wineserver、services.exe、
 * winedevice.exe、plugplay.exe、rpcss.exe，以及桌面壳 wfm.exe）会作为孤儿留在设备上
 * （父进程被回收后 PPID 变成 1）。下一次启动同一个容器时，新的 wine 客户端会连上那个
 * 还活着的会话，现象就是「第一次能启动，之后再也起不来」。
 * </p>
 */
public final class WineServerUtils {

    private static final String TAG = "WineServerUtils";

    private static final String WINE_SERVER_NAME = "wineserver";

    /**
     * {@code -k} 的等待上限。
     * <p>
     * {@code -k} 只是「把退出请求递到 server」：它给该前缀的 server 发 SIGINT，server 收到后
     * 自己走完收尾（{@code sigint_callback → shutdown_master_socket → kill_all_processes}
     * 杀掉该前缀全部进程，约 2 秒后 {@code close_socket_timeout} 里 {@code flush_registry}
     * 落盘注册表再 exit）。正常情况客户端在锁被放开时就返回，约 2 秒出头。
     * </p>
     * <p>
     * 这个上限必须覆盖 {@code kill_lock_owner()} 自己的兜底：它把 SIGINT（外加 SIGCONT）递出去
     * 之后，会按 {@code usleep(50000 * i)}（i = 1..20）轮询锁是否放开，累计约 10.5 秒仍不放就
     * 补一发 SIGKILL。上限给短了会把这个兜底砍掉 —— server 真卡死时就再也没人硬杀它，残留会话
     * 留到下一条启动链去连，正是「只有第一次能启动」的成因。所以留 12 秒：正常路径毫秒级返回，
     * 只有真卡死时才等满这一轮。
     * </p>
     */
    private static final long KILL_TIMEOUT_SECONDS = 12;

    /**
     * {@code -w} 的等待上限。它只等锁被放开（server 真的退出了）。
     * <p>
     * 它才是「确认旧会话已经没了」的那一步：server 收尾约 2 秒，给到 6 秒足够，正常是毫秒级。
     * </p>
     */
    private static final long WAIT_TIMEOUT_SECONDS = 6;

    private WineServerUtils() {
    }

    /**
     * 结束当前容器的 wine 会话并等待其退出（注册表随之落盘）。
     * <p>
     * 收掉的是<b>该容器前缀名下</b>的全部 wine 进程：{@code -k} 让 server 走
     * {@code kill_all_processes()}，所以 wfm.exe / services.exe / winedevice.exe 这些子进程
     * 一起走，不需要逐个杀，也杀不干净。
     * </p>
     * <p>
     * 两个前提缺一不可，都由这个函数负责保证：
     * </p>
     * <ul>
     *     <li><b>WINEPREFIX 指向本容器的前缀</b>：server 目录名由「前缀的 dev + ino」算出，
     *         没有 WINEPREFIX 时 wineserver 会去找 {@code $HOME/.wine}，一声不响地什么都不做；</li>
     *     <li><b>用这份 wine 自己的 {@code bin/wineserver}</b>：arm64ec 包是 aarch64 原生的，
     *         可直接执行；x86_64 包是 x86_64 二进制，必须经 box64 包装。</li>
     * </ul>
     * <p>
     * 环境走 {@link LaunchPlan#env}，与起容器时那一份完全相同：{@code wineserver} 是 wine 本体的
     * 二进制，缺了 {@code LD_LIBRARY_PATH} 连动态库都找不到。
     * </p>
     * <p>
     * 没有可用的 wine 环境时直接返回。失败仅记录日志，不抛出异常，
     * 以免因为清理失败阻断容器启动。
     * </p>
     *
     * @param profile 容器启动配置
     * @param context 用于组装容器环境（拿应用 context 即可）
     */
    public static void stop(@NonNull Profile profile, @NonNull Context context) {
        Path wineServer = locateWineServer(profile);
        if (wineServer == null) {
            // 这里绝不能再默默返回：找不到 wineserver 等于「容器停止时什么都不清」，
            // 而现象要到下一次启动（连上残留会话）才暴露，排查时看不到任何线索。
            Log.e(TAG, "wineserver not found (wineHome=" + profile.getWineHome()
                    + ", wineBinary=" + profile.getWineBinaryPath()
                    + "); stale wine processes will be left behind.");
            return;
        }

        // WINEPREFIX 显式给出：这份 env 由各 Configure 拼出来，顺序或用户编辑都可能让它缺失，
        // 而缺失的表现是「静默地不清理」。
        String prefix = profile.getContainer().getWinePrefixDir().toString();
        String wineServerPath = wineServer.toString();

        for (String option : new String[]{"-k", "-w"}) {
            Path box64 = profile.getBox64BinaryPath();
            if (!profile.isArm64EC() && box64 == null) {
                Log.e(TAG, "box64 is missing, cannot run " + wineServerPath + " " + option + ".");
                return;
            }

            ShellExecutor command = new ShellExecutor()
                    .putEnv(LaunchPlan.env(profile, context))
                    .putEnv("WINEPREFIX", prefix);
            if (profile.isArm64EC()) {
                command.setCommand(wineServerPath, option);
            } else {
                command.setCommand(box64.toString(), wineServerPath, option);
            }

            long timeout = "-k".equals(option) ? KILL_TIMEOUT_SECONDS : WAIT_TIMEOUT_SECONDS;
            try {
                command.exec();
                if (!command.waitFor(timeout, TimeUnit.SECONDS)) {
                    command.stop(true);
                    Log.w(TAG, "wineserver " + option + " timed out after " + timeout + "s.");
                }
            } catch (IOException e) {
                command.stop(true);
                Log.w(TAG, "Failed to run wineserver " + option + ".", e);
            } catch (InterruptedException e) {
                command.stop(true);
                Thread.currentThread().interrupt();
                Log.w(TAG, "Interrupted while running wineserver " + option + ".");
            }
        }
    }

    /**
     * 定位这份 wine 自己的 {@code wineserver}。
     * <p>
     * 首选 {@code <wineHome>/bin/wineserver}：这是 wine 自己认的位置 —— {@code ntdll} 的 unix
     * 侧按 {@code dll_dir} 反推 {@code bin_dir}（{@code libs} 里的 {@code LIBDIR "/wine"} 换成
     * {@code BINDIR}），重启 server 时找的就是 {@code <wineHome>/bin/wineserver}，与我们这里
     * 认定的必须是同一个文件。
     * </p>
     * <p>
     * 后备分支是给「{@code bin/} 里什么可执行文件都没有、wine 只放在
     * {@code lib/wine/<arch>-unix/}」的老包留的。现在两个内置包都在 {@code bin/} 下补了
     * {@code wine}（指向 {@code lib/wine/<arch>-unix/wine} 的符号链接）与 {@code wineserver}，
     * 所以两条分支会落到同一个路径；留着它只是为了让更老的包也不至于静默找不到。
     * </p>
     *
     * @return 找到的路径；都没有时返回 {@code null}
     */
    @Nullable
    private static Path locateWineServer(@NonNull Profile profile) {
        Path wineHome = profile.getWineHome();
        if (wineHome != null) {
            Path candidate = wineHome.resolve("bin").resolve(WINE_SERVER_NAME);
            if (Files.isRegularFile(candidate))
                return candidate;
        }

        Path wineBinary = profile.getWineBinaryPath();
        if (wineBinary != null && wineBinary.getParent() != null) {
            Path candidate = wineBinary.getParent().resolve(WINE_SERVER_NAME);
            if (Files.isRegularFile(candidate))
                return candidate;
        }

        return null;
    }
}
