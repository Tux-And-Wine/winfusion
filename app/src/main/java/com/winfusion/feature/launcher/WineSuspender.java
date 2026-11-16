package com.winfusion.feature.launcher;

import android.os.Process;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 暂停 / 恢复容器：只对 wineserver 发 {@code SIGSTOP} / {@code SIGCONT}。
 *
 * <p>
 * wineserver 是 wine 的同步与对象服务器，所有窗口消息、同步对象、进程/线程状态都要经过它。
 * 停住它之后，客户端进程在下一次需要服务器响应的调用上就卡住不动，于是画面停在当前帧、
 * CPU 归零，恢复时把服务器唤醒，客户端从卡住的那个调用继续跑 —— 效果等同于主机上的
 * {@code kill -STOP $(pidof wineserver)}。
 * </p>
 *
 * <p>
 * 只停 server、不去逐个停客户端，是因为客户端数量与身份都不固定（wine 的 loader 进程、
 * 游戏自己的多进程、box64 包的一层），漏掉一个就会留下一个还在跑的进程；而 server 只有一个
 * 命名的东西，认出它既简单又稳定。
 * </p>
 *
 * <p>
 * <b>怎么认出 wineserver</b>：读 {@code /proc/<pid>/cmdline} 并按 {@code \0} 拆开，任意一个
 * 参数的 basename 等于 {@code wineserver} 就算。不用 {@code /proc/<pid>/comm}：经 box64 起来
 * 的 wineserver，comm 是 {@code box64}，命令行第二个参数才是 wineserver 的路径。也正因为要读
 * cmdline，别的 uid 的进程被 SELinux 挡住读不到，天然被排除。
 * </p>
 *
 * <p>
 * 状态存在静态字段里，因为收尾路径（{@code Launcher.terminator()}）拿不到页面对象。收尾必须
 * 先唤醒：wineserver 停着的时候不响应任何请求，那句 {@code wineserver -k} 会一直等到超时。
 * </p>
 */
public final class WineSuspender {

    private static final String TAG = "WineSuspender";

    /**
     * SIGSTOP / SIGCONT。
     *
     * <p>Android 没有公开这两个常量，值是 Linux ABI 固定的（与架构无关）：SIGCONT = 18、
     * SIGSTOP = 19。</p>
     */
    private static final int SIG_STOP = 19;
    private static final int SIG_CONT = 18;

    private static final String PROC_DIR = "/proc";

    /** wineserver 可执行文件的名字，用来从 cmdline 里认出它。 */
    private static final String WINE_SERVER = "wineserver";

    /** 读 cmdline 的缓冲上限；wineserver 的命令行很短，这个长度绰绰有余。 */
    private static final int CMDLINE_LIMIT = 4096;

    /** 容器是否停在暂停状态。收尾路径要靠它判断要不要特意唤醒一次。 */
    private static volatile boolean suspended;

    private WineSuspender() {
    }

    /**
     * 容器当前是否被暂停。
     *
     * @return true 表示上一次 {@link #suspend()} 停住了 wineserver 且还没有恢复
     */
    public static boolean isSuspended() {
        return suspended;
    }

    /**
     * 暂停容器：给 wineserver 发 {@code SIGSTOP}。
     *
     * @return true 表示至少停住了一个 wineserver
     */
    public static synchronized boolean suspend() {
        if (suspended)
            return true;

        int stopped = signalWineServers(SIG_STOP);
        if (stopped <= 0) {
            // 一个都没停住：容器可能还没起来，或者已经退了。不置标志，页面按失败处理。
            Log.w(TAG, "Suspend requested but no wineserver was stopped.");
            return false;
        }
        suspended = true;
        Log.i(TAG, "Container suspended, " + stopped + " wineserver instance(s) stopped.");
        return true;
    }

    /**
     * 恢复容器：给 wineserver 发 {@code SIGCONT}。
     *
     * <p>无条件扫一遍，不因为标志是 false 就跳过：{@code SIGCONT} 发给本来就在跑的进程是空
     * 操作，代价只是一次 {@code /proc} 遍历；而漏掉一个停着的 wineserver，容器会一直挂在
     * 那里直到下一次启动才被处理。日志只在确实暂停过的时候打，免得每次退出都刷一行。</p>
     */
    public static synchronized void resume() {
        boolean wasSuspended = suspended;
        suspended = false;

        int resumed = signalWineServers(SIG_CONT);
        if (wasSuspended)
            Log.i(TAG, "Container resumed, " + resumed + " wineserver instance(s) continued.");
    }

    /**
     * 给本应用名下的每个 wineserver 发信号。
     *
     * @param signal 要发的信号
     * @return 成功发出的个数
     */
    private static int signalWineServers(int signal) {
        String[] names = new File(PROC_DIR).list();
        if (names == null)
            return 0;

        int self = Process.myPid();
        int count = 0;
        for (String name : names) {
            if (!isPid(name))
                continue;
            int pid = Integer.parseInt(name);
            if (pid == self)
                continue;
            if (!isWineServer(new File(new File(PROC_DIR, name), "cmdline")))
                continue;
            try {
                Process.sendSignal(pid, signal);
                count++;
            } catch (RuntimeException e) {
                // EPERM（不是我们的进程）与 ESRCH（刚退出）都在这里，属于正常情况。
                Log.d(TAG, "Cannot send signal " + signal + " to pid " + pid + ".", e);
            }
        }
        return count;
    }

    /**
     * 这个进程是不是 wineserver。
     *
     * @param cmdlineFile {@code /proc/<pid>/cmdline}，参数之间用 {@code \0} 分隔
     * @return true 表示命令行里有任意一个参数的 basename 是 {@code wineserver}
     */
    private static boolean isWineServer(@NonNull File cmdlineFile) {
        byte[] buffer = new byte[CMDLINE_LIMIT];
        int length;
        try (InputStream in = new FileInputStream(cmdlineFile)) {
            length = in.read(buffer);
        } catch (IOException e) {
            // 读不到：别的 uid 的进程（SELinux 挡住）或者刚退出，都不是我们的 server。
            return false;
        }
        if (length <= 0)
            return false;

        String cmdline = new String(buffer, 0, length, StandardCharsets.UTF_8);
        for (String argument : cmdline.split("\0")) {
            if (argument.isEmpty())
                continue;
            String baseName = argument.substring(argument.lastIndexOf('/') + 1);
            if (WINE_SERVER.equals(baseName))
                return true;
        }
        return false;
    }

    /**
     * {@code /proc} 下的目录名是不是纯数字的 pid。
     */
    private static boolean isPid(@NonNull String name) {
        if (name.isEmpty())
            return false;
        for (int i = 0; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i)))
                return false;
        }
        return true;
    }
}
