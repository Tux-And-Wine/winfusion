package com.winfusion.feature.launcher;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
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
     * wineserver 的运行时目录名，位于 wine 构建时写死的临时目录下。
     * <p>
     * <b>不是 {@code <WINEPREFIX>/.wineserver}</b>：内置的 arm64ec / x86_64 两份 wine 在编译时
     * 就把 {@code TMPDIR} 定成了 {@code <rootfs>/usr/tmp}（本包即
     * {@code /data/data/com.winfusion/files/rootfs/usr/tmp}）。这一点可以直接从二进制里看到：
     * </p>
     * <pre>
     * strings bin/wineserver | grep 'usr/tmp'
     * /data/data/com.winfusion/files/rootfs/usr/tmp/.wineserver
     * /data/data/com.winfusion/files/rootfs/usr/tmp/wine-%lx-esync
     * </pre>
     * <p>
     * 该目录下按「前缀目录的 dev + ino」再分一层 {@code server-<dev hex>-<ino hex>}，里面只有
     * 两个文件：{@code socket}（unix socket）与 {@code lock}（锁文件）。目录名带 dev/ino 是
     * 为了同一个前缀经不同挂载点访问时也能区分，对我们没有用 —— 所以下面按前缀枚举，
     * 不去自己算 dev/ino（经软链走一遍 {@code stat} 与 wine 的 {@code fstat} 未必字面相同）。
     * </p>
     * <p>
     * {@code <WINEPREFIX>/.wineserver} 只作为后备：那是另一种构建方式（例如打了
     * {@code #ifdef __ANDROID__} 补丁、把目录放进前缀的包）可能采用的位置。两条路径都看，
     * 是为了换 wine 包以后不会再退化成「看不到目录 → 以为没有会话 → 永远不清」。
     * </p>
     */
    private static final String SERVER_BASE_DIR = ".wineserver";
    /** server 子目录名前缀。 */
    private static final String SERVER_DIR_PREFIX = "server-";
    /** 锁文件名：活着的 server 对它持排他 fcntl 锁，直到进程退出。 */
    private static final String SERVER_LOCK_NAME = "lock";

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
     * 正常路径上用不到它：{@code -k} 返回时锁已经放开，调用方先自己在进程内探一次锁
     * （见 {@link #isServerRunning}），探到没有就不必再起这一份 {@code -w} 了。
     * 它只剩一条用途 —— {@code -k} 轮询到 20 次仍被锁着、补了 SIGKILL 就返回的那种极端情况，
     * 锁可能还被短暂持有，这里再等一手。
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
     * 动手之前先在进程内探一次锁（{@link #isServerRunning}）：本前缀压根没有 server 在跑时
     * 直接返回，一个子进程都不拉起。这一条很要紧 —— 这条路径在一次启动里会被走四回，而通常
     * 只有第一回真有会话要收。
     * </p>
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
        Path prefixDir = profile.getContainer().getWinePrefixDir();
        // WINEPREFIX 显式给出：这份 env 由 LaunchPlan 拼出来，顺序或用户编辑都可能让它缺失，
        // 而缺失的表现是「静默地不清理」。
        String prefix = prefixDir.toString();

        // 先问一句「到底有没有在跑」，没有就直接回去。
        // 一次启动会走到这里四次（WineConfigure、WinComponentsConfigure、DirectXWrapperConfigure、
        // Launcher.launch），而其中只有第一次可能真有会话要收 —— 那时 wineboot 刚把 server 拉起来。
        // 原先每次都照跑 -k 与 -w，等于一次启动要拉起 8 个 wineserver 进程（x86_64 下每个还要
        // 先过一遍 box64），其中 7 个是纯粹的空转。
        if (!isServerRunning(profile))
            return;

        Path wineServer = locateWineServer(profile);
        if (wineServer == null) {
            // 这里绝不能再默默返回：找不到 wineserver 等于「容器停止时什么都不清」，
            // 而现象要到下一次启动（连上残留会话）才暴露，排查时看不到任何线索。
            Log.e(TAG, "wineserver not found (wineHome=" + profile.getWineHome()
                    + ", wineBinary=" + profile.getWineBinaryPath()
                    + "); stale wine processes will be left behind.");
            return;
        }

        String wineServerPath = wineServer.toString();

        for (String option : new String[]{"-k", "-w"}) {
            // -k 自己就是「查锁 → 发 SIGINT → 轮询到锁放开」，正常返回时锁已经放开，注册表随之
            // 落盘。所以这一份 -w 在正常路径上等不到任何东西，只剩一次进程启动的开销。
            // 只有 -k 轮询到 20 次仍被锁着、补了 SIGKILL 就返回的那条路（见下方 KILL_TIMEOUT
            // 的注释），锁可能还被短暂持有，那时才需要它再等一手。
            if ("-w".equals(option) && !isServerRunning(profile))
                break;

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
     * 是否真的有一个 wineserver 在跑。
     * <p>
     * 判据完全照 wine 自己那一套：活着的 server 从启动到退出，一直持有
     * {@code <server dir>/lock} 上的排他 fcntl 写锁（{@code server/request.c} 的
     * {@code create_server_lock} + {@code acquire_lock}，注释里写明「holds the lock until the
     * process exits」）。所以「这把锁能不能拿到」就等于「server 在不在」：
     * </p>
     * <ul>
     *     <li>{@code tryLock()} 返回 null —— 锁被别人持有，server 活着；</li>
     *     <li>{@code tryLock()} 拿到锁 —— 没有 server（或它崩溃了，锁随进程消失而释放），
     *         立刻放开并返回，不动文件内容，也不像 server 那样去 unlink socket。</li>
     * </ul>
     * <p>
     * <b>为什么不扫 /proc、也不调 pgrep</b>：一是要多拉一个进程（x86_64 下还要过 box64），
     * 而这正是要省掉的东西；二是 Android 上能否看到别的 pid 取决于 hidepid 与 SELinux，
     * 名字匹配也容易误伤。锁文件是 wine 自己给出的、唯一权威的就绪判据，一次 {@code open}
     * 加一次 {@code fcntl} 就够，没有进程启动开销，也不受进程可见性影响。
     * </p>
     * <p>
     * 查不清时（例如目录读不了）按「在跑」处理：多跑一次 {@code -k} 只是慢一点，
     * 而漏掉一次清理会把残留会话留到下一次启动，那才是真的故障。
     * </p>
     *
     * @param profile 本次启动的配置；运行时目录由它推出
     */
    private static boolean isServerRunning(@NonNull Profile profile) {
        for (Path baseDir : serverBaseDirs(profile)) {
            if (isServerRunningIn(baseDir))
                return true;
        }
        return false;
    }

    /**
     * 枚举一份 wine 可能使用的运行时根目录。
     * <p>
     * 第一条是内置 wine 的构建期 {@code TMPDIR}，见 {@link #SERVER_BASE_DIR} 的注释；第二条是
     * 把运行时目录放进前缀的构建方式。两条都查，换 wine 包以后就不会因为路径猜错而静默跳过清理。
     * </p>
     */
    @NonNull
    private static List<Path> serverBaseDirs(@NonNull Profile profile) {
        List<Path> dirs = new ArrayList<>(2);
        addIfAbsent(dirs, profile.getRootfs().getTmpDir().resolve(SERVER_BASE_DIR));
        addIfAbsent(dirs, profile.getContainer().getWinePrefixDir().resolve(SERVER_BASE_DIR));
        return dirs;
    }

    private static void addIfAbsent(@NonNull List<Path> dirs, @NonNull Path path) {
        Path normalized = path.normalize();
        if (!dirs.contains(normalized))
            dirs.add(normalized);
    }

    /**
     * {@code baseDir} 下有没有活着的 server。
     *
     * @return 目录不存在时为 false；目录读不了时按「在跑」处理（true），宁可多清一次
     */
    private static boolean isServerRunningIn(@NonNull Path baseDir) {
        if (!Files.isDirectory(baseDir))
            return false;

        try (DirectoryStream<Path> dirs =
                     Files.newDirectoryStream(baseDir, SERVER_DIR_PREFIX + "*")) {
            for (Path dir : dirs) {
                Path lockFile = dir.resolve(SERVER_LOCK_NAME);
                if (Files.isRegularFile(lockFile) && isLocked(lockFile))
                    return true;
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to inspect wineserver lock under " + baseDir
                    + ", assuming a server is running.", e);
            return true;
        }
        return false;
    }

    /**
     * 清掉上一轮会话留下的运行时残骸。
     * <p>
     * 只在确认没有活着的 server 之后才动 {@code .wineserver} 目录：那个目录归 server 所有，
     * 把它从活着的 server 脚下抽走只会让清理更难做。{@code wine-*-esync} 是客户端之间的同步
     * 文件（见 {@link #SERVER_BASE_DIR} 里那条字符串），进程退出后就是垃圾，可以直接删。
     * </p>
     * <p>
     * <b>不动 PulseAudio 的 {@code pid} / {@code native}</b>：那两个归
     * {@code PulseAudioServer} 管（它要按 pid 文件判断守护进程是否真的活着），这里重复清理会
     * 把正在使用的运行时状态删掉。
     * </p>
     *
     * @param profile 本次启动的配置
     */
    public static void cleanRuntime(@NonNull Profile profile) {
        // 只要还有任何一个 server 活着就整体跳过：运行时目录是共享的，esync 文件名里又看不出
        // 它属于哪个前缀，贸然删掉可能正好抽掉另一个还在用的会话。
        if (isServerRunning(profile)) {
            Log.w(TAG, "wineserver is still running, keeping runtime files for it.");
            return;
        }

        for (Path baseDir : serverBaseDirs(profile)) {
            try {
                FileUtils.deletePath(baseDir);
            } catch (IOException e) {
                Log.w(TAG, "Failed to remove stale wineserver dir " + baseDir + ".", e);
            }
        }

        Path tmpDir = profile.getRootfs().getTmpDir();
        if (!Files.isDirectory(tmpDir))
            return;

        try (DirectoryStream<Path> entries =
                     Files.newDirectoryStream(tmpDir, "wine-*-esync")) {
            for (Path entry : entries)
                Files.deleteIfExists(entry);
        } catch (IOException e) {
            Log.w(TAG, "Failed to clean stale wine runtime files under " + tmpDir + ".", e);
        }
    }

    /**
     * 清空 rootfs 的 tmp 目录（{@code rootfs/usr/tmp}）。
     *
     * <p>wineserver 的运行时目录、{@code wine-*-esync}、Wayland / SHM socket、PulseAudio 的
     * {@code pid} 与 {@code native} socket，以及 wine 自身作为 {@code TMPDIR} 留下的临时文件，
     * 全都落在这个目录里。容器起来之后它们会立刻被写入，所以清理只能放在启动之前：每次启动
     * 前把整个目录清空，这一次从头开始，上一轮异常退出留下的垃圾不会再一直堆着。</p>
     *
     * <p>清不掉只记日志，不拦启动。</p>
     *
     * @param profile 本次启动的配置；tmp 目录由它推出
     */
    public static void cleanTmpDir(@NonNull Profile profile) {
        Path tmpDir = profile.getRootfs().getTmpDir();
        try {
            FileUtils.clearDirectory(tmpDir);
        } catch (IOException e) {
            Log.w(TAG, "Failed to clean tmp dir " + tmpDir + ".", e);
        }
    }

    /**
     * {@code lockFile} 上是否已有别的进程持有排他锁。
     * <p>
     * 用 {@code tryLock()} 顶替 wine 那边的 {@code F_GETLK}：两者都落到同一种 POSIX 记录锁上，
     * 范围也重叠（wine 锁 {@code [0,1]}，这里锁整个文件），所以「拿不到＝有人在跑」成立。
     * </p>
     * <p>
     * 打开时只给 {@code READ} + {@code WRITE}，<b>绝不带 {@code CREATE} / {@code TRUNCATE}</b>：
     * 锁文件不存在就说明没有 server，没必要替它造一个；{@code TRUNCATE} 更会把 wine 正在用的
     * 文件截掉。
     * </p>
     */
    private static boolean isLocked(@NonNull Path lockFile) {
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null)
                return true;
            lock.release();
            return false;
        } catch (OverlappingFileLockException e) {
            // 本进程已经持有这把锁：不该发生，按「在跑」处理，宁可多清一次。
            return true;
        } catch (IOException e) {
            Log.w(TAG, "Failed to test lock " + lockFile + ", assuming it is held.", e);
            return true;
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
