package com.winfusion.utils;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

/**
 * 进程清理工具。
 * <p>
 * 用于在 app 启动时杀死上次崩溃遗留的孤儿 wine/wineserver/box64/weston/pulseaudio 进程，
 * 防止后续启动失败。残留的 pid 文件与 socket 不归这里管 —— 那是
 * {@code PulseAudioServer} 每次启动前自己做的事（见该类注释里「陈旧的 pid 文件必须由我们删」）。
 * </p>
 */
public final class ProcessCleanup {

    private static final String TAG = "ProcessCleanup";

    private ProcessCleanup() {
    }

    /**
     * 杀死所有孤儿 wine 相关进程（含 rootfs 侧的 weston 与 PulseAudio 守护进程）。
     * 应在 app 启动时（Application.onCreate 或首次 launch）调用。
     */
    public static void cleanup() {
        killOrphanProcesses();
    }

    /**
     * 通过扫描 /proc 查找并杀死 wine/wineserver/box64/weston/pulseaudio 相关孤儿进程。
     * 只杀死同一 app uid 下的进程，避免误杀系统进程。
     */
    private static void killOrphanProcesses() {
        try {
            int selfPid = android.os.Process.myPid();
            int selfUid = android.os.Process.myUid();
            File procDir = new File("/proc");
            File[] procDirs = procDir.listFiles((dir, name) -> {
                try {
                    Integer.parseInt(name);
                    return true;
                } catch (NumberFormatException e) {
                    return false;
                }
            });

            if (procDirs == null)
                return;

            for (File procEntry : procDirs) {
                String pid = procEntry.getName();
                int pidInt;
                try {
                    pidInt = Integer.parseInt(pid);
                } catch (NumberFormatException e) {
                    continue;
                }
                if (pidInt == selfPid)
                    continue;

                if (!isSameUid(pidInt, selfUid))
                    continue;

                String cmdline = readCmdline(pidInt);
                if (cmdline == null || cmdline.isEmpty())
                    continue;

                if (isManagedProcess(cmdline)) {
                    Log.w(TAG, "Killing orphan process: pid=" + pid + " cmd=" + cmdline);
                    android.os.Process.killProcess(pidInt);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to scan /proc for orphan processes.", e);
        }
    }

    private static boolean isSameUid(int pid, int selfUid) {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/" + pid + "/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Uid:")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 2) {
                        int uid = Integer.parseInt(parts[1]);
                        return uid == selfUid;
                    }
                }
            }
        } catch (IOException | NumberFormatException e) {
            // 进程可能已退出
        }
        return false;
    }

    @Nullable
    private static String readCmdline(int pid) {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/" + pid + "/cmdline"))) {
            StringBuilder sb = new StringBuilder();
            int ch;
            while ((ch = reader.read()) != -1) {
                if (ch == 0)
                    break;
                sb.append((char) ch);
            }
            return sb.toString();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 这个进程是不是本项目自己拉起的常驻进程。
     * <p>
     * <b>PulseAudio 必须在列</b>：它是按 pid 文件决定"要不要另起一份"的（{@code pa_pid_file_create()}），
     * 主进程被杀之后留下的孤儿会让下一次启动的守护进程读到「Daemon already running.」然后秒退，
     * 表现为随机的「Failed to start PulseAudio.」、容器进不去（详见
     * {@code PulseAudioServer.killDaemon} 的注释）。在这里按 uid 收掉它最省事。
     * </p>
     * <p>
     * 但<b>光杀掉进程不够</b>：进程死了，它那份 pid 文件还躺在那儿，而 pulseaudio 自己并不总能认出
     * 它是陈旧的（pid 被内核回收给别人之后，它会一直以为「守护进程已在运行」）。残留的 pid 文件与
     * socket 统一由 {@code PulseAudioServer} 在每次启动前清（{@code discardStaleRuntime()}），
     * 所以这里不需要重复一遍。
     * </p>
     */
    private static boolean isManagedProcess(@NonNull String cmdline) {
        String lower = cmdline.toLowerCase();
        return lower.contains("wineserver")
                || lower.contains("wineboot")
                || (lower.contains("wine") && (lower.contains("explorer") || lower.contains("wfm") || lower.contains("winfusionhelper")))
                || lower.contains("weston")
                || lower.contains("pulseaudio");
    }
}
