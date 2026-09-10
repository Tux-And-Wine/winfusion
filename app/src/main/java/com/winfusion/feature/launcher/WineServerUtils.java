package com.winfusion.feature.launcher;

import android.util.Log;

import androidx.annotation.NonNull;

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
 */
public final class WineServerUtils {

    private static final String TAG = "WineServerUtils";

    private WineServerUtils() {
    }

    /**
     * 结束当前容器的 wineserver 并等待其退出（注册表随之落盘）。
     * <p>
     * 没有可用的 wine 环境时直接返回。失败仅记录日志，不抛出异常，
     * 以免因为清理失败阻断容器启动。
     * </p>
     *
     * @param profile 容器启动配置
     */
    public static void stop(@NonNull Profile profile) {
        Path wineBinary = profile.getWineBinaryPath();
        if (wineBinary == null || wineBinary.getParent() == null ||
                (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
            return;
        Path wineServer = wineBinary.getParent().resolve("wineserver");
        if (!Files.isRegularFile(wineServer))
            return;

        for (String option : new String[]{"-k", "-w"}) {
            ShellExecutor command = new ShellExecutor().putEnv(profile.getEnv());
            if (profile.isArm64EC()) {
                command.setCommand(wineServer.toString(), option);
            } else {
                command.setCommand(
                        profile.getBox64BinaryPath().toString(), wineServer.toString(), option);
            }
            try {
                command.exec();
                if (!command.waitFor(3, TimeUnit.SECONDS)) {
                    command.stop(true);
                    Log.w(TAG, "wineserver " + option + " timed out.");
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
}
