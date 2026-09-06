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
 * 用于在 app 启动时杀死上次崩溃遗留的孤儿 wine/wineserver/box64 进程，
 * 以及清理残留的 IPC socket 文件，防止后续启动失败。
 * </p>
 */
public final class ProcessCleanup {

    private static final String TAG = "ProcessCleanup";

    private ProcessCleanup() {
    }

    /**
     * 杀死所有孤儿 wine 相关进程并清理残留 socket。
     * 应在 app 启动时（Application.onCreate 或首次 launch）调用。
     */
    public static void cleanup() {
        killOrphanProcesses();
    }

    /**
     * 通过扫描 /proc 查找并杀死 wine/wineserver/box64 相关孤儿进程。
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

                if (isWineRelatedProcess(cmdline)) {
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

    private static boolean isWineRelatedProcess(@NonNull String cmdline) {
        String lower = cmdline.toLowerCase();
        return lower.contains("wineserver")
                || lower.contains("wineboot")
                || (lower.contains("wine") && (lower.contains("explorer") || lower.contains("wfm") || lower.contains("wftm")))
                || lower.contains("weston");
    }
}
