package com.winfusion.feature.launcher;

import static com.winfusion.core.wayland.Constants.*;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.winfusion.R;
import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.fs.CacheDirectory;
import com.winfusion.core.net.WfNetDriver;
import com.winfusion.core.net.WfNicIdentity;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.shm.SHMDriverType;
import com.winfusion.core.shm.SHMServer;
import com.winfusion.core.shm.SHMServerCallback;
import com.winfusion.core.shm.driver.BaseSHMDriver;
import com.winfusion.core.shm.driver.GameControllerDriver;
import com.winfusion.core.shm.driver.OpenDriver;
import com.winfusion.core.shm.exception.SHMDriverException;
import com.winfusion.core.shm.exception.SHMServerException;
import com.winfusion.core.wayland.Weston;
import com.winfusion.core.wayland.WestonConfig;
import com.winfusion.core.wayland.WestonSurfaceView;
import com.winfusion.core.wayland.WestonInput;
import com.winfusion.core.wayland.exception.WaylandException;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.event.MouseButtonEvent;
import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.MouseScrollEvent;
import com.winfusion.feature.input.controller.AndroidGameControllerRouter;
import com.winfusion.feature.input.controller.shm.WfControllerDriver;
import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.key.AndroidKeymap;
import com.winfusion.feature.input.key.StandardButton;
import com.winfusion.feature.input.key.StandardKey;
import com.winfusion.feature.input.key.WaylandButtonKeymap;
import com.winfusion.feature.input.key.WaylandKeymap;
import com.winfusion.feature.input.overlay.OverlayController;
import com.winfusion.feature.input.overlay.OverlayView;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.feature.launcher.audio.FluidSynthServer;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.launcher.configure.AudioSession;
import com.winfusion.feature.launcher.configure.Box64Configure;
import com.winfusion.feature.launcher.configure.Box64RcApplier;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.Configure;
import com.winfusion.feature.launcher.configure.DirectXWrapperConfigure;
import com.winfusion.feature.launcher.configure.GraphicsDriverConfigure;
import com.winfusion.feature.launcher.configure.RootfsConfigure;
import com.winfusion.feature.launcher.configure.WinComponentsConfigure;
import com.winfusion.feature.launcher.configure.WineConfigure;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.launcher.log.WineLogFile;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.hud.shm.WfHudDriver;
import com.winfusion.feature.taskmanager.shm.WfHelperDriver;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class Launcher {

    private static final String TAG = "Launcher";
    /**
     * 随应用分发的 Windows 程序装进前缀的哪里：{@code drive_c/windows}。
     *
     * <p>Windows 目录本来就在 PATH 里，所以容器里任何程序都能只按名字找到它 ——
     * 桌面壳由 {@code winfusionhelper.exe /exec wfm.exe} 起，命令行里不拼绝对路径；
     * 测试工具（Tux-Tools.exe）同理，开始菜单条目按 {@code C:\windows\Tux-Tools.exe}
     * 指过来，不走 {@code Z:} 盘。</p>
     */
    private static final String WINDOWS_DIR = "drive_c/windows";
    private static final String WFM_FILE_NAME = "wfm.exe";
    private static final String TUX_TOOLS_FILE_NAME = "Tux-Tools.exe";
    /**
     * 容器侧共享内存文件所在的目录（{@code helper.shm} / {@code net.shm} /
     * {@code controller.shm}）。安卓 HUD 的 {@code hud.shm} 不在这里，放在 rootfs 的
     * {@code usr/tmp}。
     *
     * <p>各 shm 驱动类自己也会建目录，启动时在这里统一建一次：容器侧的
     * helper / wine 侧一上来就要 {@code OpenFileMapping}，不能指望它们等到某个驱动
     * 第一次写文件时才把目录建出来。</p>
     */
    private static final String SHM_DIR_IN_PREFIX = "drive_c/winfusion";
    private static final Object INSTALL_LOCK = new Object();
    /**
     * 鼠标按键的 evdev 扫描码区间（{@code BTN_LEFT}=0x110 … {@code BTN_TASK}=0x117）。
     * 有的 ROM 把鼠标右键合成成返回键时会把 source / device 抹掉，只剩扫描码能认出它
     * （见 {@link #isMouseKeyEvent}）。
     */
    private static final int BTN_MOUSE_SCANCODE_FIRST = 0x110;
    private static final int BTN_MOUSE_SCANCODE_LAST = 0x117;

    /**
     * 等 shm 与 weston 就绪的上限。
     * <p>
     * 就绪判据是两条 unix socket 都出现（见 {@link #launch}），正常 200~400ms 就返回；
     * 这个值只是起不来时的兜底，与改造前那个固定睡眠的时长一致，所以最坏情况没有变慢。
     * </p>
     */
    private static final long RUNTIME_READY_TIMEOUT_MS = 1000;

    /** 等就绪时的轮询间隔。 */
    private static final long RUNTIME_READY_POLL_MS = 20;

    private final Profile profile;
    private final WaylandKeymap waylandKeymap;
    private final AndroidKeymap androidKeymap;
    private final WaylandButtonKeymap waylandButtonKeymap;
    private final Context context;
    private final AndroidGameControllerRouter controllerRouter;
    private final AtomicBoolean cleaning = new AtomicBoolean();
    private ThreadPoolExecutor executor;
    private Callback callback;
    private SHMServer shmServer;
    /**
     * 下面这几个引用都由启动线程写、由主线程（输入派发）读，所以必须是 volatile：
     * 不加的话主线程可能一直看不到 {@code westonInput} 已经建好（输入静默失效），
     * 或者看到的是 {@code westonSurfaceView} 被 {@link #clean()} 清空之前的旧值。
     */
    private volatile Weston weston;
    private volatile WestonInput westonInput;
    private volatile WestonSurfaceView westonSurfaceView;
    /**
     * 容器当前按下的鼠标按键，位掩码见 {@link #buttonBit}。
     *
     * <p>Android 对鼠标主键的报法不统一：多数是"提升"成触摸的 {@code ACTION_DOWN}，也有系统
     * 再补一个 {@code BUTTON_PRIMARY} 的 {@code ACTION_BUTTON_PRESS}。两条路都收就会一次点击
     * 按下两次（双击、拖拽中断），所以记着每个键的状态、只发真的变化（见
     * {@link #sendMouseButton}）。
     */
    private int pointerButtonsDown;
    /**
     * 屏幕上的鼠标控件（触摸板、虚拟鼠标键）当前按下的键，位掩码同 {@link #buttonBit}。
     *
     * <p>和外接鼠标的 {@link #pointerButtonsDown} 分开记账：两者是独立的输入源，
     * 外接鼠标某个键的抬起事件丢了（窗口失焦、捕获被系统收走）不能把屏幕上虚拟
     * 鼠标的点击也一起卡死。各来源内部仍然只发真实的状态变化。</p>
     */
    private int virtualButtonsDown;
    /**
     * 滚轮的累计量，单位是"格"（正数＝向下 / 向右滚），不满一格先攒着。两个轴各一份。
     *
     * <p>只发连续值是滚不动的：客户端那边的 {@code wl_pointer.axis} 处理是空的——Wine 的
     * {@code wayland_pointer.c} 里 {@code pointer_handle_axis()} 是个空函数，它只认
     * {@code axis_value120} / {@code axis_discrete}，也就是"滚了几格"这个整数。所以连续量要
     * 攒够一格才发一次离散量（见 {@code onMouseScrollEvent}）；鼠标滚轮一格一格地报，攒的
     * 作用主要是把高分辨率滚轮的小数攒成整格。
     */
    private float scrollAccumulatorY;
    private float scrollAccumulatorX;
    /**
     * 已经向系统请求过指针捕获（见 {@link #ensurePointerCapture}）。
     *
     * <p>捕获的真实状态由 {@link #onPointerCaptureChanged} 回填：窗口丢焦点时系统会把捕获
     * 收走并回调一次 false，所以下次鼠标一动会重新请求，不会卡在"以为还拿着"。
     */
    private boolean pointerCaptureRequested;
    /**
     * 上一次请求指针捕获的时刻，用来给「请求了但系统没给」的兜底重试限流。
     *
     * <p>{@link #pointerCaptureRequested} 只表示"发出过请求"，请求可能被系统静默丢掉
     * （窗口没焦点时服务端直接 return，不回调），也可能还在异步途中。这里按系统实际的
     * {@code hasPointerCapture()} 判断，没拿到就隔 {@link #POINTER_CAPTURE_RETRY_MS}
     * 再要一次，避免标记一直为 true 把后续请求全挡掉。
     */
    private long pointerCaptureRequestedAt;
    /**
     * 已经送进容器、还没有松开的那些外接键盘按键。
     *
     * <p>抬起事件靠不住：窗口失去焦点、容器收尾时，按着的那几个键的 {@code ACTION_UP}
     * 不会再来。不补上的话容器里就一直"按着"——最典型的是 Ctrl 或 Shift 卡住，之后按什么
     * 键都带着那个修饰键，组合键全跟着变形，看起来像"组合键坏了"。
     * 要松开的时候走 {@link #releasePhysicalKeys()}。
     */
    private final EnumSet<StandardKey> physicalKeysDown = EnumSet.noneOf(StandardKey.class);
    /**
     * 当前这一串鼠标触摸（{@code ACTION_DOWN} 起、{@code ACTION_UP} 止）按下的是哪个键。
     * 抬起时问不出是哪个键松了，只能靠按下时记下来的这个（见 {@link #touchButtonOf}）。
     */
    private StandardButton touchMouseButton = StandardButton.BtnLeft;
    /**
     * {@link WestonSurfaceView} 在屏幕上的位置，用来把鼠标的屏幕坐标换算成容器坐标
     * （见 {@link #outputX}）。只在主线程（输入派发）读写。
     */
    private final int[] surfaceViewLocation = new int[2];
    /**
     * 指针事件的合批窗口，见 {@link #queuePointer}。
     *
     * <p>8 毫秒就是 125 Hz，和 120 Hz 的屏幕一致，指针滞后看不出来。
     *
     * <p>不要再往大里调来换帧率：这里攒会把送给合成器的 motion 一起推迟，而合成器是用
     * 它自己收到的 motion 跟踪并绘制光标的，于是光标跟着卡。要压事件条数就压容器里那一侧
     * （wine 的 WAYLAND_MOTION_FLUSH_MS，光标由合成器画、不等 wine）。
     */
    private static final long POINTER_FLUSH_INTERVAL_MS = 8;
    /**
     * 送指针事件进容器的专用线程。
     *
     * <p>送一条事件是一次跨库调用，最后落在容器的 ring buffer 上并唤醒合成器主循环。这条链路
     * 原来是跑在主线程上的，而主线程每帧还有遍历和绘制要跑：攒批那个定时任务只能排队
     * 等着，所谓 8 毫秒的窗口实际可能被拖到几十毫秒，指针跟着一起晚。
     * 挪到这里之后窗口才是真的 8 毫秒，主线程忙不忙都不影响。
     *
     * <p>按键与滚轮也走这条线程：它们必须排在对应的移动之后（点击落在哪个位置取决于前面那条
     * motion），分成两条线程就得再补一次跨线程同步，不如让它们天然按序。
     */
    private final HandlerThread pointerThread = new HandlerThread("winfusion-pointer");
    private final Handler pointerHandler;
    {
        pointerThread.start();
        pointerHandler = new Handler(pointerThread.getLooper());
    }
    private final Runnable pointerFlushTask = this::flushPointer;
    /**
     * 保护下面四个字段：主线程往里攒，指针线程取走发出去。
     *
     * <p>没有竞争时一把锁的代价可以忽略，而这些字段每条指针事件都要碰，出一点竞态就是位置
     * 错乱或事件丢失，不值得为了省这点开销去设计无锁结构。
     */
    private final Object pointerLock = new Object();
    /** 已经排了一个 {@link #pointerFlushTask}，还没到时间。 */
    private boolean pointerFlushScheduled;
    /** 那次 flush 是何时排下去的（{@link SystemClock#uptimeMillis}）。 */
    private long pointerFlushScheduledAt;
    /**
     * 排下去的 flush 超过这么久还没跑，就当作指针线程卡住：当场发一次再重排。
     *
     * <p>标记一直为 true 时 {@link #queuePointer} 不会再排新任务，于是之后所有位移都只攒不发，
     * 表现就是「指针只能动一下」，只能重开容器。这条兜底宁可多发一次，也不让标记卡住。
     */
    private static final long POINTER_FLUSH_STALL_MS = 1000;
    /**
     * 指针捕获没拿到时的重试间隔。
     *
     * <p>一次请求的授予一般一帧内就回来；超过这个时间还没拿到，就当那次请求落空了
     * （被系统丢掉或时序错开），再要一次。不能用一次性的标记死等：相对鼠标在没有捕获时
     * 连悬停事件都收不到，标记卡住就再也没有事件来触发重试，表现为鼠标彻底不动。
     */
    private static final long POINTER_CAPTURE_RETRY_MS = 200;
    /** 合批窗口里容器收尾，位移被丢掉时打点的限流字段。 */
    private long pointerDropLoggedAt;
    private int pointerDropCount;
    /** 没焦点导致捕获申请被跳过时打点的限流字段。 */
    private long pointerCaptureDeniedLoggedAt;
    /**
     * 攒着还没发出去的那一条指针事件。类型取 {@code WESTON_POINTER_MOTION_*}，
     * {@code -1} 表示没有挂起的东西。
     */
    private int pendingPointerType = -1;
    private float pendingPointerX;
    private float pendingPointerY;
    /** 是否已经向合成器送过至少一次指针位置（见 emitMouseButton 的首次落位）。 */
    private boolean pointerPositionSent;

    /**
     * 上一次真正送进容器的指针位置（输出坐标，已经过灵敏度放大）。
     *
     * <p>绝对坐标那条路要靠它算"这一小段位移"，放大后再叠加回去。{@code NaN}
     * 表示还没发过，第一条只用来记录、不做放大（否则会从 (0,0) 一下跳过来）。
     * </p>
     */
    private float lastPointerX = Float.NaN;
    private float lastPointerY = Float.NaN;
    /**
     * 容器是否已经起到"能收输入"的程度，见 {@link #inputReady()}。
     *
     * <p>外接键鼠的事件随时会来：鼠标一直在发悬停与移动，键盘插上后也随时可能有按键，
     * 而它们现在会一路走到合成器里。判据放在**合成器的输入通道已经可用**（shm 与 wayland
     * 两个 socket 出现）这一刻，而不是 wine 的桌面壳起来之后：合成器在 socket 出现前连
     * 事件循环都没有，那之前送进去只会被 ring buffer 拒收；而 socket 之后再等到 shell
     * 起来，中间那段时间用户已经在动了，位移会被整段丢掉（见启动线程里置位处的注释）。
     * 收尾时（{@link #clean()}）置回 false。
     */
    private volatile boolean containerRunning;
    private OverlayController overlayController;
    private OverlayView overlayView;
    private ShellExecutor shellExecutor;
    private ShellExecutor helperExecutor;
    /**
     * 容器日志缓冲器。
     * <p>
     * <b>必须在 Launcher 构造时就存在，不能在 {@link #startShell()} 里才创建。</b>
     * 日志弹窗是把实例当作构造参数绑定的（见
     * {@link com.winfusion.dialog.LogDialogFragment}），而 startShell() 之前还压着
     * SHM、Weston、1 秒等待与 wfm 安装——用户在容器起来之前点开「日志」，
     * 弹窗就会永久绑在 null 上：不注册监听、快照永远为空，
     * 之后 wine 写得再多也一个字都显示不出来。
     * </p>
     */
    private WineLog wineLog = new WineLog();
    private volatile boolean launched = false;
    private GameControllerDriver controllerDriver;
    /** 映射版手柄通道：与 controllerDriver（容器按需申请的 native 驱动）二选一。 */
    private WfControllerDriver controllerShmDriver;
    /**
     * 任务管理器的映射驱动。
     *
     * <p>与手柄那条一样，宿主先建好 {@code <prefix>/drive_c/winfusion/helper.shm}，容器里的
     * {@code winfusionhelper.exe} 直接对着同一块映射读写 —— 中间没有 socket、没有 ring、
     * 没有 unixlib、没有 JNI。进程表与命令都在映射里，见
     * {@link com.winfusion.feature.taskmanager.shm.WfHelperShm}。
     */
    private WfHelperDriver helperDriver;

    /**
     * 安卓侧 HUD 的映射驱动。
     *
     * <p>写方是容器里图形进程加载的 MangoHud 节点（{@code winfusion_hud.c}），不是
     * winfusionhelper.exe，所以单独用 {@code hud.shm}，与任务管理器那块映射无关。
     * 只有 unix 侧消费，文件放在 rootfs 的 {@code usr/tmp} 下；只有容器设置开了
     * 「安卓 HUD」才会创建并启动。</p>
     */
    private WfHudDriver hudDriver;

    /**
     * 网络配置的映射驱动。
     *
     * <p>容器里的 {@code nsiproxy} 靠它拿 IPv6 地址与 DNS 服务器 —— 这两样在 Android 上
     * 没有任何本地读法（{@code /proc/net} 不给用户态读）。其余字段容器自己能用 ioctl 与
     * sysfs 读；开着网卡伪装时另外置连接名、设备描述与 MAC，因为容器采得到、采出来却是
     * wlan0 那种一眼假的。
     *
     * <p>与手柄、任务管理器那两条一个道理：宿主先建好
     * {@code <prefix>/drive_c/winfusion/net.shm}，容器侧只读打开。区别是这条完全单向。
     */
    private WfNetDriver netShmDriver;

    /**
     * 创建启动器。
     *
     * @param execPath 从容器启动时直接运行的程序 DOS 路径；为 null 时运行默认的 wfm.exe
     */
    public Launcher(@NonNull Context context, @NonNull LaunchMode mode, @NonNull String uuid,
                    @Nullable String execPath) {
        // 只用于文件/资源访问，统一持有 application context，
        // 避免后台任务通过 Launcher 长期持有 Activity。
        this.context = context.getApplicationContext();
        profile = new Profile(mode, uuid, Paths.get(context.getFilesDir().getAbsolutePath()));
        profile.setExecPath(execPath);
        /* 路由要读容器设置里的摇杆校准开关，所以得在 profile 建好之后再构造。
         * 第三个参数是落盘回调：设置写进 Config 只是内存，写文件得由 profile 来做，
         * 少了它摇杆校准学到的量程活不过这一次会话。 */
        controllerRouter = new AndroidGameControllerRouter(context, profile.getSettingWrapper(),
                this::saveConfigQuietly);
        waylandKeymap = new WaylandKeymap();
        androidKeymap = new AndroidKeymap();
        waylandButtonKeymap = new WaylandButtonKeymap();
    }

    /**
     * 把容器/快捷方式的配置写进磁盘，失败只记日志。
     *
     * <p>给摇杆满量程校准用：校准值是在游戏过程中学到的，只能靠这个回调落盘。写失败不该
     * 影响正在运行的游戏（顶多是下次启动重新学一遍），所以吞掉异常。调用点已经被节流到
     * 每秒最多一次，并且只在学到更大的值时才触发，不会成为写盘热点。
     * </p>
     */
    private void saveConfigQuietly() {
        try {
            profile.saveConfig();
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to persist container config", e);
        }
    }

    public void launch(@NonNull Callback callback, @NonNull WestonSurfaceView westonSurfaceView,
                       @NonNull OverlayView overlayView) {

        if (launched)
            return;
        else
            launched = true;

        /* 上一次若是被系统直接杀掉的，容器进程可能还停在暂停状态（孤儿）。先把 wineserver
         * 唤醒一次再往下走，否则后面那句 wineserver -k 要一直等到超时。幂等，没有暂停过的
         * 时候只是多一次 /proc 遍历。 */
        WineSuspender.resume();

        executor = new ThreadPoolExecutor(16, 16, 30,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new ThreadPoolExecutor.AbortPolicy());
        this.callback = callback;
        this.westonSurfaceView = westonSurfaceView;
        this.overlayView = overlayView;
        overlayView.getController().setInputInterface(getInputInterface());
        // 覆盖层（虚拟按键 / 触摸板）的诊断日志接到容器日志上：写 logcat 在很多设备上会被整级
        // 过滤掉，而日志弹窗里的这些行用户一定看得到（触摸板判定"滚动 / 长按"就看它）。
        overlayView.getController().setLogSink(this::writeOverlayLog);

        executor.submit(() -> {
            try {
                // 先定位 wine 二进制：wineBinaryPath / wineHome 是下面 ensureBox64 与整条
                // Configure 链的硬前提，同时这一步按它的 ELF 架构决定走 FEX 还是 box64。
                // 架构判断本身已不再依赖先后顺序（Profile.isArm64EC() 在未探测时会自己读一次
                // ELF 头，见 WineBinaryUtils.ensureArchResolved），这里排在前面是为了路径。
                WineBinaryUtils.resolve(profile);
                SettingWrapper settingWrapper = profile.getSettingWrapper();
                // 导入的 WFP 包不能拿版本名去内置 assets 里找：Box64Configure /
                // GraphicsDriverConfigure 会自己从包目录读产物，这里识别到 WFP 就跳过
                // ensure，否则会因为没有同名 .tzst 直接中断启动。
                String box64Version = settingWrapper.getContainerBox64Version();
                if (!profile.isArm64EC() && !isWfpPackage(box64Version, WfpType.Box64))
                    BuiltinManager.ensureBox64(context, box64Version);
                String mesaVersion = pickMesaVersion(settingWrapper);
                if (!isWfpPackage(mesaVersion, WfpType.Mesa))
                    BuiltinManager.ensureMesa(context, mesaVersion);
            } catch (LauncherException e) {
                // wine 二进制找不到（包被删、换包没成功）：启动的硬前提，直接报错退出
                emit(cb -> cb.onLaunchFailed(e.getMessage()));
                return;
            } catch (IOException | CompressorException e) {
                emit(cb -> cb.onLaunchFailed(
                        "Failed to ensure builtin components: " + e.getMessage()));
                return;
            }
            checkDirs();
            if (!launched)
                return;

            // 上一轮若不是正常退出（被系统回收、划掉任务、进程被杀），clean() 里的清理根本没
            // 机会跑，残留的 wineserver 还在。必须在 configure 之前就收掉：WineConfigure 的
            // wineboot 与后面所有写注册表的步骤都会连上这个残留会话，而它的桌面壳早已不在，
            // 于是整条启动链无声无息地失败。这里只碰本容器自己的前缀，不影响别的容器。
            WineServerUtils.stop(profile, context);
            WineServerUtils.cleanRuntime(profile);
            if (!launched)
                return;

            // 每次启动前把共享的 tmp 整个清空：上一轮的 socket / pid / 临时文件都在里面，
            // 而容器一启动 wineserver 与 helper 就会立刻往里写，这是唯一能清干净的时刻。
            WineServerUtils.cleanTmpDir(profile);

            if (!configureComponents() || !launched)
                return;

            // box64rc 要落到容器 home 或 Wine 前缀里的用户目录：ARM64EC 那处目录由 wineboot
            // 在前面的配置阶段建出来，所以放在 configureComponents() 之后。失败只上报警告，
            // 不拦启动。
            Box64RcApplier.apply(profile, context,
                    message -> emit(cb -> cb.onWarning(message)));

            // configure 里的 wineboot 会重新拉起 server 来初始化前缀/写注册表；在起真正的
            // 桌面之前再收一次，保证 startShell 拿到的是一个干净的会话。
            WineServerUtils.stop(profile, context);
            if (!launched)
                return;

            emit(cb -> cb.onStageChanged(true, 0));

            try {
                // socket 与 wineserver/esync 残骸一并清掉：两个 unix socket 是「shm 与 weston
                // 已就绪」的判据（见下面的等待），上一轮的残留会让判据一开始就成立。
                // 删不掉不该拦住启动：合成器自己也会处理陈旧 socket。
                cleanRuntimeFiles();

                Path tmpDir = profile.getRootfs().getTmpDir();
                Path shmSocket = tmpDir.resolve(
                        LaunchPlan.SHM_SOCKET_NAME + "-" + LaunchPlan.SHM_SOCKET_ID);
                Path waylandSocket = tmpDir.resolve(
                        LaunchPlan.WAYLAND_SOCKET_NAME + "-" + LaunchPlan.WAYLAND_SOCKET_ID);

                startSHMServer();
                startControllerShmDriver();
                startHelperDriver();
                startHudDriver();
                startNetShmDriver();
                // 驱动建好之后再通知：挂在映射上的监听（安卓侧 HUD）要等这一刻
                emit(cb -> cb.onHelperDriverReady());
                if (!launched)
                    return;
                startWeston();
                if (!launched)
                    return;
                startControlsOverlay();

                // 等这两个 socket 出现，出现即往下走（实测 200~400ms）。
                // 以前这里固定睡 1 秒：起得快也要白等，起得慢又未必够。
                long readyDeadline = System.nanoTime()
                        + TimeUnit.MILLISECONDS.toNanos(RUNTIME_READY_TIMEOUT_MS);
                while (System.nanoTime() < readyDeadline) {
                    if (!launched)
                        return;
                    if (Files.exists(shmSocket) && Files.exists(waylandSocket))
                        break;
                    Thread.sleep(RUNTIME_READY_POLL_MS);
                }
                if (!launched)
                    return;
                // 两个 socket 都在＝合成器的事件循环已经跑起来、输入通道可以收事件。**从这里就要
                // 放行外接键鼠**（见 inputReady()）。
                //
                // 这条置位原来放在 startShell() 之后，可那之后还有 installWfm（复制 wfm.exe）
                // 与拉起 wine 两步，而这中间合成器的桌面背景与覆盖层早就已经在屏幕上、用户
                // 也已经能动了：那几秒里的位移全被判成"通道没就绪"丢掉，日志里只剩一行
                // 「指针通道没就绪，丢了 N 条位移」，而这行字原本只在收尾时才该出现。
                // 输入通道的判据是"合成器在不在收事件"，与 wine 的桌面壳起来没有关系；
                // socket 出现之前合成器连事件循环都没有，送进去也只会被 ring buffer 拒收。
                containerRunning = true;
                /* 容器侧那几个 shm 文件（helper.shm / net.shm / controller.shm）都落在这个目录，
                 * 这里先把目录建好。各 shm 驱动自己也会 createDirectories，但容器侧的
                 * helper 一上来就 OpenFileMapping，不该指望"某个驱动恰好先写过文件"。 */
                Files.createDirectories(profile.getContainer().getWinePrefixDir()
                        .resolve(SHM_DIR_IN_PREFIX));
                installWfm(context);
                installTuxTools(context);
                if (!launched)
                    return;
                startShell();
            } catch (Exception e) {
                emit(cb -> cb.onLaunchFailed(e.getMessage()));
                clean();
            }
        });
    }

    /**
     * 取 opengl / vulkan 配置中实际使用的 mesa 版本。
     * <p>
     * 「Vulkan Wrapper」不是驱动包，它的 so 与 ICD 都在 rootfs 里，值为
     * {@link Constants#BUILTIN_VULKAN_WRAPPER} 时不能当成包名去查内置 assets，
     * 否则 ensureMesa 会找一个不存在的 tzst 并抛错。
     * </p>
     */
    @NonNull
    private static String pickMesaVersion(@NonNull SettingWrapper wrapper) {
        String opengl = wrapper.getContainerGraphicsDriverOpenGL();
        String vulkan = wrapper.getContainerGraphicsDriverVulkan();
        if (!opengl.isEmpty() && !opengl.equals(Constants.BUILTIN_MESA_VERSION))
            return opengl;
        if (!vulkan.isEmpty() && !vulkan.equals(Constants.BUILTIN_MESA_VERSION)
                && !Constants.BUILTIN_VULKAN_WRAPPER.equals(vulkan)
                && !vulkan.startsWith(Constants.ADRENOTOOLS_DRIVER_PREFIX))
            return vulkan;
        return Constants.BUILTIN_MESA_VERSION;
    }

    /**
     * 该版本标识是否对应一个已安装的 WFP 包。
     * <p>
     * 内置组件的 ensure 方法按名字到 assets 里找 {@code builtin/.../<版本>.tzst}；
     * WFP 包的版本标识是 {@code info.json} 的 name，在内置 assets 里不存在，直接调用
     * 会以「找不到资产」中断启动。WFP 的产物由对应的 Configure 从包目录读取，所以
     * 识别到 WFP 就跳过内置组件的解压。
     * </p>
     *
     * @param identifier 配置里保存的版本标识
     * @param type       期望的组件类型
     * @return 是否是一个已安装的 WFP 包
     */
    private static boolean isWfpPackage(@NonNull String identifier, @NonNull WfpType type) {
        return !identifier.isEmpty()
                && ContentManager.getInstance().loadWfp(identifier, type) != null;
    }

    @NonNull
    private boolean configureComponents() {
        synchronized (INSTALL_LOCK) {
            // 顺序即因果：rootfs 先装好（后面全部依赖它）；模拟器与 wine 本体就位；
            // 音频要读音色库、要写注册表，得在 wine 前缀建好之后；图形与函数库最后覆盖。
            Configure[] configures = new Configure[]{
                    new RootfsConfigure(),
                    new Box64Configure(),
                    new WineConfigure(),
                    new AudioSession(),
                    new GraphicsDriverConfigure(),
                    new WinComponentsConfigure(),
                    new DirectXWrapperConfigure()
            };

            long[] configureSizes = new long[configures.length];
            long totalSize = 0;
            try {
                for (int i = 0; i < configures.length; i++) {
                    configureSizes[i] = configures[i].getArchiveSize(profile, context);
                    totalSize += configureSizes[i];
                }
            } catch (LauncherException e) {
                emit(cb -> cb.onLaunchFailed(e.getMessage()));
                return false;
            }

            final long totalArchiveSize = totalSize;
            emit(cb -> cb.onProgressChanged(0, totalArchiveSize));
            long completedSize = 0;
            for (int i = 0; i < configures.length; i++) {
                if (!launched)
                    return false;
                Configure configure = configures[i];
                long baseSize = completedSize;
                long plannedSize = configureSizes[i];
                configure.setProgressCallback((source, dest, archiveSize, currentRead) ->
                        emit(cb -> cb.onProgressChanged(
                                baseSize + Math.min(currentRead, plannedSize), totalArchiveSize)));
                // 不影响启动的问题（壁纸没画上、音频没起来）走这里：一条土司，不拦启动。
                configure.setWarningSink(message -> emit(cb -> cb.onWarning(message)));
                emit(cb -> cb.onStageChanged(false, configure.stageResId()));
                try {
                    configure.configure(profile, context);
                    completedSize += plannedSize;
                    final long finishedSize = completedSize;
                    emit(cb -> cb.onProgressChanged(finishedSize, totalArchiveSize));
                } catch (LauncherException e) {
                    /* 不影响启动的步骤失败时不要拦人：音频、壁纸、函数库覆盖、DirectX 封装
                     * 这些只让容器里某块功能不对，用户进去之后还能改设置再重试。以前一律
                     * onLaunchFailed，结果一个壁纸写不进去就弹死一个对话框、点完直接退出，
                     * 容器根本进不去。 */
                    if (!configure.isStartupCritical()) {
                        String detail = e.getMessage() == null ? "" : e.getMessage().trim();
                        String message = context.getString(R.string.launch_warning_step_failed,
                                detail.isEmpty() ? context.getString(R.string.unknown_error) : detail);
                        emit(cb -> cb.onWarning(message));
                        completedSize += plannedSize;
                        final long finishedSize = completedSize;
                        emit(cb -> cb.onProgressChanged(finishedSize, totalArchiveSize));
                        continue;
                    }
                    emit(cb -> cb.onLaunchFailed(e.getMessage()));
                    return false;
                }
            }
            return true;
        }
    }

    public void terminator() {
        /* 先唤醒再收尾：容器可能停在暂停状态（SIGSTOP），此时 wineserver 不响应任何请求，
         * clean() 里那句 wineserver -k 会一直等到超时；SIGKILL 能杀掉停住的进程，但那条
         * 路要多等好几秒，而且停住的 weston 也不会自己退出。 */
        WineSuspender.resume();
        if (!launched)
            return;
        else
            launched = false;
        clean();
    }

    @NonNull
    public InputInterface getInputInterface() {
        return inputInterface;
    }

    public void startControllerRouter() {
        controllerRouter.start();
    }

    public void releaseControllerInputs() {
        controllerRouter.releaseInputs();
    }

    @Nullable
    public WfHelperDriver getHelperDriver() {
        return helperDriver;
    }

    @Nullable
    public WfHudDriver getHudDriver() {
        return hudDriver;
    }

    /**
     * 获取当前容器的日志缓冲器。
     *
     * @return 日志缓冲器，容器启动前返回 null
     */
    @Nullable
    public WineLog getWineLog() {
        return wineLog;
    }

    /**
     * 覆盖层控件的诊断日志出口（见 {@code OverlayController#setLogSink}）。
     *
     * <p>每次现取 {@link #wineLog} 而不是把它的方法引用交给出去：容器收尾时这个字段会被换成新的
     * 实例，方法引用会一直指着那个已经关掉的旧实例，之后写进去的日志都被静默丢掉。
     *
     * @param message 日志内容
     */
    private void writeOverlayLog(@NonNull String message) {
        WineLog log = wineLog;
        if (log != null)
            log.write(message);
    }

    /**
     * 外接键鼠能不能往容器里送。
     *
     * <p>两个条件都要：合成器已经在收输入事件（{@link #containerRunning}，在启动线程等到
     * shm 与 wayland 两个 socket 出现时置位），以及合成器实例还在（{@link #westonInput}
     * 由 {@link #clean()} 置空）。
     *
     * <p>注意 <b>不是</b>"wine 的桌面壳已经起来"：通道的判据只到合成器这一层。把这条置位
     * 绑到 shell 上，那个窗口里的输入就会被整段丢掉（见启动线程里置位处的注释）。
     */
    private boolean inputReady() {
        return containerRunning && westonInput != null;
    }

    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        // 物理设备的返回键（鼠标右键被系统翻出来的那个、以及键盘上那个）必须在最前面摘出来，
        // 否则它一路走到 Android 的返回逻辑里：在容器里点一下右键就开抽屉/退出容器，而抽屉
        // 一开，WineActivity 那条"抽屉开着就不进容器"的守卫会把整条键鼠通道关掉（见
        // isPhysicalBackKey 的注释）。
        if (isPhysicalBackKey(event))
            return forwardPhysicalBackKey(event);
        // 手柄按键先试：它按 deviceId 认自己的设备，键盘的 deviceId 不在其中，会返回 false。
        if (controllerRouter.dispatchKeyEvent(event))
            return true;
        return forwardPhysicalKeyEvent(event);
    }

    public boolean dispatchGenericMotionEvent(@NonNull MotionEvent event) {
        if (forwardMouseMotion(event))
            return true;
        if (forwardMouseButton(event))
            return true;
        return controllerRouter.dispatchGenericMotionEvent(event);
    }

    /**
     * 这个返回键是不是鼠标 / 键盘这类外接设备发出来的。
     *
     * <p>Android 把鼠标右键翻成返回发生在 framework 的输入子系统里（ROM 改的是
     * {@code CursorButtonAccumulator::getButtonState()} / {@code MouseInputMapper}，让右键直接产出
     * 一个 {@code KEYCODE_BACK}）。事件到应用时"生成"已经完成，应用拦不到它，能做的只有消费它、
     * 把它还原成容器里的输入——这就是应用层能做的"屏蔽返回"。
     *
     * <p>判据顺序很要紧，**先看 {@code event.getSource()}**：
     *
     * <ol>
     * <li><b>source 带 mouse</b> ⇒ 就是那个右键返回。ROM 的
     * {@code PhoneWindowManager.interceptKeyBeforeQueueing()} 里判断"鼠标右键被映射为返回"用的
     * 正是 `event.getSource() == SOURCE_MOUSE`，跟着框架自己的判据走最稳。</li>
     * <li>只看<b>设备</b>是不够的：这类返回可能是策略层合成/注入的，那时
     * {@code getDevice()} 返回 <b>null</b>，按"设备非空且非虚拟"去认会整个漏掉。</li>
     * <li>键盘上那个返回键也归容器（＝Esc）：设备非虚拟、不是手柄。</li>
     * </ol>
     *
     * <p><b>注意</b>：判据**不是**扫描码：合成出来的返回带着鼠标的扫描码（{@code BTN_RIGHT} = 0x110），
     * "扫描码为 0 才算合成"认不出它。
     *
     * <p>系统自己注入的返回（手势导航、软键盘、SystemUI）走虚拟设备、source 不带 mouse，
     * 照旧留给界面开抽屉；手柄的返回也不摘——那是手柄用户打开抽屉（任务管理器 / 退出）的入口。
     */
    private static boolean isPhysicalBackKey(@NonNull KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK)
            return false;

        // ① 框架自己就是这么认的：source 带 mouse ⇒ 这是右键翻出来的返回。
        if (isMouseKeyEvent(event))
            return true;

        // ② 设备侧：键盘的返回键（设备非虚拟、非手柄）也给容器。
        InputDevice device = event.getDevice();
        if (device == null || device.isVirtual())
            return false;

        return !AndroidGameControllerRouter.isGameController(device);
    }

    /**
     * 这个按键事件来自鼠标。
     *
     * <p>三个信号，从强到弱，命中一个就算（有的 ROM 只留其中一个）：
     * <ol>
     * <li>事件自带的 {@code getSource()} 带 mouse——策略层合成的返回设备可能为 null，但 source 还在；</li>
     * <li>设备的 source 带 mouse；</li>
     * <li>扫描码落在鼠标按键区间：{@code BTN_LEFT}=0x110 … {@code BTN_TASK}=0x117。ROM 合成返回时
     * 可能把 source / device 一起抹掉，但原始扫描码常常留着。键盘的键码（{@code KEY_*}）都小于
     * 0x100，不会误命中。</li>
     * </ol>
     */
    private static boolean isMouseKeyEvent(@NonNull KeyEvent event) {
        if (isMouseSource(event.getSource()))
            return true;

        InputDevice device = event.getDevice();
        if (device != null && isMouseSource(device.getSources()))
            return true;

        int scanCode = event.getScanCode();
        return scanCode >= BTN_MOUSE_SCANCODE_FIRST && scanCode <= BTN_MOUSE_SCANCODE_LAST;
    }

    private static boolean isMouseSource(int sources) {
        return (sources & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                (sources & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE;
    }

    /**
     * 把物理设备的返回键还原成容器里的输入：鼠标右键还原成右键，键盘的返回还原成 Esc。
     *
     * <p>两种都要在这里消费掉（返回 true）。放过去它就会变成 Android 的返回：开抽屉；而抽屉
     * 一打开，Activity 那条守卫就把整条键鼠通道关掉（{@code inputGoesToContainer()}），外面看到
     * 的就是"键盘完全进不去容器、长按和组合键也全都没反应"——一个右键，连带整块键盘失灵。
     *
     * <p>键盘的返回映射成 {@code Esc} 而不是放走：容器里那个键就是 Windows 的 Esc。抽屉改用
     * 触屏开（用户明确要求不再做宿主键）。
     *
     * <p>容器没起来之前不还原（返回 false）：那时候返回键该照旧开抽屉，否则容器半启动时
     * 点一下右键什么也做不了、还退不出去。
     */
    private boolean forwardPhysicalBackKey(@NonNull KeyEvent event) {
        if (!inputReady())
            return false;

        int action = event.getAction();
        boolean pressed;
        if (action == KeyEvent.ACTION_DOWN)
            pressed = true;
        else if (action == KeyEvent.ACTION_UP)
            pressed = false;
        else
            return false;

        // 长按产生的重复按下不再往下发：右键由 sendMouseButton 自己去重，Esc 没有重复的意义。
        if (pressed && event.getRepeatCount() != 0)
            return true;

        if (isMouseKeyEvent(event)) {
            sendMouseButton(StandardButton.BtnRight, pressed);
            return true;
        }

        // 和别的键盘键一样登记在按住名单里：窗口失焦时也要把它松开（见 releasePhysicalKeys）。
        if (pressed)
            physicalKeysDown.add(StandardKey.Esc);
        else
            physicalKeysDown.remove(StandardKey.Esc);

        inputInterface.onKeyboardEvent(new KeyboardEvent(
                pressed ? KeyState.Pressed : KeyState.Released, StandardKey.Esc));
        return true;
    }

    /**
     * 把外接键盘的按键转成容器的键盘事件。
     *
     * <p>Android 把外接（USB / 蓝牙 / 无线）键盘的按下与抬起送到 Activity 的
     * {@code dispatchKeyEvent}，而这里原来只把它转给手柄路由——手柄路由按 deviceId 认自己的
     * 设备，键盘的 deviceId 不在其中，于是每个按键都被原样退回给系统：容器里既没有
     * {@code wl_keyboard.key}，也没有任何地方留下痕迹，接上键盘按什么都没反应。
     *
     * <p>项目里已经有一条把 Android 键码转成容器键码的路（{@link #dispatchImeKeyEvent}，软键盘
     * 在用），这里复用它，并复用虚拟按键走的那条 {@link InputInterface#onKeyboardEvent} 通道，
     * 于是外接键盘与屏幕上的虚拟按键在容器看来完全一样。
     *
     * <p>只转发映射表里认得的键：音量、返回这一级的按键会落到 {@link StandardKey#None}，
     * 直接交回系统，否则键盘一接上就没法调音量。返回键本身不在这里——它在外层被
     * {@link #forwardPhysicalBackKey} 摘走了。
     *
     * <p>容器没起来之前一律不转发（见 {@link #inputReady()}）：返回 false 会让按键交回
     * 系统，半启动状态的容器不会再收到键盘事件。
     */
    private boolean forwardPhysicalKeyEvent(@NonNull KeyEvent event) {
        if (!inputReady())
            return false;

        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP)
            return false;

        StandardKey key = androidKeymap.toKey(event.getKeyCode());
        if (key == StandardKey.None)
            return false;

        boolean pressed = action == KeyEvent.ACTION_DOWN;
        // 长按产生的重复按下（getRepeatCount() > 0）一律**不转发、也不记账**。
        //
        // 不转发：容器里的重复来源是合成器给出的 wl_keyboard.repeat_info —— winfusion 后端把
        // kb_repeat_rate/kb_repeat_delay 设成 40/400（见 backend-winfusion/winfusion.c），Wine
        // 收到正的 rate 会用服务器端定时器按 Windows 原生方式自己重复（server/queue.c 的
        // key_repeat_timeout）。而从 Android 转发过来的重复按压到不了客户端：weston 的
        // notify_key() 对"已经在按下的键"会把再来的 PRESSED 直接丢掉（libweston/input.c 里那句
        // "Ignore server-generated repeats."）。
        //
        // 不记账更要紧：把它记进 physicalKeysDown，releasePhysicalKeys() 就会在失焦 / 抽屉 /
        // 编辑态时为一个"容器其实没按下过"的键补发松开，同一次按键在容器里于是变成"松开远多于
        // 按下"。设备日志正是这样：回车 75 次按下对 150 次松开，Z / X 更是 0 次按下却有 60 多次
        // 松开——按了没反应就是这么来的。
        if (pressed && event.getRepeatCount() != 0)
            return true;

        // 记下按住的键：抬起事件在窗口失焦/收尾时不会再来，要靠这份名单补松开（见
        // releasePhysicalKeys），否则 Ctrl 之类的修饰键会一直"按着"，组合键全跟着变形。
        if (pressed)
            physicalKeysDown.add(key);
        else
            physicalKeysDown.remove(key);

        inputInterface.onKeyboardEvent(new KeyboardEvent(
                pressed ? KeyState.Pressed : KeyState.Released, key));
        return true;
    }

    /**
     * 把还没松开的外接键盘按键全部补一个松开。
     *
     * <p>窗口失去焦点、容器收尾时，按着的那些键的抬起事件不会再来。容器里于是留着"Ctrl 还按着"
     * 这样的状态，之后每个键都带着它，组合键看起来就全坏了（这个状态还会跨窗口带过去）。
     *
     * <p>在容器起来之前调用无副作用（{@code onKeyboardEvent} 自己判空）。
     */
    public void releasePhysicalKeys() {
        if (physicalKeysDown.isEmpty())
            return;

        EnumSet<StandardKey> held = EnumSet.copyOf(physicalKeysDown);
        physicalKeysDown.clear();
        for (StandardKey key : held)
            inputInterface.onKeyboardEvent(new KeyboardEvent(KeyState.Released, key));
    }

    /**
     * 把鼠标的移动与滚动转成容器的指针事件。
     *
     * <p>屏幕上的触摸板控件只发按钮和相对位移，而实体鼠标根本不发触摸事件：它移动时 Android 报的是
     * {@link MotionEvent#ACTION_HOVER_MOVE}，滚动时是 {@link MotionEvent#ACTION_SCROLL}，两者都走
     * {@code dispatchGenericMotionEvent}，而这里原来只把摇杆事件转给手柄路由。
     *
     * <p>后果是指针从来没有过位置：一次点击是"按下 + 抬起"、前面没有任何移动，而 Weston 会把
     * **没有焦点的指针的按钮事件整个丢掉**（{@code weston_pointer_send_button()}，
     * {@code libweston/input.c:730}），焦点只由移动建立。客户端连一次 {@code wl_pointer.enter}
     * 都收不到，容器里的点击就全部落空——任务栏点不动、标题栏的按钮和右键菜单打不开、拖不动。
     *
     * <p>移动按绝对坐标转发，因为鼠标报的就是绝对坐标；放在手柄路由之前，手柄不受影响。
     * 容器没起来之前不转发（见 {@link #inputReady()}），事件照旧往下走。
     */
    private boolean forwardMouseMotion(@NonNull MotionEvent event) {
        if (!isMouse(event) || !inputReady())
            return false;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_MOVE -> {
                sendPointerAt(event);
                return true;
            }
            case MotionEvent.ACTION_SCROLL -> {
                sendWheelScroll(event);
                sendPointerAt(event);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * 滚轮（竖轴 + 横轴）。
     *
     * <p>Android 与容器对方向的约定不一样，而且两个轴还不同：
     * {@link MotionEvent#AXIS_VSCROLL} 正值是"向上滚"（把内容往下带），容器侧的
     * {@code wl_pointer.axis} 正值是"向下滚"——Wine 收到后要取负才写成
     * {@code MOUSEEVENTF_WHEEL} 的 {@code mouseData}，所以竖轴取负；
     * {@link MotionEvent#AXIS_HSCROLL} 正值向右，容器侧也是正值向右（Wine 横轴不取负），
     * 所以横轴照发。
     *
     * <p>值按"格"给（一格＝鼠标滚轮的一响），这既是 {@code wl_pointer.axis} 的单位，也是
     * {@code onMouseScrollEvent} 折算离散量的依据；屏幕上那个触摸板也走这里，它在
     * {@code TouchpadWidget} 里已经把像素换成了格。
     *
     * <p>以前只转竖轴、而且只发连续值，于是"滚轮完全没反应"：连续值到了 Wine 手里被那个空
     * 的 {@code pointer_handle_axis()} 丢掉，横轴连发都没发。
     */
    private void sendWheelScroll(@NonNull MotionEvent event) {
        float vertical = -event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (vertical != 0)
            inputInterface.onMouseScrollEvent(
                    new MouseScrollEvent(MouseScrollEvent.Dir.Vertical, vertical));

        float horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
        if (horizontal != 0)
            inputInterface.onMouseScrollEvent(
                    new MouseScrollEvent(MouseScrollEvent.Dir.Horizontal, horizontal));
    }

    /**
     * 把鼠标的按键（非主键）转成容器的指针按钮事件。
     *
     * <p>外接鼠标的**非主键**（右键、中键、侧键）在 Android 上是
     * {@link MotionEvent#ACTION_BUTTON_PRESS} / {@link MotionEvent#ACTION_BUTTON_RELEASE}，
     * 同样走 {@code dispatchGenericMotionEvent}；主键（左键）会被 Android 合成为触摸的
     * {@code ACTION_DOWN} / {@code ACTION_UP}，在 {@link #dispatchMouseTouchEvent} 里处理。
     * 这里原来只认 {@code ACTION_HOVER_MOVE} 与 {@code ACTION_SCROLL}，右键与中键于是落到
     * 手柄路由——那里同样按 deviceId 认设备——最后什么都没发生：右键菜单打不开。
     * 容器没起来之前不转发（见 {@link #inputReady()}），事件照旧往下走。
     */
    private boolean forwardMouseButton(@NonNull MotionEvent event) {
        if (!isMouse(event) || !inputReady())
            return false;

        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_BUTTON_PRESS && action != MotionEvent.ACTION_BUTTON_RELEASE)
            return false;

        StandardButton button = mouseButton(event.getActionButton());
        if (button == StandardButton.None)
            return false;

        // 主键（左键）正常走触摸那条路，但有的系统会为它再补一个 BUTTON_PRIMARY 的
        // ACTION_BUTTON_PRESS：不去重就是一次点击按下两次，"左键点起来怪怪的"。
        sendMouseButton(button, action == MotionEvent.ACTION_BUTTON_PRESS);
        return true;
    }

    /**
     * 鼠标主键（左键）走的是触摸路径，这里把它还原成鼠标按键。
     *
     * <p>Android 会把鼠标主键「提升」成触摸的主动作再发出去，所以左键的按下与抬起是
     * {@code ACTION_DOWN} / {@code ACTION_UP}，而不是 {@code ACTION_BUTTON_*}。这些事件在
     * Activity 的 {@code dispatchTouchEvent} 里最先到达，不拦下来的话会落进铺在画面上的
     * overlay 控件、被当成一根手指：接上鼠标点下去，要么什么都不发生，要么触发某个虚拟按键，
     * 而容器里既没有指针按下、也没有 {@code wl_pointer.enter}。
     *
     * <p>所以只要是鼠标的事件就一律拦下（返回 true，不再往下传）：容器起来了就转发成指针
     * 移动与按键，没起来（见 {@link #inputReady()}）就只是吞掉——放下去只会被 overlay 当成
     * 手指、按下一次虚拟按键，而那不是用户按下的东西。
     *
     * <p>转发时指针先落到鼠标所在的位置（容器里 pointer 的坐标来自绝对坐标转发，见
     * {@link #forwardMouseMotion}），再发按键。
     *
     * @return 事件是鼠标的、已被处理，不要再往下传
     */
    public boolean dispatchMouseTouchEvent(@NonNull MotionEvent event) {
        if (!isMouse(event))
            return false;

        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE &&
                action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL)
            return false;

        if (!inputReady())
            return true;

        switch (action) {
            case MotionEvent.ACTION_DOWN -> {
                // 指针先落到位再按下：Weston 会把"没有焦点的指针"的按钮事件整个丢掉，而焦点只由
                // 移动建立（见 forwardMouseMotion 的注释）。
                sendPointerAt(event);
                // 一般这里是左键，但有的系统会把右键 / 中键也合成成触摸发过来——这时
                // getButtonState() 里带着 BUTTON_SECONDARY / BUTTON_TERTIARY。一律当左键发
                // 就成了"右键变左键"，所以按它报的键来。
                touchMouseButton = touchButtonOf(event);
                sendMouseButton(touchMouseButton, true);
            }
            case MotionEvent.ACTION_MOVE ->
                    sendPointerAt(event);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 抬起时 getButtonState() 报的是"抬起之后"的状态，问不出是哪个键松了，
                // 所以松掉这一串触摸按下的那个（按下的那一刻记着，见上）。
                sendMouseButton(touchMouseButton, false);
            }
            default -> {
                return true;
            }
        }

        return true;
    }

    /**
     * 一次触摸串里按下的是哪个键。
     *
     * <p>鼠标主键被"提升"成触摸之后 {@code getButtonState()} 一般是 {@code BUTTON_PRIMARY}，
     * 但少数系统连右键 / 中键也这么发（{@code BUTTON_SECONDARY} / {@code BUTTON_TERTIARY}），
     * 还有一些报 0。默认左键，认得出别的就按别的来。
     */
    private static StandardButton touchButtonOf(@NonNull MotionEvent event) {
        StandardButton button = mouseButtonOfState(event.getButtonState());
        // 触摸串多数是主键，但也有系统报 0：认不出就按左键，别把点击整个丢掉（认成 None 会被
        // sendMouseButton 直接丢掉，左键就彻底没反应了）。
        return button == StandardButton.None ? StandardButton.BtnLeft : button;
    }

    /**
     * 从 {@code MotionEvent} 的按钮位掩码里认出按的是哪个键。
     *
     * <p><b>注意</b>：有的 ROM 把鼠标右键直接做成 {@code AMOTION_EVENT_BUTTON_BACK}（改的是
     * {@code CursorButtonAccumulator::getButtonState()}），既不是 `BUTTON_SECONDARY`、也不一定
     * 会另发一个 `KEYCODE_BACK`。这条必须一起认，否则那条路上的右键在应用侧完全看不见。
     */
    private static StandardButton mouseButtonOfState(int buttonState) {
        if ((buttonState & MotionEvent.BUTTON_BACK) != 0)
            return StandardButton.BtnRight;
        if ((buttonState & MotionEvent.BUTTON_SECONDARY) != 0)
            return StandardButton.BtnRight;
        if ((buttonState & MotionEvent.BUTTON_TERTIARY) != 0)
            return StandardButton.BtnMiddle;
        if ((buttonState & MotionEvent.BUTTON_PRIMARY) != 0)
            return StandardButton.BtnLeft;
        return StandardButton.None;
    }

    private static StandardButton mouseButton(int androidButton) {
        return switch (androidButton) {
            case MotionEvent.BUTTON_PRIMARY -> StandardButton.BtnLeft;
            case MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_BACK -> StandardButton.BtnRight;
            case MotionEvent.BUTTON_TERTIARY -> StandardButton.BtnMiddle;
            default -> StandardButton.None;
        };
    }

    /**
     * 把一个鼠标键的按下 / 抬起送进容器，同一个键的重复状态直接丢掉。
     *
     * <p>Android 对鼠标主键的报法不统一：多数是"提升"成触摸的 {@code ACTION_DOWN}，也有系统
     * 再补一个 {@code BUTTON_PRIMARY} 的 {@code ACTION_BUTTON_PRESS}。两条路都收就会一次点击
     * 按下两次——现象是"左键点起来怪怪的"（双击、拖拽中断）。这里记着每个键当前的状态，只有
     * 真的变了才发事件。
     */
    private void sendMouseButton(@NonNull StandardButton button, boolean pressed) {
        if (!inputReady())
            return;

        int bit = buttonBit(button);
        if (bit == 0)
            return;

        boolean down = (pointerButtonsDown & bit) != 0;
        if (down == pressed)
            return;

        pointerButtonsDown = pressed ? pointerButtonsDown | bit : pointerButtonsDown & ~bit;
        emitMouseButton(button, pressed, false);
    }

    /**
     * 屏幕上的虚拟鼠标键（触摸板轻点、虚拟按键绑定的鼠标键）。
     *
     * <p>按键状态单独记账，不和 Android 外接鼠标的去重状态共用。</p>
     */
    private void sendOverlayMouseButton(@NonNull StandardButton button, boolean pressed) {
        if (!inputReady())
            return;

        int bit = buttonBit(button);
        if (bit == 0)
            return;

        boolean down = (virtualButtonsDown & bit) != 0;
        if (down == pressed)
            return;

        virtualButtonsDown = pressed ? virtualButtonsDown | bit : virtualButtonsDown & ~bit;
        emitMouseButton(button, pressed, true);
    }

    /**
     * 把一次鼠标键变化送进容器。
     *
     * <p>按键必须排在对应的移动之后（点击落在哪个位置取决于前面那条 motion），
     * 所以和移动一起送到指针线程上按序发送。</p>
     */
    private void emitMouseButton(@NonNull StandardButton button, boolean pressed,
                                 boolean ensurePointerPlaced) {
        int code = waylandButtonKeymap.toCode(button);
        int state = pressed ? WL_POINTER_BUTTON_STATE_PRESSED
                : WL_POINTER_BUTTON_STATE_RELEASED;
        Log.d(TAG, "mouse button " + button + (pressed ? " pressed" : " released"));

        // 交给指针线程发：主线程不碰容器里的那次跨库调用。移动也在同一条线程上发出，
        // 放在一起才不用额外同步。
        pointerHandler.post(() -> {
            synchronized (pointerLock) {
                WestonInput input = inputReady() ? westonInput : null;
                if (input == null)
                    return;

                boolean moved = flushPointerLocked();
                if (ensurePointerPlaced && pressed && !moved && !pointerPositionSent) {
                    // 虚拟鼠标在容器启动后的第一次按下可能还没有任何 motion，合成器里
                    // 指针没有位置也没有焦点，按钮会被丢掉。补一次零位移的相对 motion
                    // 让指针落位；以后的位置由后续移动或后端落位逻辑负责。
                    input.performPointer(WESTON_POINTER_MOTION_REL, 0f, 0f);
                    pointerPositionSent = true;
                }
                input.performButton(code, state);
            }
        });
    }

    private static int buttonBit(@NonNull StandardButton button) {
        return switch (button) {
            case BtnLeft -> 1;
            case BtnRight -> 2;
            case BtnMiddle -> 4;
            default -> 0;
        };
    }

    /**
     * 把一条指针移动攒起来，到窗口时间再合并成一条送进容器。
     *
     * <p>触摸屏按 240 Hz 甚至更高报点，而原来每一条都要在**主线程**上走一遍
     * {@code synchronized} 的 JNI：加锁、塞进 ring buffer、写 eventfd 唤醒合成器主循环。
     * 设备上实测，动指头时主线程每秒被唤醒 254 次、CPU 从 0.1% 涨到 10.1%，合成器主循环
     * 也从 15.5% 涨到 23.2% —— 它本来就在几百帧的负载下最忙，多出来的唤醒全砸在同一处。
     *
     * <p>合批做在这一层，省下的是**整条链路**：JNI 调用、ring buffer 入队、eventfd 唤醒、
     * 合成器每次 {@code notify_motion}、wine 的 unixlib 调用，以及容器里每条 motion 要好几次
     * 的 wineserver 同步往返。只在下游（合成器、wine）合批的话，这些开销一条都省不掉 ——
     * 那边能合并的前提是主循环已经被唤醒了。
     *
     * <p>绝对坐标只留最后一个位置：中间那些点从来没有被显示过，跳过它们画面完全一样。
     * 相对位移累加：先 (dx1,dy1) 再 (dx2,dy2) 与一次 (dx1+dx2, dy1+dy2) 对最终位置的贡献
     * 相同。两种类型不混在一起，遇到切换先发出去。
     *
     * <p>按键和滚轮必须先调 {@link #flushPointer()}：点击落在哪个位置取决于之前那条 motion，
     * 顺序换了就会点到旧位置上。
     */
    private void queuePointer(int pointerType, float x, float y) {
        synchronized (pointerLock) {
            /* 相对位移（触控板、外接鼠标的相对模式）直接按灵敏度缩放：这一路本来就是增量，
             * 乘系数就是"同样划一下走多远"。绝对坐标那一路在 sendPointerAt 里按位移放大。 */
            if (pointerType == WESTON_POINTER_MOTION_REL) {
                int speed = GlobalSettingsConfig.getInstance().getPointerSpeed();
                if (speed != GlobalSettingsConfig.DEFAULT_POINTER_SPEED) {
                    float k = speed / 100f;
                    x *= k;
                    y *= k;
                }
            }

            long now = SystemClock.uptimeMillis();
            if (pointerFlushScheduled && now - pointerFlushScheduledAt > POINTER_FLUSH_STALL_MS) {
                // 排着的那次 flush 一直没跑：指针线程被堵住，或者它已经不在了。发掉攒着的
                // 这一条再继续，标记也借这次 flush 复位，否则后面每条位移都会攒死在这里。
                Log.w(TAG, "pointer flush task has not run for "
                        + (now - pointerFlushScheduledAt) + " ms, sending it now");
                wineLog.write("winfusion-input: 指针合批任务 " + (now - pointerFlushScheduledAt)
                        + " 毫秒没跑，改成当场发（指针线程可能卡住了）");
                flushPointerLocked();
            }

            if (pendingPointerType >= 0 && pendingPointerType != pointerType) {
                // 两种类型不能混：绝对坐标只留最后一个位置，相对位移要累加，混着算出来的
                // 点根本不对。切换之前先把旧的发出去。
                flushPointerLocked();
            }

            if (pointerType == WESTON_POINTER_MOTION_ABS) {
                pendingPointerX = x;
                pendingPointerY = y;
            } else {
                pendingPointerX += x;
                pendingPointerY += y;
            }
            pendingPointerType = pointerType;

            if (!pointerFlushScheduled) {
                pointerFlushScheduled = true;
                pointerFlushScheduledAt = now;
                if (!pointerHandler.postDelayed(pointerFlushTask, POINTER_FLUSH_INTERVAL_MS)) {
                    // 指针线程已经不接任务了（looper 退出）：这条只能当场发，否则它和之后
                    // 每一条都留在队列里，指针就此不动。
                    Log.w(TAG, "pointer thread no longer accepts tasks, sending inline");
                    wineLog.write("winfusion-input: 指针线程已经不收任务，改成当场发");
                    flushPointerLocked();
                }
            }
        }
    }

    /**
     * 把攒着的指针移动送出去。没东西可发时什么都不做。
     *
     * <p>常走的那个入口是 {@link #pointerFlushTask}，跑在指针线程上；按键、滚轮、收尾也会
     * 显式调它，那几个可能来自主线程。两条路共用一把锁，而且发送就在锁内完成，这样
     * "谁先谁后"不会因为跨线程而颠倒。
     */
    private void flushPointer() {
        synchronized (pointerLock) {
            flushPointerLocked();
        }
    }

    /** 见 {@link #flushPointer()}；调用方必须已经持有 {@link #pointerLock}。 */
    private boolean flushPointerLocked() {
        pointerHandler.removeCallbacks(pointerFlushTask);
        pointerFlushScheduled = false;

        int pointerType = pendingPointerType;
        if (pointerType < 0)
            return false;

        float x = pendingPointerX;
        float y = pendingPointerY;
        pendingPointerType = -1;
        pendingPointerX = 0;
        pendingPointerY = 0;

        // 引用先读进局部变量：收尾线程（clean）会把字段置空，直接读字段解引用可能撞上那一下。
        //
        // 判据只认"合成器实例还在"（WestonInput 非空），**不再叠 inputReady()**：那条判据里
        // 还有一个 containerRunning（启动阶段的标记），它一旦没置上或者被重置，这一整场会话的
        // 位移都会在这里被静默丢掉，而画面照旧在动 —— 外面看到的就是"鼠标突然彻底不动，
        // 只能重开容器"，日志里却只有一行"通道没就绪"。销毁路径是安全的：Weston.destroy()
        // 会把句柄清零，之后调 performPointer 本身就是空操作。
        WestonInput input = westonInput;
        if (input == null) {
            // 这一条只能丢。丢的时候留一行：容器收尾期间疯狂丢事件时，「指针突然不动」
            // 在日志里就只剩这一条线索，限流到每 2 秒一行。
            long now = SystemClock.uptimeMillis();
            pointerDropCount++;
            if (now - pointerDropLoggedAt > 2000) {
                Log.w(TAG, "pointer motion dropped: weston input released ("
                        + pointerDropCount + " dropped since last report)");
                wineLog.write("winfusion-input: 指针通道没就绪，丢了 " + pointerDropCount
                        + " 条位移（合成器实例已释放：容器在收尾，或启动中途失败）");
                pointerDropLoggedAt = now;
                pointerDropCount = 0;
            }
            return false;
        }

        input.performPointer(pointerType, x, y);
        pointerPositionSent = true;
        return true;
    }


    /**
     * 把鼠标当前位置按绝对坐标送进容器。
     *
     * <p>用屏幕坐标（{@code getRawX/getRawY}）而不是事件当前的 View 坐标：事件走到这里时坐标
     * 是相对窗口的，而画面 View 未必从窗口左上角开始，两者换算起来还要多一层，屏幕坐标配上
     * {@link #outputX} 里的 View 位置才是干净的。
     */
    private void sendPointerAt(@NonNull MotionEvent event) {
        // 指针一动就把捕获要过来：接下来这个窗口就独占鼠标——系统不再画它自己那个光标
        // （屏幕上"底部冒出第二个指针"就是这么来的），鼠标走到屏幕边缘也不再被系统窗口
        // 截走（容器里那个指针一到屏幕底部就卡住、要点一下才跟过来，就是被截走了）。
        ensurePointerCapture();

        if (westonInput == null)
            return;

        float x = outputX(event.getRawX());
        float y = outputY(event.getRawY());

        /* 鼠标灵敏度：安卓给的是绝对坐标，没法直接乘系数（那等于把指针挪到别处去），
         * 所以按"相对上一次送出的位置放大这一小段位移"来算 —— 和系统里调指针速度是
         * 同一件事。放大后必须夹回输出范围，否则一直往一个方向推会越攒越远，
         * 手往回拖好几下才回得来。 */
        int speed = GlobalSettingsConfig.getInstance().getPointerSpeed();
        if (speed != GlobalSettingsConfig.DEFAULT_POINTER_SPEED && !Float.isNaN(lastPointerX)) {
            float k = speed / 100f;
            x = lastPointerX + (x - lastPointerX) * k;
            y = lastPointerY + (y - lastPointerY) * k;

            Weston w = weston;
            if (w != null) {
                x = Math.max(0f, Math.min(w.getConfig().getScreenWidth() - 1f, x));
                y = Math.max(0f, Math.min(w.getConfig().getScreenHeight() - 1f, y));
            }
        }
        lastPointerX = x;
        lastPointerY = y;

        queuePointer(WESTON_POINTER_MOTION_ABS, x, y);
    }

    /**
     * 事件来自鼠标才认。
     *
     * <p>先看工具类型（悬停事件用得上），不成立再看 source：鼠标主键被"提升"成触摸之后，
     * 工具类型有时是 {@code TOOL_TYPE_UNKNOWN}，只看工具类型会把左键整个漏掉。
     */
    private static boolean isMouse(@NonNull MotionEvent event) {
        if (event.getPointerCount() > 0 &&
                event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
            return true;

        return isMouseSource(event.getSource());
    }

    /**
     * 把鼠标的屏幕坐标换算成容器输出坐标。
     *
     * <p>两件事都要做，少一件指针就是偏的：
     *
     * <ol>
     * <li><b>减掉画面 View 的位置。</b>容器输出有自己的宽高比，画面 View 由 ConstraintLayout
     * 按 {@code dimensionRatio} 缩放并居中（见
     * {@link WestonSurfaceView#configureForRenderer}），屏幕比容器宽就在两侧留黑边、比容器窄
     * 就在上下留。<em>事件里的坐标是相对窗口的</em>，View 的左上角并不在窗口左上角——不刨掉
     * 这段偏移，指针整体偏一块，和容器自己画的指针（以及系统光标）对不上。</li>
     * <li><b>按尺寸比例缩放。</b>{@code setFixedSize()} 把 Surface 固定成输出尺寸，而 View 的
     * 大小是另一套（例如输出 1280x720、View 摆成 1920x1080）。不缩放的话指针只覆盖容器左上角
     * 一块，右侧和下方永远够不到。</li>
     * </ol>
     *
     * <p>两个引用先读进局部变量再判空调用：它们由启动线程在收尾时（{@link #clean()}）置空，
     * 主线程这里若是"先判非空、再解引用"，中间那一下就可能已经变成 null——判空通过、调用时
     * NPE。读一次之后这一帧用的就是同一对视图与容器尺寸。
     */
    private float outputX(float screenX) {
        Weston w = weston;
        WestonSurfaceView view = westonSurfaceView;
        if (view == null || w == null)
            return screenX;

        view.getLocationOnScreen(surfaceViewLocation);
        return toOutput(screenX - surfaceViewLocation[0], view.getWidth(),
                w.getConfig().getScreenWidth());
    }

    private float outputY(float screenY) {
        Weston w = weston;
        WestonSurfaceView view = westonSurfaceView;
        if (view == null || w == null)
            return screenY;

        view.getLocationOnScreen(surfaceViewLocation);
        return toOutput(screenY - surfaceViewLocation[1], view.getHeight(),
                w.getConfig().getScreenHeight());
    }

    private static float toOutput(float viewCoord, int viewSize, int outputSize) {
        // 还没布局或还没启动时按原值走，宁可偏差也不要凭空放大。
        if (viewSize <= 0 || outputSize <= 0)
            return viewCoord;
        return (float) viewCoord * outputSize / viewSize;
    }

    /**
     * 把鼠标从系统那里"要过来"（指针捕获）。
     *
     * <p>捕获之后 Android 会做两件事，正好都是这里要的：
     * <ol>
     * <li><b>不再画它自己那个系统指针</b>（文档原话："the mouse pointer icon will disappear and
     * not change position"）。容器里画指针的是容器自己，系统再画一个就是两个——而系统那个只
     * 在它自己的窗口上才会被我们的 {@code setPointerIcon(TYPE_NULL)} 收掉，指针一进状态栏 /
     * 导航栏那一片，就又冒出来了。</li>
     * <li><b>所有鼠标事件都只给本窗口</b>（"Other apps stop receiving mouse events until the
     * capture is released, including ACTION_OUTSIDE events"）。屏幕底部那条是系统手势区
     * （主屏 / 最近任务），应用**没法**用 {@code setSystemGestureExclusionRects} 排除它
     * （官方文档明确只有边缘的返回手势能被排除），于是鼠标进到那一片就被系统窗口截走：容器里
     * 的指针卡住不动、要点一下才跟过来，底部还会多出一个系统指针。捕获之后这一片也归我们。</li>
     * </ol>
     *
     * <p>只能在窗口有焦点时请求，没焦点会被系统直接忽略；丢焦点时捕获也会被系统收走（那时
     * {@link #onPointerCaptureChanged} 会把标记清掉，下次鼠标一动重新请求）。
     *
     * <p>每次鼠标移动都会走到这里，所以用标记挡住重复请求：窗口已经拿着捕获时再请求虽然是空
     * 操作，但那是一次跨进程调用，每个 move 都来一次不值当。
     */
    private void ensurePointerCapture() {
        if (!inputReady())
            return;

        WestonSurfaceView view = westonSurfaceView;
        if (view == null)
            return;

        // 以系统状态为准，不拿"请求过"当"已经拿着"：窗口没焦点时请求会被服务端直接丢掉
        // （不回调），异步时序也可能让某次请求落空。标记一直为 true 时这里再不会请求，
        // 而相对鼠标没有捕获就连悬停事件都没有，等于指针彻底不动。
        if (pointerCaptureRequested) {
            if (view.hasPointerCapture())
                return;
            if (SystemClock.uptimeMillis() - pointerCaptureRequestedAt < POINTER_CAPTURE_RETRY_MS)
                return;
        }

        // 窗口没有焦点时请求会被系统**静默忽略**，而我们就会以为"已经要过了"、再也不请求。
        // 先挡一道：等真有焦点时（下一次鼠标事件）自然会再走到这里。
        if (!view.hasWindowFocus()) {
            long now = SystemClock.uptimeMillis();
            if (now - pointerCaptureDeniedLoggedAt > 2000) {
                Log.w(TAG, "pointer capture not requested: window has no focus");
                pointerCaptureDeniedLoggedAt = now;
            }
            return;
        }

        pointerCaptureRequested = true;
        pointerCaptureRequestedAt = SystemClock.uptimeMillis();
        view.requestPointerCapture();
    }

    /**
     * 画面 View 报回来的捕获状态（见 {@link WestonSurfaceView#setPointerCaptureListener}）。
     *
     * <p>它是权威：系统自己收走捕获（窗口失焦、容器退出）时这里会收到 false，于是标记复位，
     * 下次鼠标一动会重新请求，不会停在"以为还拿着"的状态上。日志页里能看到这两行，正好用来
     * 判断设备上捕获到底有没有生效。
     */
    public void onPointerCaptureChanged(boolean hasCapture) {
        pointerCaptureRequested = hasCapture;
        wineLog.write(hasCapture
                ? "winfusion-input: 鼠标已交给容器（指针捕获），系统指针不再显示"
                : "winfusion-input: 指针捕获已释放（开抽屉 / 进编辑 / 失焦 / 容器退出）");
    }

    /**
     * 容器的键鼠通道开了没有（见 {@link #inputReady()}）。界面侧要用它决定鼠标该归谁。
     */
    public boolean isInputReady() {
        return inputReady();
    }

    /**
     * 指针捕获到手之后的鼠标事件。
     *
     * <p>捕获之后 Android 给的是**相对位移**：{@code getX() / getY()} 是这一帧挪了多少像素，
     * 而不是屏幕坐标——系统指针就地不动，本来也没有绝对位置可给。所以这里按相对量转发，和
     * 屏幕上那个触摸板走同一条路（{@code WESTON_POINTER_MOTION_REL}，加速与边界收拢交给
     * 合成器），绝对坐标那条路（{@link #forwardMouseMotion}）照旧留着，捕获没拿到时用它。
     *
     * <p>按键与滚轮照旧：捕获流里按键是 {@code ACTION_BUTTON_PRESS} / {@code ACTION_BUTTON_RELEASE}，
     * 个别系统仍会把主键报成 {@code ACTION_DOWN} / {@code ACTION_UP}，两条都收。
     *
     * <p><b>注意</b>：不要顺手拿 {@code getButtonState()} 在每次移动上同步按键：有的系统在移动事件里根本
     * 不带按钮状态（一直报 0），那样做会在拖拽中途给正在按着的键补一个"松开"，把选择和拖拽打断。
     * 只认动作本身带来的信息。
     *
     * @return 事件已按容器输入处理（捕获流没有"再往下传"这一说，认了就要认全）
     */
    public boolean dispatchCapturedPointerEvent(@NonNull MotionEvent event) {
        if (!inputReady())
            return false;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE ->
                    sendCapturedMotion(event);
            case MotionEvent.ACTION_SCROLL -> sendWheelScroll(event);
            case MotionEvent.ACTION_DOWN -> sendMouseButton(StandardButton.BtnLeft, true);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    sendMouseButton(StandardButton.BtnLeft, false);
            case MotionEvent.ACTION_BUTTON_PRESS ->
                    sendMouseButton(mouseButton(event.getActionButton()), true);
            case MotionEvent.ACTION_BUTTON_RELEASE ->
                    sendMouseButton(mouseButton(event.getActionButton()), false);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * 捕获流里的相对位移送进容器。
     *
     * <p>位移是**屏幕**像素，容器里是它自己的像素：按画面 View 与输出的比例换算，和绝对坐标
     * 那条路用同一套比例（见 {@link #outputX}），只是这里作用在增量上。
     */
    private void sendCapturedMotion(@NonNull MotionEvent event) {
        // 捕获流给的是相对位移，而一次事件里可能压着好几个采样（主线程来不及派发时系统会合并），
        // 只取最后一个就等于把中间的位移丢掉：快速划一下，指针走不到手指到的地方，而且每次都
        // 少一点、越划偏得越多。逐个累加才是完整的位移。h 取 -1 表示"事件本身那一点"。
        int historySize = event.getHistorySize();
        for (int h = -1; h < historySize; h++) {
            float deltaX = h < 0 ? event.getX() : event.getHistoricalX(h);
            float deltaY = h < 0 ? event.getY() : event.getHistoricalY(h);
            if (deltaX == 0 && deltaY == 0)
                continue;

            queueCapturedRelativePointer(deltaX, deltaY);
        }
    }

    /**
     * 把捕获后的外接鼠标的一段相对位移送进容器。
     *
     * <p>捕获后系统给的是屏幕像素的增量，而画面 View 显示的是缩放后的容器输出，
     * 换算比例和其它物理鼠标路径一致（见 {@link #toOutput}）。</p>
     */
    private void queueCapturedRelativePointer(float deltaX, float deltaY) {
        WestonSurfaceView view = westonSurfaceView;
        Weston w = weston;
        if (westonInput == null || view == null || w == null)
            return;

        queuePointer(WESTON_POINTER_MOTION_REL,
                toOutput(deltaX, view.getWidth(), w.getConfig().getScreenWidth()),
                toOutput(deltaY, view.getHeight(), w.getConfig().getScreenHeight()));
    }

    /**
     * 屏幕上的鼠标控件（触摸板、虚拟移动按键等）的一段相对位移。
     *
     * <p>默认保持旧行为，手指位移直接作为容器输出像素。通用设置里打开「触摸板按屏幕
     * 像素移动」后，按画面 View 与输出的比例换算，屏幕上的位移与物理鼠标一致。</p>
     */
    private void queueOverlayRelativePointer(float deltaX, float deltaY) {
        if (!GlobalSettingsConfig.getInstance().isPointerScreenPixelsEnabled()) {
            queuePointer(WESTON_POINTER_MOTION_REL, deltaX, deltaY);
            return;
        }

        WestonSurfaceView view = westonSurfaceView;
        Weston w = weston;
        if (view == null || w == null) {
            queuePointer(WESTON_POINTER_MOTION_REL, deltaX, deltaY);
            return;
        }
        queuePointer(WESTON_POINTER_MOTION_REL,
                toOutput(deltaX, view.getWidth(), w.getConfig().getScreenWidth()),
                toOutput(deltaY, view.getHeight(), w.getConfig().getScreenHeight()));
    }

    /**
     * 把系统剪贴板的文本送进容器，容器里的程序就能粘。
     *
     * @param text 文本，null 或空串表示清空
     */
    public void pushClipboardText(@Nullable String text) {
        Weston w = weston;
        if (w != null)
            w.setTextClipboard(text);
    }

    public void updateText(@Nullable byte[] preedit, int cursorBegin, int cursorEnd,
                           @Nullable byte[] commit) {
        if (westonInput != null)
            westonInput.updateText(preedit, cursorBegin, cursorEnd, commit);
    }

    public boolean dispatchImeKeyEvent(@NonNull KeyEvent event) {
        if (westonInput == null || (event.getAction() != KeyEvent.ACTION_DOWN &&
                event.getAction() != KeyEvent.ACTION_UP))
            return false;
        int key = waylandKeymap.toCode(androidKeymap.toKey(event.getKeyCode()));
        if (key == 0)
            return false;
        westonInput.performKey(key, event.getAction() == KeyEvent.ACTION_DOWN ?
                WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED);
        return true;
    }

    /**
     * 建「手柄共享映射」并把路由器的出海口切到它上面。
     *
     * <p>映射必须由宿主先建：容器里顶替来的 xinput/dinput 走的是 {@code OPEN_EXISTING}，
     * 它们不会自建文件（宿主还没起来时 GetState 返回 ERROR_DEVICE_NOT_CONNECTED，之后每
     * 500ms 重试，所以启动顺序不敏感）。
     *
     * <p>容器里看到的是 {@code C:\winfusion\controller.shm} —— 前缀的 {@code drive_c} 就是
     * 容器的 {@code C:}，与 PE 侧 {@code wf_shm_port.c} 的默认路径一致。
     *
     * <p>attach 失败不抛给启动流程：手柄没了不该拖着整个容器起不来。attach 失败也不阻止
     * setDriver —— 驱动内部会在每次 publishState 时懒建重试。
     */
    private void startControllerShmDriver() {
        Path path = profile.getContainer().getWinePrefixDir()
                .resolve(WfControllerDriver.SHM_DIR_IN_PREFIX)
                .resolve(WfControllerDriver.SHM_FILE_NAME);
        WfControllerDriver driver = new WfControllerDriver(executor,
                (source, exception) ->
                        emit(cb -> cb.onRunningFatal(exception.toString())),
                // 震动受容器设置里的「输入 / 震动」开关控制。读在派发这一刻，
                // 所以改完开关下一次派发就生效；关掉时补一次全 0 把正在震的停掉。
                (source, controllerId, lowFrequency, highFrequency, leftTrigger, rightTrigger,
                 durationMs) -> {
                    boolean enabled = profile.getSettingWrapper().getContainerInputRumble();
                    controllerRouter.onRumble(source, controllerId,
                            enabled ? lowFrequency : 0, enabled ? highFrequency : 0,
                            enabled ? leftTrigger : 0, enabled ? rightTrigger : 0,
                            enabled ? durationMs : 0);
                },
                path);
        controllerShmDriver = driver;
        try {
            if (!driver.attach())
                Log.w(TAG, "Controller mapping attach failed: " + path);
        } catch (SHMDriverException e) {
            Log.w(TAG, "Controller mapping attach failed: " + path, e);
        }
        controllerRouter.setDriver(driver);
    }

    /**
     * 建「任务管理器共享映射」。
     *
     * <p>和手柄那条一个道理：映射必须由宿主先建，容器侧 {@code winfusionhelper.exe} 走的是
     * {@code OPEN_EXISTING}，它不会自建文件（没建好时每 500ms 重试一次，所以启动顺序不敏感）。
     *
     * <p>容器里看到的是 {@code C:\winfusion\helper.shm} —— 前缀的 {@code drive_c} 就是容器的
     * {@code C:}，与 PE 侧 {@code wf_helper.h} 的 {@code WF_HELPER_PATH} 一致。
     *
     * <p>attach 失败不抛给启动流程：任务管理器连不上不该拖着整个容器起不来；失败也不阻止后续
     * 下发命令，驱动会在每次 {@code enqueue} 时懒建重试。
     */
    private void startHelperDriver() {
        Path path = profile.getContainer().getWinePrefixDir()
                .resolve(WfHelperDriver.SHM_DIR_IN_PREFIX)
                .resolve(WfHelperDriver.SHM_FILE_NAME);
        WfHelperDriver driver = new WfHelperDriver(executor, path);
        helperDriver = driver;
        try {
            if (!driver.attach())
                Log.w(TAG, "Task manager mapping attach failed: " + path);
        } catch (SHMDriverException e) {
            Log.w(TAG, "Task manager mapping attach failed: " + path, e);
        }
    }

    /**
     * 建「安卓 HUD 共享映射」。
     *
     * <p>只有开了安卓 HUD 才需要：容器里的 MangoHud 节点按 {@code WINFUSION_HUD} 决定
     * 要不要打开，没开时连文件都不碰。打开时宿主必须先把文件建好，节点只
     * {@code open()} 已有文件、不会自建。</p>
     */
    private void startHudDriver() {
        if (!profile.getSettingWrapper().getContainerDisplayAndroidHud())
            return;
        Path path = profile.getRootfs().getTmpDir()
                .resolve(WfHudDriver.SHM_FILE_NAME);
        WfHudDriver driver = new WfHudDriver(executor, path);
        hudDriver = driver;
        try {
            if (!driver.attach())
                Log.w(TAG, "HUD mapping attach failed: " + path);
        } catch (SHMDriverException e) {
            Log.w(TAG, "HUD mapping attach failed: " + path, e);
        }
    }

    /**
     * 建「网络配置共享映射」。
     *
     * <p>容器里的 nsiproxy 只读打开它（{@code open()} + {@code mmap()}，不是 {@code C:\} 路径），
     * 绝对路径由 {@code WineConfigure} 通过 {@code WINFUSION_NET_SHM} 注入 —— 两处必须拼出
     * 同一个路径，所以目录名与文件名都取 {@link WfNetDriver} 的常量。
     *
     * <p>只放 IPv6 地址、路由表、DNS 服务器：这三样在 Android 上没有本地读法
     * （{@code /proc/net} 不给用户态读）。其余字段容器用 ioctl 与 sysfs 读，更贴合实际。
     *
     * <p>建映射失败不抛给启动流程：网络元数据缺失不该拖着整个容器起不来，容器侧会退回
     * ioctl / sysfs 那套（IPv6 与路由表为空，但 IPv4 仍然能用）。
     */
    private void startNetShmDriver() {
        Path path = profile.getContainer().getWinePrefixDir()
                .resolve(WfNetDriver.SHM_DIR_IN_PREFIX)
                .resolve(WfNetDriver.SHM_FILE_NAME);

        SettingWrapper wrapper = profile.getSettingWrapper();
        WfNicIdentity identity = wrapper.getContainerNetworkSpoof()
                ? WfNicIdentity.of(wrapper.getContainerNetworkPreset(),
                        wrapper.getContainerNetworkMac())
                : null;

        WfNetDriver driver = new WfNetDriver(path, identity);
        netShmDriver = driver;
        driver.start(context);
    }

    private void startSHMServer() throws SHMServerException {
        String socketPath = profile.getRootfs().getTmpDir()
                .resolve(LaunchPlan.SHM_SOCKET_NAME + "-" + LaunchPlan.SHM_SOCKET_ID).toString();
        shmServer = new SHMServer(socketPath, new SHMServerCallback() {
            @Override
            public void onRuntimeFatal(SHMServerException e) {
                emit(cb -> cb.onRunningFatal(e.toString()));
            }

            @Nullable
            @Override
            public BaseSHMDriver onRequireDriver(int clientType) {
                SHMDriverType driverType = SHMDriverType.fromValue(clientType);
                if (driverType == SHMDriverType.GameController)
                    return new GameControllerDriver(executor,
                            (driver, exception) ->
                                    emit(cb -> cb.onRunningFatal(exception.toString())),
                            controllerRouter::onRumble);
                if (driverType == SHMDriverType.Open)
                    return new OpenDriver(executor,
                            (driver, exception) ->
                                    emit(cb -> cb.onRunningFatal(exception.toString())),
                            Launcher.this::handleOpenTarget);
                return null;
            }

            @Override
            public void onDriverAttached(@NonNull BaseSHMDriver driver) {
                if (driver instanceof GameControllerDriver) {
                    // 映射驱动已经接管时，容器再按老路申请 native 手柄驱动不让它顶上来
                    if (controllerDriver == null && controllerShmDriver == null) {
                        controllerDriver = (GameControllerDriver) driver;
                        controllerRouter.setDriver(controllerDriver);
                    }
                }
                Log.d(TAG, "Driver attached: " + driver.name() + " fd: " + driver.getSharedMemoryFd());
            }

            @Override
            public void onDriverDetached(@NonNull BaseSHMDriver driver) {
                if (driver == controllerDriver) {
                    controllerDriver = null;
                    controllerRouter.setDriver(null);
                }
                Log.d(TAG, "Driver detached: " + driver.name());
            }
        });
        shmServer.start(executor);
    }

    /**
     * 容器里点开了一条链接：rootfs 的 {@code usr/bin/open}（由 winebrowser 调起）把目标串
     * 经共享内存送到这里。
     * <p>
     * 处理方式来自总设置（{@link GlobalSettingsConfig} 的「打开链接」）：每次询问 /
     * 直接用浏览器打开 / 不打开。返回值会回给 rootfs 那边的 {@code open} 程序当退出依据，
     * 所以别在这里做耗时的事（native 侧是同步等的）—— 「每次询问」也是立刻返回的，
     * 真正打不打开由用户在弹窗上决定（见 {@link Callback#onOpenLinkRequest}）。
     * </p>
     */
    private int handleOpenTarget(@NonNull String target) {
        return switch (GlobalSettingsConfig.getInstance().getOpenLinkAction()) {
            case Never -> {
                Log.i(TAG, "Link ignored, opening links is disabled in settings: " + target);
                yield OpenDriver.STATUS_DISABLED;
            }
            case Ask -> {
                // 这里在 native 回调线程上，弹窗交给页面；用户点了「打开」会回来调 openLink。
                emit(cb -> cb.onOpenLinkRequest(target));
                Log.i(TAG, "Link handed to the UI to confirm: " + target);
                yield OpenDriver.STATUS_OK;
            }
            case Browser -> openLink(target);
        };
    }

    /**
     * 真的用安卓浏览器打开一条链接，返回值直接回给容器侧。
     * <p>
     * 与 {@link #handleOpenTarget} 分开是因为「每次询问」那条路要等用户点确认：
     * 页面收到 {@link Callback#onOpenLinkRequest} 之后，用户点了「打开」再调这里。
     * </p>
     *
     * @param target 容器那边送来的目标串
     * @return {@link OpenDriver#STATUS_OK} 等状态码
     */
    public int openLink(@NonNull String target) {
        Uri uri;
        try {
            uri = Uri.parse(target);
        } catch (RuntimeException e) {
            Log.w(TAG, "Malformed link target: " + target, e);
            return OpenDriver.STATUS_INVALID;
        }
        if (uri.getScheme() == null) {
            // 只处理链接。winebrowser 也会把普通文件路径送过来，安卓侧没有能安全打开容器内
            // 文件的应用（FileProvider 只覆盖本应用自己的目录），一律不处理。
            Log.i(TAG, "Link target is not a URI, ignored: " + target);
            return OpenDriver.STATUS_INVALID;
        }
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Log.i(TAG, "Link opened: " + target);
            return OpenDriver.STATUS_OK;
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No activity can open link: " + target, e);
            return OpenDriver.STATUS_UNHANDLED;
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to open link: " + target, e);
            return OpenDriver.STATUS_FAILED;
        }
    }

    private void checkDirs() {
        Rootfs rootfs = profile.getRootfs();
        try {
            FileUtils.checkDirectory(rootfs.getRootfsDir());
            FileUtils.checkDirectory(rootfs.getTmpDir());
            FileUtils.checkDirectory(rootfs.getXkbDir());
            /* DXVK 的 state cache 目录（见 LaunchPlan 的 DXVK_STATE_CACHE_PATH）。DXVK 自己
             * 只做单层 mkdir，.cache 不存在时它建不出来，缓存就静默不落盘，所以先建好。
             * 目录名与 LaunchPlan / CacheDirectory 共用一份常量，避免两边改名走散。 */
            FileUtils.checkDirectory(CacheDirectory.dir(profile.getContainer().getCacheDir(),
                    CacheDirectory.DXVK));
            rootfs.createUserHomeSymlink(profile.getContainer().getHomeDir());
            createTmpSymlink(rootfs);
        } catch (IOException e) {
            Log.e(TAG, "Failed to check dir.", e);
        }
    }

    private void createTmpSymlink(@NonNull Rootfs rootfs) throws IOException {
        Path rootfsDir = rootfs.getRootfsDir();
        Path usrTmpDir = rootfsDir.resolve("usr/tmp");
        Path tmpLink = rootfsDir.resolve("tmp");

        Files.createDirectories(usrTmpDir);

        if (Files.exists(tmpLink, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isSymbolicLink(tmpLink)) {
                Files.delete(tmpLink);
            } else {
                return;
            }
        }

        Files.createSymbolicLink(tmpLink, Paths.get("usr/tmp"));
    }

    private void installWfm(@NonNull Context context) throws IOException {
        Path directory = profile.getContainer().getWinePrefixDir().resolve(WINDOWS_DIR);
        Files.createDirectories(directory);
        Path target = directory.resolve(WFM_FILE_NAME);
        /* 每次都覆盖，不再"存在就跳过"：wfm 是随应用一起更新的桌面壳，只在缺失时复制会让
         * 换了新版本的 wfm 之后容器里还跑着旧的那个，而且从外面看不出为什么没生效。
         * 文件五百来 KB，一次启动写一次比排查这个划算。写的时候 wine 还没起（本方法在
         * startShell() 之前），不会撞上正在运行的 wfm.exe。 */
        FileUtils.copyFileFromAssets(context, Constants.WFM_PACKAGE_NAME, target);
    }

    private void installTuxTools(@NonNull Context context) throws IOException {
        Path directory = profile.getContainer().getWinePrefixDir().resolve(WINDOWS_DIR);
        Files.createDirectories(directory);
        /* 与 wfm 同一个理由：这个文件也随应用更新，只在缺失时复制会让换过版本之后
         * 容器里还留着旧的那个。写的时候 wine 还没起（本方法在 startShell() 之前）。 */
        FileUtils.copyFileFromAssets(context, Constants.TUX_TOOLS_PACKAGE_NAME,
                directory.resolve(TUX_TOOLS_FILE_NAME));
    }

    private void startWeston() throws WaylandException {
        Rootfs rootfs = profile.getRootfs();
        String waylandDisplay =
                LaunchPlan.WAYLAND_SOCKET_NAME + "-" + LaunchPlan.WAYLAND_SOCKET_ID;

        weston = new Weston();
        westonInput = weston.getInput();
        /* 容器里的文本输入状态（有没有窗口在收字 + 光标矩形）由合成器报上来，页面据此决定
         * 要不要自动弹输入法。回调在合成器线程上，这里只做转发，页面自己切主线程。 */
        weston.setTextInputListener(state -> emit(cb -> cb.onTextInputState(state)));
        /* 容器里复制的文本转给页面写系统剪贴板。回调在合成器线程上，
         * 剪贴板 API 要在主线程用，所以页面自己切。 */
        weston.setClipboardListener(text -> emit(cb -> cb.onClipboardText(text)));

        SettingWrapper wrapper = profile.getSettingWrapper();
        WestonConfig westonConfig = weston.getConfig();
        westonConfig.setSocketPath(rootfs.getTmpDir().resolve(waylandDisplay).toString());
        westonConfig.setXkbConfigRootPath(rootfs.getXkbDir().toString());
        westonConfig.setXdgRuntimePath(rootfs.getTmpDir().toString());
        /* 标准光标的外观。合成器跑在本进程里，吃不到 LaunchPlan 发给 wine 进程的那份
         * 环境，所以这两项要在这里单独转交给它：XCURSOR_THEME 选 rootfs 里
         * /usr/share/icons 下的主题，XCURSOR_SIZE 定基准尺寸（再按输出缩放）。
         *
         * 来源是「总设置 > 杂项」，容器环境变量只作兜底：主题在 app 里导入过就用导入的
         * 那套，光标尺寸拖过滑块就用滑块的值，没动过则仍按容器环境变量走。
         * 两处都没有时用 app 侧默认主题（rootfs-extra 自带的那套），不再是空串。 */
        EnvVars westonEnvVars = new EnvVars(wrapper.getContainerEnvVars());
        GlobalSettingsConfig globalSettings = GlobalSettingsConfig.getInstance();
        String cursorTheme = globalSettings.getCursorTheme();
        if (cursorTheme.isEmpty())
            cursorTheme = westonEnvVars.get("XCURSOR_THEME");
        if (cursorTheme.isEmpty())
            cursorTheme = GlobalSettingsConfig.DEFAULT_CURSOR_THEME;
        int cursorSize = globalSettings.getCursorSize();
        /* 配置可能被手改过（settings.json 是纯文本）。离谱的值直接回默认，
         * 别把 0 或者 9999 送进合成器。 */
        if (cursorSize < 8 || cursorSize > 256)
            cursorSize = GlobalSettingsConfig.DEFAULT_CURSOR_SIZE;
        String cursorSizeValue =
                cursorSize == GlobalSettingsConfig.DEFAULT_CURSOR_SIZE
                        ? westonEnvVars.get("XCURSOR_SIZE")
                        : String.valueOf(cursorSize);
        westonConfig.setCursorTheme(cursorTheme);
        westonConfig.setCursorSize(cursorSizeValue);

        /* 合成器日志文件与容器日志共用「写入日志到文件」这一个开关：那个开关的字面
         * 意思就是日志要不要落盘，只关掉 wine 那一半、weston_logs.txt 照旧生成的话，
         * 用户关掉了还是会在 Download 里看到它。isWriteLogToFile() 本身已经含了总开关。 */
        westonConfig.setLogFileEnabled(DebugSettingsConfig.getInstance().isWriteLogToFile());
        /* 剪贴板共享必须在 start() 之前定好：发布哪些 wayland 全局接口是建合成器那一刻
         * 决定的，之后改就晚了（wine 早把自己该走哪条剪贴板路选好了）。 */
        westonConfig.setClipboardShareEnabled(
                GlobalSettingsConfig.getInstance().isClipboardShareEnabled());

        /* 灵敏度按位移放大，基准是"上一次送出去的位置"。容器重开时上一个容器的位置
         * 已经没有意义，清掉让第一条位移只记录、不放大。 */
        lastPointerX = Float.NaN;
        lastPointerY = Float.NaN;
        /* 容器配置的刷新率只作为「想要多高」的输入：0 是「自动」，按这块屏能跑的最高
         * 刷新率解析；具体数值则钳在面板能兑现的上限以内。weston 用它排 repaint 定时器，
         * 设得比面板高时每个节拍都兑现不了，合成器的采样时刻会散掉。自定义值、自动档与
         * 老容器的存量值都从这条路上过一遍，不用改数据。 */
        westonConfig.setRenderRefreshRate(
                UiUtils.resolveRefreshRate(context, wrapper.getContainerDisplayRefreshRate()));
        westonConfig.setRendererType(mapDisplayRenderer(wrapper.getContainerDisplayRendererBackend()));
        /* 缩放方式只影响画面 View 怎么摆（等比 / 拉伸 / 原始像素），合成器始终按输出
         * 分辨率渲染；坐标换算全部按 View 尺寸与输出尺寸的比例走，三种都适配。 */
        westonConfig.setScalingMode(mapDisplayScalingMode(wrapper.getContainerDisplayScalingMode()));
        /* 竖屏容器的输出是横屏分辨率转 90 度，见 SettingWrapper#getContainerOutputResolution。 */
        String[] resolution = wrapper.getContainerOutputResolution().toLowerCase().split("x");
        westonConfig.setScreenWidth(Integer.parseInt(resolution[0]));
        westonConfig.setScreenHeight(Integer.parseInt(resolution[1]));

        weston.start(executor);
        weston.setWestonGLSurfaceView(westonSurfaceView);
    }

    private static int mapDisplayScalingMode(
            @NonNull SettingOptions.DisplayScalingMode mode) {
        return switch (mode) {
            case Fit -> WestonConfig.SCALING_FIT;
            case Stretch -> WestonConfig.SCALING_STRETCH;
            case Original -> WestonConfig.SCALING_ORIGINAL;
        };
    }

    private static int mapDisplayRenderer(
            @NonNull SettingOptions.DisplayRendererBackend backend) {
        return switch (backend) {
            case OpenGLESRenderer -> WESTON_RENDERER_GL;
            case PixmanRenderer -> WESTON_RENDERER_PIXMAN;
        };
    }

    private void startControlsOverlay() {
        overlayView.post(() -> {
            overlayController = overlayView.getController();
            overlayController.updateScreenSize(overlayView.getWidth(), overlayView.getHeight());
            overlayController.updateStatus(WidgetProvider.Status.Control);
            overlayView.addOnLayoutChangeListener((v, left, top, right,
                                                   bottom, oldLeft, oldTop, oldRight,
                                                   oldBottom) ->
                    overlayController.updateScreenSize(right - left, bottom - top));
        });
    }

    private void startShell() throws IOException {
        // 环境变量与命令行都在 LaunchPlan 里一次算完（那里写了分层与覆盖关系），
        // 这里只负责把进程拉起来。不再注入 WINFUSION_HOME：容器内一律按 HOME 定位，
        // wine / libpulse / pactl 三方必须共用同一个 HOME。
        Map<String, String> env = LaunchPlan.env(profile, context);
        String[] command = LaunchPlan.command(profile);

        DebugSettingsConfig debugConfig = DebugSettingsConfig.getInstance();
        boolean logEnabled = debugConfig.isLogEnabled();
        boolean writeLogToFile = debugConfig.isWriteLogToFile();
        // 复用构造时就建好的那一个实例：弹窗可能早已绑在它上面了，这里换成新对象会让弹窗失联
        try {
            wineLog.setFileWriteEnabled(context, writeLogToFile);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to enable log file writing, continue without it.", e);
        }

        writeLogBanner(command, logEnabled, writeLogToFile, env.get("WINEDEBUG"),
                env.get("WF_WSI_LOG_LEVEL"));

        shellExecutor = new ShellExecutor()
                .setCommand(command)
                .putEnv(env)
                .setWorkingDir(profile.getContainer().getUserHomeDir())
                // 子进程侧把 stderr dup2 进 stdout，就是 shell 里那个 2>&1 本身：
                // wine 的诊断走 stderr、程序输出走 stdout，只有在内核层合并，日志里的
                // 先后顺序才是真实的（应用侧把两条流塞进同一个 consumer 做不到这点）。
                // 合并后 onStdErr 不再触发，两条流的输出都由 onStdOut 收。
                .setMergeErrorStream(true)
                // 关掉日志时把 stdout/stderr 一起接到 /dev/null（等效 >/dev/null 2>&1）：
                // 读线程不再创建，行字符串也不再产生。这里必须是真正的重定向，
                // 不能靠"设了回调没人读"—— 子进程写满管道缓冲后会阻塞在 write 上，容器直接卡死。
                .setDiscardOutput(!logEnabled)
                .onStdOut(this::writeLog)
                .onExit(i -> {
                    /* 退出码落进容器日志：0 是 explorer 正常收到 WM_CLOSE 后退出（桌面被收），
                     * 1 之类则要去看是哪个进程把 shell 按掉的。排查"关掉 wfm 容器跟着退"
                     * 这类问题时，日志里能直接看到 shell 是什么时候、以什么码结束的。 */
                    if (wineLog != null)
                        wineLog.write("[winfusion] shell exit: " + i);
                    emit(cb -> cb.onShellExit(i));
                })
                .exec();
        startHelperAgent();
        // wine 与容器侧 helper 都起来了，页面可以开始对容器动手（暂停按钮等）。
        emit(cb -> cb.onContainerStarted());
    }

    /**
     * 在日志开头写下本次启动的关键参数。
     * <p>
     * 命令行、实际生效的 {@code WINEDEBUG}、是否在写日志文件——这三条是"日志里看不到东西"时
     * 的第一现场判据：没注入 WINEDEBUG 说明走的是 Wine 自身默认输出；日志文件一栏写明文件有
     * 没有在写、写到哪个文件，省得用户对着空文件猜是"没输出"还是"没写进去"。
     * </p>
     *
     * @param command        实际执行的命令行
     * @param logEnabled     日志总开关；关掉时容器输出已丢弃到 /dev/null
     * @param writeLogToFile 是否开启了日志文件写入
     * @param wineDebug      注入的 {@code WINEDEBUG} 值；未注入时为 null
     * @param wsiLogLevel    注入的 {@code WF_WSI_LOG_LEVEL} 值；没走 Vulkan Wrapper
     *                       驱动时为 null（这个变量只有那个后端读）
     */
    private void writeLogBanner(@NonNull String[] command, boolean logEnabled,
                                boolean writeLogToFile, @Nullable String wineDebug,
                                @Nullable String wsiLogLevel) {
        if (wineLog == null)
            return;
        wineLog.write("[winfusion] launch: " + String.join(" ", command));
        if (!logEnabled) {
            // 关闭日志时只剩这两行：容器输出已经在内核层丢进 /dev/null，一个字都收不到。
            // 不把这件事写清楚，用户看到空日志只会以为"日志功能坏了"。
            wineLog.write("[winfusion] logging is OFF: container stdout/stderr are redirected to "
                    + "/dev/null, nothing will be captured. Turn on \"Enable logging\" in "
                    + "Debug settings to capture it again.");
            return;
        }
        wineLog.write("[winfusion] " + (wineDebug == null
                        ? "WINEDEBUG=<not injected: Wine built-in default>"
                        : "WINEDEBUG=" + wineDebug)
                + " BOX64_LOG=" + DebugSettingsConfig.getInstance().getBox64LogLevel()
                + " DXVK_LOG_LEVEL=" + DebugSettingsConfig.getInstance().getDxvkLogLevel()
                // 只有走 Vulkan Wrapper 驱动才注入这个变量（见 LaunchPlan 第 7 节）。
                // 没注入也要写清楚，否则用户只会以为是自己档位设错了。
                + (wsiLogLevel == null
                        ? " WF_WSI_LOG_LEVEL=<not injected: not the Vulkan wrapper driver>"
                        : " WF_WSI_LOG_LEVEL=" + wsiLogLevel)
                + " logfile=" + (writeLogToFile
                        ? "/sdcard/Download/" + WineLogFile.DIRECTORY_NAME + "/"
                        + WineLogFile.LOG_FILE_NAME
                        : "<disabled: \"Write logs to file\" is off>"));
    }

    /**
     * 在容器里拉起 {@code winfusionhelper.exe} —— 任务管理器的容器侧。
     *
     * <p>它是个自包含的 windowed exe：自己 {@code OpenFileMapping} 拿到上面那块映射，
     * 自己用 {@code CreateToolhelp32Snapshot} 拉进程表，自己调 {@code TerminateProcess} /
     * {@code SetPriorityClass} / {@code SetProcessAffinityMask} / {@code SetForegroundWindow} /
     * {@code ShellExecuteW}。中间没有 unixlib、没有 JNI、没有 ring、也没有走 socket 申请
     * "驱动"这一层 —— 宿主把它跑起来之后就只剩映射一条通道。
     *
     * <p>容器模式额外给一个 {@code /daemon}。带上它 helper 会把自己挂到 explorer 的 shell
     * 桌面上，而 wineserver 判桌面该不该关，看的是「桌面上还剩几个在册线程」
     * （{@code server/winstation.c} 的 {@code remove_desktop_user}：只剩桌面窗口宿主时挂
     * 一个 1 秒定时器，到点 unlink 桌面名字并给桌面窗口发 {@code WM_CLOSE}，explorer 收到就退出）。
     * 多这一条在册线程，关掉 wfm 之后桌面与容器都不退。快捷方式要的正好相反 ——
     * 目标程序退出就该让桌面正常收掉，所以不带这个参数。
     *
     * <p>它退出不影响容器：任务管理器只是看不了，wine 那边照常跑。
     */
    private void startHelperAgent() {
        try {
            if (profile.getWineBinaryPath() == null ||
                    (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
                return;
            boolean containerMode = profile.getMode() == LaunchMode.Container;

            List<String> command = new ArrayList<>();
            if (!profile.isArm64EC())
                command.add(profile.getBox64BinaryPath().toString());
            command.add(profile.getWineBinaryPath().toString());
            /* 容器模式下 wfm 和游戏都由 helper 拉起，光包装主 shell 的 explorer 不会
             * 把 MANGOHUD/LD_PRELOAD 带到游戏里；helper 也走包装器，子进程继承。 */
            LaunchPlan.prependMangohudWrapper(command, profile);
            command.add("winfusionhelper.exe");
            /* 只有正常启动容器才守护桌面；快捷方式/standalone 跑完目标就该收尾。
             * 不带的模式下这条参数自然不存在。 */
            if (containerMode)
                command.add("/daemon");
            /* 激进服务档位：起目标之前先把 services.exe 收掉。注册表那边已经把服务表写成
             * 禁用，这一下是补刀 —— 上一次会话残留的、或者 wineboot 顺手拉起来的，
             * 都靠它收干净（helper 里是 CreateToolhelp32Snapshot + TerminateProcess）。 */
            if (containerMode && profile.getSettingWrapper().getContainerServicesLevel()
                    == SettingOptions.ServicesLevel.Aggressive)
                command.add("/killservices");
            /* 默认桌面壳由 helper 直接起：wfm.exe 装在 drive_c/windows（Windows 的 PATH 里），
             * 只给名字，不拼路径。explorer 那边因此不带任何程序，只负责建虚拟桌面。
             * /exec 必须放最后一位 —— helper 把后面剩下的一整段原样交给 CreateProcessW。
             * helper 内部的顺序：先挂 shell 桌面并等 explorer 把桌面窗口建出来，再建目标；
             * 见 wine-gura 里 winfusionhelper 补丁的 helper_exec()。 */
            if (containerMode && profile.getExecPath() == null) {
                command.add("/exec");
                command.add(LaunchPlan.WFM_COMMAND);
            }

            // helper 也是这份 wine 名下的进程，环境与容器同一套。
            //
            // 它的 stdout/stderr 实际上是**整个容器**的输出：wfm 由 helper 拉起，游戏又从
            // wfm 起，孙进程直接继承了这条管道。只往 logcat 打的话，日志文件与日志弹窗里
            // 就只有主 shell 那一小段（启动横幅加 wineboot），游戏跑起来之后一片空白 ——
            // 调试频道开着也和没开一样。开关打开时同步写进容器日志；关掉时不写，与主
            // shell 走 /dev/null 的语义保持一致。
            boolean logEnabled = DebugSettingsConfig.getInstance().isLogEnabled();
            ShellExecutor executor = new ShellExecutor().putEnv(LaunchPlan.env(profile, context));
            executor.setCommand(command.toArray(new String[0]));
            helperExecutor = executor
                    .setWorkingDir(profile.getContainer().getUserHomeDir())
                    .onStdOut(line -> {
                        Log.d(TAG, "winfusionhelper: " + line);
                        if (logEnabled)
                            wineLog.write(line);
                    })
                    .onStdErr(line -> {
                        Log.w(TAG, "winfusionhelper: " + line);
                        if (logEnabled)
                            wineLog.write(line);
                    })
                    .onExit(code -> Log.i(TAG, "winfusionhelper exited: " + code))
                    .exec();
        } catch (IOException e) {
            Log.e(TAG, "Failed to start winfusionhelper agent.", e);
        }
    }

    private void writeLog(@NonNull String line) {
        if (wineLog != null)
            wineLog.write(line);
        emit(cb -> cb.onShellOutput(line));
    }

    /**
     * 安全地通知页面。clean() 后 callback 被置空，
     * 避免后台/native 线程的回调引用链继续持有已销毁的 Activity。
     */
    private void emit(@NonNull Consumer<Callback> action) {
        Callback cb = callback;
        if (cb != null)
            action.accept(cb);
    }

    private final InputInterface inputInterface = new InputInterface() {
        @Override
        public void onControllerAxisEvent(@NonNull ControllerAxisEvent event) {
            controllerRouter.onControllerAxisEvent(event);
        }

        @Override
        public void onControllerButtonEvent(@NonNull ControllerButtonEvent event) {
            controllerRouter.onControllerButtonEvent(event);
        }

        @Override
        public void onKeyboardEvent(@NonNull KeyboardEvent event) {
            if (westonInput == null)
                return;

            Log.d(TAG, event.toString());

            switch (event.getState()) {
                case Pressed -> westonInput.performKey(waylandKeymap.toCode(event.getKey()),
                        WL_KEYBOARD_KEY_STATE_PRESSED);
                case Released -> westonInput.performKey(waylandKeymap.toCode(event.getKey()),
                        WL_KEYBOARD_KEY_STATE_RELEASED);
            }
        }

        @Override
        public void onMousePointerEvent(@NonNull MousePointerEvent event) {
            // 与物理鼠标同一道判据（见 dispatchCapturedPointerEvent /
            // forwardMouseMotion）：输入通道未就绪时，触摸板不能把移动单独送进去。
            if (!inputReady())
                return;

            switch (event.getType()) {
                case Relative -> queueOverlayRelativePointer(event.getX(), event.getY());
                case Absolute -> queuePointer(WESTON_POINTER_MOTION_ABS, event.getX(),
                        event.getY());
            }
        }

        @Override
        public void onMouseButtonEvent(@NonNull MouseButtonEvent event) {
            sendOverlayMouseButton(event.getButton(), event.getState() == KeyState.Pressed);
        }

        @Override
        public void onMouseScrollEvent(@NonNull MouseScrollEvent event) {
            if (!inputReady())
                return;

            WestonInput input = westonInput;
            if (input == null)
                return;

            Log.d(TAG, event.toString());

            // 滚轮也要排在攒着的指针移动之后：滚到哪儿取决于指针停在哪儿。
            flushPointer();

            float value = event.getValue();
            if (value == 0 || !Float.isFinite(value))
                return;

            int axis = event.getDir() == MouseScrollEvent.Dir.Horizontal
                    ? WL_POINTER_AXIS_HORIZONTAL_SCROLL
                    : WL_POINTER_AXIS_VERTICAL_SCROLL;

            // 连续值和离散量都要发，缺一不可：
            // * 连续值（带小数）是 wl_pointer.axis 的正规用法，别的客户端要看它；
            // * 离散量（"滚了几格"）是**这个**客户端唯一认的东西——Wine 的
            //   wayland_pointer.c 里 pointer_handle_axis() 是个空函数，它只实现了
            //   axis_value120 / axis_discrete。以前只发连续值，所以滚轮在容器里
            //   完全没反应。
            // 一格 = 一个滚轮响；不满一格的先攒着（鼠标滚轮本来就一格一格地报，攒的主要是
            // 高分辨率滚轮的小数），攒够才发，免得把一格拆成一串小碎滚。
            boolean vertical = axis == WL_POINTER_AXIS_VERTICAL_SCROLL;
            float accumulated = (vertical ? scrollAccumulatorY : scrollAccumulatorX) + value;
            int discrete = (int) accumulated;   // 截断取整：正负都朝零
            if (discrete != 0)
                accumulated -= discrete;
            if (vertical)
                scrollAccumulatorY = accumulated;
            else
                scrollAccumulatorX = accumulated;

            input.performAxis(axis, value, discrete != 0, discrete);
        }
    };

    private void stopWineServer() {
        WineServerUtils.stop(profile, context);
    }

    /**
     * 清掉 {@code rootfs/usr/tmp} 里上一轮留下的运行时残骸。
     * <p>
     * 只处理 wine 自己的东西（{@code .wineserver} 目录、{@code wine-*-esync}）、宿主建的两条
     * socket 和 HUD 映射；PulseAudio 的 {@code pid} / {@code native} 归 {@code PulseAudioServer} 管，这里
     * 重复清理会把正在使用的运行时状态删掉。
     * </p>
     * <p>
     * 只能在对应服务都停下之后调用（启动前、{@link #clean()} 收尾时）。删不掉只记日志，
     * 不阻断启动：真正的失败会由后续的进程输出说清楚。
     * </p>
     */
    private void cleanRuntimeFiles() {
        WineServerUtils.cleanRuntime(profile);
        Path tmpDir = profile.getRootfs().getTmpDir();
        try {
            Files.deleteIfExists(tmpDir.resolve(WfHudDriver.SHM_FILE_NAME));
            Files.deleteIfExists(tmpDir.resolve(
                    LaunchPlan.SHM_SOCKET_NAME + "-" + LaunchPlan.SHM_SOCKET_ID));
            Files.deleteIfExists(tmpDir.resolve(
                    LaunchPlan.WAYLAND_SOCKET_NAME + "-" + LaunchPlan.WAYLAND_SOCKET_ID));
        } catch (IOException e) {
            Log.w(TAG, "Failed to remove stale runtime sockets, continuing.", e);
        }
    }

    private void clean() {
        if (!cleaning.compareAndSet(false, true))
            return;
        launched = false;
        // 收尾一开始就不再接外接键鼠：合成器马上要 stop/destroy，而鼠标还在不停发事件。
        containerRunning = false;
        // 按键状态跟着容器一起作废，否则下一次进容器时"这个键还按着"会让第一次点击被吞掉。
        // 键盘的按住名单同理：合成器马上就没了，这里不用补松开事件，清掉即可。
        pointerButtonsDown = 0;
        virtualButtonsDown = 0;
        physicalKeysDown.clear();
        // 滚轮的"攒了几格"和捕获标记也跟着作废：新容器起来后一切从头算，避免上一次残留的
        // 半格在第一次滚动时就吐出去。
        scrollAccumulatorX = 0;
        scrollAccumulatorY = 0;
        // 攒着还没发的那一条指针移动也作废（见 queuePointer）：合成器马上就没了，
        // 排着的那个 flush 任务再跑一次只会扑空，还会在容器退出后多留一个引用。
        synchronized (pointerLock) {
            pointerHandler.removeCallbacks(pointerFlushTask);
            pointerFlushScheduled = false;
            pendingPointerType = -1;
            pendingPointerX = 0;
            pendingPointerY = 0;
            pointerPositionSent = false;
            lastPointerX = Float.NaN;
            lastPointerY = Float.NaN;
        }
        if (helperExecutor != null) {
            try {
                if (!helperExecutor.stopAndWait(true, 1, TimeUnit.SECONDS))
                    Log.w(TAG, "winfusionhelper agent did not exit within 1 second.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (shellExecutor != null) {
            try {
                if (!shellExecutor.stopAndWait(true, 1, TimeUnit.SECONDS))
                    Log.w(TAG, "Wine did not exit within 1 second.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        stopWineServer();
        if (shmServer != null)
            shmServer.stop();
        controllerRouter.stop();
        // 顺序不能反：先让路由器丢掉引用（震动线程若还在派发，onRumble 开头的
        // driver != sourceDriver 会挡掉），再拆映射 —— unmap 之后再访问那块 buffer 是崩进程。
        controllerRouter.setDriver(null);
        if (controllerShmDriver != null) {
            controllerShmDriver.detach();
            controllerShmDriver = null;
        }
        controllerDriver = null;
        if (helperDriver != null) {
            helperDriver.detach();
            helperDriver = null;
        }
        if (hudDriver != null) {
            hudDriver.detach();
            hudDriver = null;
        }
        if (netShmDriver != null) {
            netShmDriver.close();
            netShmDriver = null;
        }
        // 两者都是 rootfs 里的独立进程：合成器直接杀掉，PulseAudio 先 -k 让守护进程自己退出
        FluidSynthServer.stop();
        PulseAudioServer.stop(profile.getRootfs().getRootfsDir());
        if (weston != null) {
            weston.stop();
            weston.destroy();
        }
        // weston 与 SHM server 都已停下，socket 不会再被写；顺手把 wineserver 目录与 esync
        // 文件也清掉，避免退出后 tmp 里继续堆上一轮的残骸。
        cleanRuntimeFiles();
        // 关闭缓冲与文件写入，但立刻补一个新的空实例而不是置空：
        // getWineLog() 只要返回过一次 null，早已绑定它的日志弹窗就再也接不上后续日志了
        wineLog.close();
        wineLog = new WineLog();
        if (executor != null)
            executor.shutdown();

        try {
            profile.getRootfs().deleteUserHomeSymlink();
        } catch (IOException e) {
            Log.e(TAG, "Failed to delete user home symlink.", e);
        }

        shmServer = null;
        weston = null;
        westonInput = null;
        shellExecutor = null;
        helperExecutor = null;
        executor = null;
        // 指针线程到此没人用了，必须停掉：它是一个 Looper 线程，留着就是一个永不退出的
        // native 线程，并且它的 Handler 一直强引用着这个 Launcher 与消息队列。容器反复进出
        // 时会一份份攒下来。收尾之后即使还有人往里 post，postDelayed 也会返回 false，
        // queuePointer 已经按"当场发"处理（那里再判不到输入通道，会直接丢掉）。
        pointerThread.quitSafely();

        // 释放对页面视图与回调的引用，切断 Launcher → Activity 的持有链
        callback = null;
        westonSurfaceView = null;
        overlayView = null;
        overlayController = null;
    }

    public interface Callback {

        void onStageChanged(boolean finished, @StringRes int resId);

        void onProgressChanged(long currentBytes, long totalBytes);

        void onLaunchFailed(@Nullable String reason);

        void onRunningFatal(@NonNull String reason);

        void onShellOutput(@NonNull String out);

        void onShellExit(int exitCode);

        /**
         * 辅助驱动已经建好，容器侧与宿主侧的那块共享映射可以用了。
         *
         * <p>与 {@link #onStageChanged} 分开：那个在 configure 结束时就发「完成」，
         * 而驱动是之后在起桌面之前才建的（{@code startHelperDriver()}）。需要在这块映射
         * 上挂监听的人（任务管理器、安卓侧 HUD）只能等这个回调。</p>
         *
         * <p>默认空实现：绝大多数回调方不关心驱动。</p>
         */
        default void onHelperDriverReady() {
        }

        /**
         * 一条「不影响启动」的问题：壁纸没画上、音频守护进程没起来、可选模块缺失之类。
         *
         * <p>
         * 与 {@link #onLaunchFailed} 的分界是「能不能进容器」：这些失败只让功能缺一块，
         * 容器本身照常起来，所以页面只需要给用户一条土司/气泡，不能再弹一个必须确认、
         * 点完就退出的对话框——那等于让纯观感的问题把整个容器锁在门外。
         * </p>
         *
         * <p>默认空实现：不关心的地方可以不管。</p>
         *
         * @param message 给用户看的一句话
         */
        default void onWarning(@NonNull String message) {
        }

        /**
         * 容器里点开了一条链接，且总设置是「每次询问」。
         * <p>
         * 在后台线程上回调（native 驱动的回调线程），页面自己切主线程弹确认框；
         * 用户点了「打开」再调 {@link Launcher#openLink}。不弹也没关系 —— 容器侧
         * 那条 {@code open} 已经拿到返回值走掉了，链接只是没被打开。
         * </p>
         */
        default void onOpenLinkRequest(@NonNull String target) {
        }

        /**
         * 容器已经跑起来了：wine 主进程与容器侧 helper 都已经拉起。
         *
         * <p>
         * 与 {@link #onStageChanged} 分开：那个的「完成」只是配置阶段结束，之后还要装 wfm、
         * 起桌面、拉 wine。需要「现在可以对容器动手」的入口（例如暂停按钮）只能等这里，
         * 否则用户能在 wineboot 还在配置前缀时把它停住，前缀就永远配不完了。
         * </p>
         *
         * <p>默认空实现：不关心的地方可以不管。</p>
         */
        default void onContainerStarted() {
        }

        /**
         * 容器里的文本输入状态变了（有没有窗口在收字、以及光标矩形）。
         *
         * <p>
         * 由合成器线程回调，页面要自己切主线程再动输入法。
         * </p>
         *
         * <p>
         * 判断该不该弹键盘要看 {@code state.hasCaret()}，不要只看 focused：wine 的 enable
         * 判据是「窗口拿到键盘焦点」，进了容器就是 true，跟光标在不在输入框里无关；
         * 真正表示「光标落进了可编辑位置」的是客户端发来的非零光标矩形。
         * </p>
         *
         * <p>默认空实现：不关心的地方可以不管。</p>
         */
        default void onTextInputState(@NonNull Weston.TextInputState state) {
        }

        /**
         * 容器里复制了一段文本，要写进系统剪贴板。
         *
         * <p>由合成器线程回调，页面自己切主线程。</p>
         *
         * <p>默认空实现：不关心的地方可以不管。</p>
         */
        default void onClipboardText(@Nullable String text) {
        }
    }
}
