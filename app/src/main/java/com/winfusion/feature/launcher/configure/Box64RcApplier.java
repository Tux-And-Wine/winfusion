package com.winfusion.feature.launcher.configure;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.winfusion.R;
import com.winfusion.core.box64.Box64RcManager;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;

/**
 * 把容器选中的 box64rc 写到 Box64 真正读取的位置。
 *
 * <p>两种构建读取的位置不同：x86_64 容器里的 {@code box64}（ELF）读 {@code $HOME/.box64rc}，
 * 即容器数据目录下的 {@code .box64rc}；ARM64EC 下的 {@code box64ec.dll} / {@code wowbox64.dll}
 * 只读 {@code %USERPROFILE%\.box64rc}，即前缀里的 {@code drive_c/users/tux/.box64rc}。后者不能
 * 靠 {@code BOX64_RCFILE}：Windows 构建里那条路径不参与加载。</p>
 *
 * <p>每次启动先清掉两处旧文件，再按当前架构写入一处；选择内置（或两层都用 FEX）时只清不写。
 * 文件缺失或写入失败只上报警告，不拦启动。</p>
 */
public final class Box64RcApplier {

    private static final String TAG = "Box64RcApplier";
    private static final String RC_FILE_NAME = ".box64rc";
    /**
     * 写进配置文件首行的标记注释。Box64 会忽略注释；清理时只删带这个标记的文件，
     * 用户自己放进容器的 .box64rc 会原样保留。
     */
    private static final String MANAGED_HEADER = "# Managed by WinFusion";

    private Box64RcApplier() {
    }

    /**
     * 落盘本次启动要用的 box64rc。
     *
     * <p>要在 Wine 前缀就绪之后调用（{@code Launcher#configureComponents()} 之后）：
     * ARM64EC 的目标目录在 Wine 前缀里，由 wineboot 建出来。</p>
     *
     * @param profile     本次启动的配置
     * @param context     上下文
     * @param warningSink 不影响启动的问题上报出口，可为 null
     */
    public static void apply(@NonNull Profile profile, @NonNull Context context,
                             @Nullable Consumer<String> warningSink) {
        Container container = profile.getContainer();
        SettingWrapper wrapper = profile.getSettingWrapper();
        boolean arm64EC = profile.isArm64EC();
        boolean usesBox64 = !arm64EC
                || wrapper.isContainerBox64EcSelected()
                || wrapper.isContainerWowBox64Selected();

        Path homeRc = container.getHomeDir().resolve(RC_FILE_NAME);
        Path userProfileRc = container.getWineUserProfileDir().resolve(RC_FILE_NAME);
        removeManagedRc(homeRc);
        removeManagedRc(userProfileRc);

        if (!usesBox64)
            return;

        String selected = wrapper.getContainerBox64RunControlFile();
        if (selected.isEmpty() || Box64RcManager.isReservedName(selected))
            return;

        Box64RcManager.Entry entry = Box64RcManager.find(context, selected);
        if (entry == null || entry.content().isBlank()) {
            warn(context, warningSink, R.string.launch_warning_box64_rc_missing);
            return;
        }

        Path target = arm64EC ? userProfileRc : homeRc;
        try {
            writeAtomically(target, MANAGED_HEADER + '\n' + entry.content());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to write box64 config file.", e);
            warn(context, warningSink, R.string.launch_warning_box64_rc_write);
        }
    }

    /**
     * 只删除本应用写过的 .box64rc（首行带标记注释）；用户自己放进容器的文件原样保留。
     */
    private static void removeManagedRc(@NonNull Path rcPath) {
        if (!Files.isRegularFile(rcPath))
            return;
        try {
            try (BufferedReader reader = Files.newBufferedReader(rcPath, StandardCharsets.UTF_8)) {
                if (!MANAGED_HEADER.equals(reader.readLine()))
                    return;
            }
            Files.deleteIfExists(rcPath);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to remove managed config file: " + rcPath, e);
        }
    }

    private static void writeAtomically(@NonNull Path target, @NonNull String content)
            throws IOException {
        Path parent = target.getParent();
        if (parent != null)
            Files.createDirectories(parent);
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(temp, content.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void warn(@NonNull Context context,
                             @Nullable Consumer<String> warningSink,
                             @StringRes int messageId) {
        String message = context.getString(messageId);
        Log.w(TAG, message);
        if (warningSink != null)
            warningSink.accept(message);
    }
}
