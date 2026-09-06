package com.winfusion.feature.launcher;

import static com.winfusion.core.wayland.Constants.*;

import android.content.Context;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.winfusion.core.compression.exception.CompressorException;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.shell.ShellExecutor;
import com.winfusion.core.shm.SHMDriverType;
import com.winfusion.core.shm.SHMServer;
import com.winfusion.core.shm.SHMServerCallback;
import com.winfusion.core.shm.driver.BaseSHMDriver;
import com.winfusion.core.shm.driver.GameControllerDriver;
import com.winfusion.core.shm.driver.MIDIDriver;
import com.winfusion.core.shm.driver.TaskManagerDriver;
import com.winfusion.core.shm.exception.SHMServerException;
import com.winfusion.core.wayland.Weston;
import com.winfusion.core.wayland.WestonConfig;
import com.winfusion.core.wayland.WestonSurfaceView;
import com.winfusion.core.wayland.WestonInput;
import com.winfusion.core.wayland.exception.WaylandException;
import com.winfusion.feature.input.event.ControllerAxisEvent;
import com.winfusion.feature.input.event.ControllerButtonEvent;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.event.MouseButtonEvent;
import com.winfusion.feature.input.event.MousePointerEvent;
import com.winfusion.feature.input.event.MouseScrollEvent;
import com.winfusion.feature.input.controller.AndroidGameControllerRouter;
import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.key.AndroidKeymap;
import com.winfusion.feature.input.key.WaylandButtonKeymap;
import com.winfusion.feature.input.key.WaylandKeymap;
import com.winfusion.feature.input.overlay.OverlayController;
import com.winfusion.feature.input.overlay.OverlayView;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.feature.launcher.audio.PulseAudioServer;
import com.winfusion.feature.launcher.configure.AudioConfigure;
import com.winfusion.feature.launcher.configure.Box64Configure;
import com.winfusion.feature.launcher.configure.BuiltinManager;
import com.winfusion.feature.launcher.configure.Configure;
import com.winfusion.feature.launcher.configure.Direct3DComponentConfigure;
import com.winfusion.feature.launcher.configure.DirectXWrapperConfigure;
import com.winfusion.feature.launcher.configure.DriveConfigure;
import com.winfusion.feature.launcher.configure.GraphicsDriverConfigure;
import com.winfusion.feature.launcher.configure.RootfsConfigure;
import com.winfusion.feature.launcher.configure.SoundfontConfigure;
import com.winfusion.feature.launcher.configure.WineConfigure;
import com.winfusion.feature.launcher.configure.XkbConfigure;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.manager.Rootfs;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.LaunchMode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class Launcher {

    private static final String TAG = "Launcher";
    public static final String SHM_KEY = "WINFUSION_SHM";
    public static final String SHM_SOCKET_NAME = "shm";
    public static final int SHM_SOCKET_ID = 0;
    public static final String WAYLAND_SOCKET_NAME = "wayland";
    public static final int WAYLAND_SOCKET_ID = 0;
    private static final String WFM_DIRECTORY_NAME = "winfusion";
    private static final String WFM_FILE_NAME = "wfm.exe";
    private static final String WFM_WINDOWS_PATH = "C:\\winfusion\\wfm.exe";
    private static final Object INSTALL_LOCK = new Object();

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
    private Weston weston;
    private WestonInput westonInput;
    private WestonSurfaceView westonSurfaceView;
    private OverlayController overlayController;
    private OverlayView overlayView;
    private ShellExecutor shellExecutor;
    private ShellExecutor taskManagerExecutor;
    private WineLog wineLog;
    private volatile boolean launched = false;
    private GameControllerDriver controllerDriver;
    private TaskManagerDriver taskManagerDriver;

    public Launcher(@NonNull Context context, @NonNull LaunchMode mode, @NonNull String uuid) {
        // 只用于文件/资源访问，统一持有 application context，
        // 避免后台任务通过 Launcher 长期持有 Activity。
        this.context = context.getApplicationContext();
        controllerRouter = new AndroidGameControllerRouter(context);
        profile = new Profile(mode, uuid, Paths.get(context.getFilesDir().getAbsolutePath()));
        waylandKeymap = new WaylandKeymap();
        androidKeymap = new AndroidKeymap();
        waylandButtonKeymap = new WaylandButtonKeymap();
    }

    public void launch(@NonNull Callback callback, @NonNull WestonSurfaceView westonSurfaceView,
                       @NonNull OverlayView overlayView) {

        if (launched)
            return;
        else
            launched = true;

        executor = new ThreadPoolExecutor(16, 16, 30,
                TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new ThreadPoolExecutor.AbortPolicy());
        this.callback = callback;
        this.westonSurfaceView = westonSurfaceView;
        this.overlayView = overlayView;
        overlayView.getController().setInputInterface(getInputInterface());

        executor.submit(() -> {
            try {
                SettingWrapper settingWrapper = profile.getSettingWrapper();
                profile.refreshSoundfonts();
                if (!profile.isArm64EC())
                    BuiltinManager.ensureBox64(context, settingWrapper.getContainerBox64Version());
                BuiltinManager.ensureMesa(context,
                        pickMesaVersion(settingWrapper));
            } catch (IOException | CompressorException e) {
                emit(cb -> cb.onLaunchFailed(
                        "Failed to ensure builtin components: " + e.getMessage()));
                return;
            }
            checkDirs();
            if (!configureComponents() || !launched)
                return;

            emit(cb -> cb.onStageChanged(true, 0));

            try {
                startSHMServer();
                if (!launched)
                    return;
                startWeston();
                if (!launched)
                    return;
                startControlsOverlay();

                // sleep for 1s to wait for shm and weston to start.
                // FIXME: consider using a callback to detect when shm and weston have actually started.
                Thread.sleep(1000);
                if (!launched)
                    return;
                installWfm(context);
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
     */
    @NonNull
    private static String pickMesaVersion(@NonNull SettingWrapper wrapper) {
        String opengl = wrapper.getContainerGraphicsDriverOpenGL();
        String vulkan = wrapper.getContainerGraphicsDriverVulkan();
        if (!opengl.isEmpty() && !opengl.equals(Constants.BUILTIN_MESA_VERSION))
            return opengl;
        if (!vulkan.isEmpty() && !vulkan.equals(Constants.BUILTIN_MESA_VERSION))
            return vulkan;
        return Constants.BUILTIN_MESA_VERSION;
    }

    @NonNull
    private boolean configureComponents() {
        synchronized (INSTALL_LOCK) {
            Configure[] configures = new Configure[]{
                    new RootfsConfigure(),
                    new XkbConfigure(),
                    new SoundfontConfigure(),
                    new Box64Configure(),
                    new WineConfigure(),
                    new DriveConfigure(),
                    new AudioConfigure(),
                    new GraphicsDriverConfigure(),
                    new Direct3DComponentConfigure(),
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
                emit(cb -> cb.onStageChanged(false, configure.stageResId()));
                try {
                    configure.configure(profile, context);
                    completedSize += plannedSize;
                    final long finishedSize = completedSize;
                    emit(cb -> cb.onProgressChanged(finishedSize, totalArchiveSize));
                } catch (LauncherException e) {
                    emit(cb -> cb.onLaunchFailed(e.getMessage()));
                    return false;
                }
            }
            return true;
        }
    }

    public void terminator() {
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

    public void stopControllerRouter() {
        controllerRouter.stop();
    }

    @Nullable
    public TaskManagerDriver getTaskManagerDriver() {
        return taskManagerDriver;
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

    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        return controllerRouter.dispatchKeyEvent(event);
    }

    public boolean dispatchGenericMotionEvent(@NonNull MotionEvent event) {
        return controllerRouter.dispatchGenericMotionEvent(event);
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

    private void startSHMServer() throws SHMServerException {
        String socketPath = profile.getRootfs().getTmpDir()
                .resolve(SHM_SOCKET_NAME + "-" + SHM_SOCKET_ID).toString();
        profile.getEnv().put(SHM_KEY, socketPath);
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
                if (driverType == SHMDriverType.TaskManager)
                    return new TaskManagerDriver(executor,
                            (driver, exception) ->
                                    emit(cb -> cb.onRunningFatal(exception.toString())));
                if (driverType != SHMDriverType.MIDISynth)
                    return null;
                Path soundfontPath = profile.getSoundfontPath();
                if (soundfontPath == null) {
                    Log.w(TAG, "MIDI driver requested without a configured SoundFont.");
                    return null;
                }
                int gain = profile.getSettingWrapper()
                        .getContainerAudioMIDIVolumeGain();
                return new MIDIDriver(soundfontPath.toString(), gain, executor,
                        (driver, exception) ->
                                emit(cb -> cb.onRunningFatal(exception.toString())));
            }

            @Override
            public void onDriverAttached(@NonNull BaseSHMDriver driver) {
                if (driver instanceof GameControllerDriver) {
                    controllerDriver = (GameControllerDriver) driver;
                    controllerRouter.setDriver(controllerDriver);
                }
                if (driver instanceof TaskManagerDriver)
                    taskManagerDriver = (TaskManagerDriver) driver;
                Log.d(TAG, "Driver attached: " + driver.name() + " fd: " + driver.getSharedMemoryFd());
            }

            @Override
            public void onDriverDetached(@NonNull BaseSHMDriver driver) {
                if (driver == controllerDriver) {
                    controllerDriver = null;
                    controllerRouter.setDriver(null);
                }
                if (driver == taskManagerDriver)
                    taskManagerDriver = null;
                Log.d(TAG, "Driver detached: " + driver.name());
            }
        });
        shmServer.start(executor);
    }

    private void checkDirs() {
        Rootfs rootfs = profile.getRootfs();
        try {
            FileUtils.checkDirectory(rootfs.getRootfsDir());
            FileUtils.checkDirectory(rootfs.getTmpDir());
            FileUtils.checkDirectory(rootfs.getXkbDir());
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

    private Path wfmPath;

    private void installWfm(@NonNull Context context) throws IOException {
        Path directory = profile.getContainer().getWinePrefixDir().resolve("drive_c")
                .resolve(WFM_DIRECTORY_NAME);
        Files.createDirectories(directory);
        Path target = directory.resolve(WFM_FILE_NAME);
        if (!Files.isRegularFile(target))
            FileUtils.copyFileFromAssets(context, Constants.WFM_PACKAGE_NAME, target);
        wfmPath = target;
    }

    private void startWeston() throws WaylandException {
        Rootfs rootfs = profile.getRootfs();
        String waylandDisplay = WAYLAND_SOCKET_NAME + "-" + WAYLAND_SOCKET_ID;
        profile.getEnv().put("XDG_RUNTIME_DIR", rootfs.getTmpDir().toString());
        profile.getEnv().put("WAYLAND_DISPLAY", waylandDisplay);

        weston = new Weston();
        westonInput = weston.getInput();

        SettingWrapper wrapper = profile.getSettingWrapper();
        WestonConfig westonConfig = weston.getConfig();
        westonConfig.setSocketPath(rootfs.getTmpDir().resolve(waylandDisplay).toString());
        westonConfig.setXkbConfigRootPath(rootfs.getXkbDir().toString());
        westonConfig.setXdgRuntimePath(rootfs.getTmpDir().toString());
        westonConfig.setRenderRefreshRate(wrapper.getContainerDisplayRefreshRate());
        westonConfig.setRendererType(mapDisplayRenderer(wrapper.getContainerDisplayRendererBackend()));
        String[] resolution = wrapper.getContainerDisplayResolution().toLowerCase().split("x");
        westonConfig.setScreenWidth(Integer.parseInt(resolution[0]));
        westonConfig.setScreenHeight(Integer.parseInt(resolution[1]));

        weston.start(executor);
        weston.setWestonGLSurfaceView(westonSurfaceView);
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
        profile.getEnv().put("WINFUSION_HOME", profile.getFilesDir().toString());
        EnvVars envVars = new EnvVars(
                profile.getSettingWrapper().getContainerEnvVars());
        for (String name : envVars)
            profile.getEnv().put(name, envVars.get(name));

        DebugSettingsConfig debugConfig = DebugSettingsConfig.getInstance();
        profile.getEnv().put("WINEDEBUG", debugConfig.getWineDebugValue());
        profile.getEnv().put("BOX64_LOG", String.valueOf(debugConfig.getBox64LogLevel()));

        wineLog = new WineLog();
        try {
            wineLog.setFileWriteEnabled(context, debugConfig.isWriteLogToFile());
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to enable log file writing, continue without it.", e);
        }

        shellExecutor = new ShellExecutor()
                .setCommand(buildCommand())
                .putEnv(profile.getEnv())
                .setWorkingDir(profile.getContainer().getUserHomeDir())
                .onStdOut(this::writeLog)
                .onStdErr(this::writeLog)
                .onExit(i -> emit(cb -> cb.onShellExit(i)))
                .exec();
        startTaskManagerAgent();
    }

    private void startTaskManagerAgent() {
        try {
            if (profile.getWineBinaryPath() == null ||
                    (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
                return;
            ShellExecutor executor = new ShellExecutor().putEnv(profile.getEnv());
            if (profile.isArm64EC()) {
                executor.setCommand(
                        profile.getWineBinaryPath().toString(),
                        "wftm.exe"
                );
            } else {
                executor.setCommand(
                        profile.getBox64BinaryPath().toString(),
                        profile.getWineBinaryPath().toString(),
                        "wftm.exe"
                );
            }
            taskManagerExecutor = executor
                    .setWorkingDir(profile.getContainer().getUserHomeDir())
                    .onStdOut(line -> Log.d(TAG, "wftm: " + line))
                    .onStdErr(line -> Log.w(TAG, "wftm: " + line))
                    .onExit(code -> Log.i(TAG, "wftm exited: " + code))
                    .exec();
        } catch (IOException e) {
            Log.e(TAG, "Failed to start TaskManager agent.", e);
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

    @NonNull
    private String[] buildCommand() {
        if (profile.getWineBinaryPath() == null ||
                (!profile.isArm64EC() && profile.getBox64BinaryPath() == null))
            throw new IllegalArgumentException("Binary path is not set.");

        String resolution = profile.getSettingWrapper().getContainerDisplayResolution().toLowerCase();

        if (profile.getMode() == LaunchMode.Shortcut) {
            SettingWrapper wrapper = profile.getSettingWrapper();
            String target = wrapper.getShortcutInfoTarget();
            if (target == null || target.isEmpty())
                throw new IllegalArgumentException("Shortcut target is not set.");
            String args = wrapper.getShortcutInfoExecArgs();
            ArrayList<String> command = new ArrayList<>();
            if (!profile.isArm64EC())
                command.add(profile.getBox64BinaryPath().toString());
            command.add(profile.getWineBinaryPath().toString());
            command.add("explorer.exe");
            command.add("/desktop=shell," + resolution);
            command.add(target);
            if (args != null && !args.isEmpty())
                command.addAll(Arrays.asList(args.trim().split("\\s+")));
            return command.toArray(new String[0]);
        }

        if (wfmPath == null)
            throw new IllegalArgumentException("WFM path is not set.");

        ArrayList<String> command = new ArrayList<>();
        if (!profile.isArm64EC())
            command.add(profile.getBox64BinaryPath().toString());
        command.add(profile.getWineBinaryPath().toString());
        command.add("explorer.exe");
        command.add("/desktop=shell," + resolution);
        command.add(WFM_WINDOWS_PATH);
        return command.toArray(new String[0]);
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
            if (westonInput == null)
                return;

            switch (event.getType()) {
                case Relative -> westonInput.performPointer(WESTON_POINTER_MOTION_REL, event.getX(),
                        event.getY());
                case Absolute -> westonInput.performPointer(WESTON_POINTER_MOTION_ABS, event.getX(),
                        event.getY());
            }
        }

        @Override
        public void onMouseButtonEvent(@NonNull MouseButtonEvent event) {
            if (westonInput == null)
                return;

            Log.d(TAG, event.toString());

            switch (event.getState()) {
                case Pressed ->
                        westonInput.performButton(waylandButtonKeymap.toCode(event.getButton()),
                                WL_POINTER_BUTTON_STATE_PRESSED);
                case Released ->
                        westonInput.performButton(waylandButtonKeymap.toCode(event.getButton()),
                                WL_POINTER_BUTTON_STATE_RELEASED);
            }
        }

        @Override
        public void onMouseScrollEvent(@NonNull MouseScrollEvent event) {
            if (westonInput == null)
                return;

            Log.d(TAG, event.toString());

            switch (event.getDir()) {
                case Horizontal -> westonInput.performAxis(WL_POINTER_AXIS_HORIZONTAL_SCROLL,
                        event.getValue(), false, 0);
                case Vertical -> westonInput.performAxis(WL_POINTER_AXIS_VERTICAL_SCROLL,
                        event.getValue(), false, 0);
            }
        }
    };

    private void stopWineServer() throws IOException, InterruptedException {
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
            command.exec();
            if (!command.waitFor(1, TimeUnit.SECONDS)) {
                command.stop(true);
                Log.w(TAG, "wineserver " + option + " timed out.");
            }
        }
    }

    private void clean() {
        if (!cleaning.compareAndSet(false, true))
            return;
        launched = false;
        if (taskManagerExecutor != null) {
            try {
                if (!taskManagerExecutor.stopAndWait(true, 1, TimeUnit.SECONDS))
                    Log.w(TAG, "TaskManager agent did not exit within 1 second.");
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
        try {
            stopWineServer();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            Log.e(TAG, "Failed to stop wineserver.", e);
        }
        if (shmServer != null)
            shmServer.stop();
        controllerRouter.stop();
        controllerDriver = null;
        taskManagerDriver = null;
        PulseAudioServer.stop();
        if (weston != null) {
            weston.stop();
            weston.destroy();
        }
        if (wineLog != null) {
            wineLog.close();
            wineLog = null;
        }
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
        taskManagerExecutor = null;
        wineLog = null;
        executor = null;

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
    }
}
