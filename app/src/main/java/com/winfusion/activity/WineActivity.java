package com.winfusion.activity;

import static android.content.Context.MODE_PRIVATE;
import static android.view.View.GONE;
import static android.view.View.INVISIBLE;
import static android.view.View.VISIBLE;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.view.WindowManager;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.core.view.GravityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.ItemKeyboardShortcutBinding;
import com.winfusion.databinding.ActivityWineBinding;
import com.winfusion.dialog.ControlOverlayDialogFragment;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.dialog.LaunchProgressDialogFragment;
import com.winfusion.dialog.LogDialogFragment;
import com.winfusion.dialog.TaskManagerDialogFragment;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.core.wayland.Weston;
import com.winfusion.core.wayland.WestonInputConnection;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.launcher.Launcher;
import com.winfusion.feature.launcher.WineSuspender;
import com.winfusion.feature.launcher.log.WineLog;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Overlay;
import com.winfusion.feature.manager.OverlayManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.input.event.KeyState;
import com.winfusion.feature.input.event.KeyboardEvent;
import com.winfusion.feature.input.interfaces.InputInterface;
import com.winfusion.feature.input.key.StandardKey;
import com.winfusion.feature.input.overlay.OverlayController;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.input.overlay.KeyboardRenderer;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.feature.hud.shm.WfHudDriver;
import com.winfusion.feature.hud.shm.WfHudShm;
import com.winfusion.feature.taskmanager.shm.WfHelperDriver;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;

import java.util.Objects;

public class WineActivity extends AppCompatActivity implements LogDialogFragment.WineLogProvider {

    private static final String TAG = "WineActivity";
    private static final String LAUNCH_PROGRESS_DIALOG_TAG = "LaunchProgressDialog";
    private static final String TASK_MANAGER_DIALOG_TAG = "TaskManagerDialog";
    private static final String LOG_DIALOG_TAG = "LogDialog";

    /** 悬浮球的开关与位置，跟着容器界面走，存在 launcher_state 里。 */
    private static final String PREF_BALL_ENABLED = "floating_ball_enabled";
    private static final String PREF_BALL_X = "floating_ball_translation_x";
    private static final String PREF_BALL_Y = "floating_ball_translation_y";
    /** 悬浮球展开后占掉的高度（两个 40dp 按钮 + 两道 8dp 间距），拖动时要在顶部留出来。 */
    private static final float BALL_EXPAND_HEIGHT_DP = 96f;
    /**
     * 上下各把多宽的一条边缘还给容器（见 {@link #applySystemGestureExclusion}）。
     * 两条带加起来必须留在系统的"手势排除"总量之内：报整屏会被系统整个忽略。
     */
    private static final float GESTURE_EXCLUSION_BAND_DP = 64f;

    private ActivityWineBinding binding;
    private Launcher launcher;

    /**
     * 安卓 HUD 超过这么久没有新数据就收起（写方停了：游戏退出或切走）。
     * <p>
     * 容器里的节点每秒只发布一次采样，所以这个阈值必须大于 1 秒，否则游戏正常运行时
     * 也会被误判成「写方停了」而闪烁。取 1150ms：留 150ms 余量吸收轮询与主线程延迟，
     * 同时让「关闭后收起」的观感尽量贴近 1 秒。
     * </p>
     */
    private static final long HUD_STALE_MS = 1150L;
    /**
     * 多久检查一次上面那个超时。
     * <p>
     * 100ms 与驱动的轮询步长一致：超时一到就能被发现，不额外拖一截检查间隔。
     * </p>
     */
    private static final long HUD_STALE_CHECK_MS = 100L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** 最近一次收到 HUD 数据的本机时刻；0 表示还没收到过。 */
    private long lastHudAt;
    @Nullable
    private WfHudDriver.Listener hudListener;
    @Nullable
    private Runnable hudStaleCheck;
    private LaunchMode mode;
    private String uuid;
    private String title;
    private String execPath;
    private Container container;
    private Shortcut shortcut;
    private int launchProgress = -1;
    private Overlay editingOverlay;
    /**
     * 容器内导入控件文件。
     *
     * <p>玩游戏时临时想起某个方案没导进来，直接在抽屉里选文件导，不必退出容器。
     * 导入走的是同一套 {@link OverlayManager#importOverlay(Uri)}，落盘位置与全局设置页
     * 完全一致，退出容器后在全局列表里也能看到。</p>
     */
    /** 虚拟按键方案对话框的 tag，用它在导入完成后找到并刷新/关闭那个对话框。 */
    private static final String CONTROL_OVERLAY_DIALOG_TAG = "control_overlay_dialog";

    private final ActivityResultLauncher<Intent> overlayImportLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() != Activity.RESULT_OK
                                || result.getData() == null)
                            return;
                        Uri uri = result.getData().getData();
                        if (uri != null)
                            importOverlay(uri);
                    });
    /**
     * 侧栏里的暂停 / 恢复项。
     *
     * <p>悬浮球上的暂停动作是给触摸用的另一条路；这一项是鼠标用户的入口——打开抽屉本身
     * 就会释放指针捕获。启动完成之前保持禁用。</p>
     */
    @Nullable
    private MenuItem suspendMenuItem;
    /** 侧栏里的悬浮球开关。 */
    @Nullable
    private MenuItem ballMenuItem;
    /**
     * 悬浮球开关是否打开（持久化在 {@link Constants#CONFIG_NAME} 里）。
     *
     * <p>默认关闭：悬浮球上的键盘与暂停在侧栏里各有同一个入口，默认露出来会让人
     * 以为它是主要操作方式，反而忽略侧栏。需要的人可以在侧栏里打开。</p>
     */
    private boolean ballEnabled = false;
    /** 容器是否已经跑起来；没起来之前悬浮球不显示，免得把 wineboot 停住。 */
    private boolean containerStarted;
    /** 悬浮球当前是否展开着两个动作按钮。 */
    private boolean ballExpanded;
    /** 位置是否已经从偏好里恢复过；只在第一次真正显示时恢复一次。 */
    private boolean ballPositionRestored;
    /** 判定「拖动」还是「点击」的位移阈值。 */
    private int touchSlop;
    /**
     * 最近一次实测到的停靠式系统键盘高度（px）。
     *
     * <p>悬浮键盘不占屏幕底部，不会产生这个高度；输入法档用不上它（悬浮时内容区为 0），
     * 快捷键 / 电脑键盘两档没有可沿用的 IME 高度时按键盘宽高比另算。</p>
     */
    private int lastImeHeight;

    /** 面板当前停在哪一档，与 {@link #applyKeyboardMode(int)} 的入参一致。 */
    private int keyboardMode = KEYBOARD_MODE_IME;

    /** 系统键盘此刻是否可见：用来区分"用户自己收起键盘"和"我们切档时主动收掉"。 */
    private boolean imeVisible;

    /** 当前可见的系统键盘占用的底部高度（px）；悬浮键盘可见但不占底部，这里是 0。 */
    private int imeBottom;

    /** 最近一次可见的系统键盘是否是悬浮键盘（可见但不占底部 inset）。 */
    private boolean imeFloating;

    /** 面板内容区当前显示哪一档。 */
    private static final int KEYBOARD_MODE_IME = 0;
    private static final int KEYBOARD_MODE_SHORTCUTS = 1;
    private static final int KEYBOARD_MODE_COMPUTER = 2;

    /**
     * 常用快捷键：面板上显示的按键名、说明文案、按顺序按下的物理键。
     *
     * <p>点一下就是"依次按下、再逆序抬起"，与虚拟控件发键走同一条通道。</p>
     */
    private record KeyShortcut(String text, int labelRes, StandardKey[] keys) {
    }

    private static final KeyShortcut[] KeyShortcuts = {
            new KeyShortcut("Ctrl+C", R.string.shortcut_copy,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.C}),
            new KeyShortcut("Ctrl+V", R.string.shortcut_paste,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.V}),
            new KeyShortcut("Alt+Tab", R.string.shortcut_switch_app,
                    new StandardKey[]{StandardKey.LAlt, StandardKey.Tab}),
            new KeyShortcut("Ctrl+A", R.string.shortcut_select_all,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.A}),
            new KeyShortcut("Ctrl+Z", R.string.shortcut_undo,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.Z}),
            new KeyShortcut("Ctrl+X", R.string.shortcut_cut,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.X}),
            new KeyShortcut("Ctrl+S", R.string.shortcut_save,
                    new StandardKey[]{StandardKey.LCtrl, StandardKey.S}),
            new KeyShortcut("Win+D", R.string.shortcut_desktop,
                    new StandardKey[]{StandardKey.LWin, StandardKey.D}),
            new KeyShortcut("Win+Tab", R.string.shortcut_all_windows,
                    new StandardKey[]{StandardKey.LWin, StandardKey.Tab}),
            new KeyShortcut("Alt+F4", R.string.shortcut_close_window,
                    new StandardKey[]{StandardKey.LAlt, StandardKey.F4}),
            new KeyShortcut("Win+L", R.string.shortcut_lock,
                    new StandardKey[]{StandardKey.LWin, StandardKey.L}),
            new KeyShortcut("Alt+A", R.string.shortcut_screenshot,
                    new StandardKey[]{StandardKey.LAlt, StandardKey.A}),
            new KeyShortcut("Win", R.string.shortcut_start_menu,
                    new StandardKey[]{StandardKey.LWin}),
            new KeyShortcut("Tab", 0,
                    new StandardKey[]{StandardKey.Tab}),
    };
    /**
     * 宿主键的那次按下是不是已经被本 Activity 吃掉了。用来把配对的抬起一并吃掉，
     * 否则抬起会漏进容器（见 {@link #handleHostKey}）。
     *
     * <p>{@link #handleHostKey} 目前**没有接线**（用户要求不要宿主键），这个字段跟着一并留着备用。
     */
    private boolean hostKeyHeld;
    /**
     * 自动弹输入法的防抖时长。
     *
     * <p>容器里切一次窗口会连着来好几条状态（disable、enter 的 0 矩形占位、然后才是
     * 控件立起 caret），不防抖就是键盘收一下弹一下，看着像闪。</p>
     */
    private static final long AUTO_IME_DEBOUNCE_MS = 300L;
    /** 排着还没执行的输入法弹收任务，页面销毁时要摘掉（见 {@link #onDestroy()}）。 */
    @Nullable
    private Runnable textInputFocusTask;
    /** 容器最近一次报上来的文本输入状态，防抖结束后按这个值执行。 */
    @Nullable
    private Weston.TextInputState lastTextInputState;
    /** 系统剪贴板监听，随页面可见性注册 / 注销（onResume / onPause）。 */
    @Nullable
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;
    /**
     * 我们刚替容器写进系统剪贴板的那份文本。
     *
     * <p>写系统剪贴板必然回来一次 onChanged，那一次不能再推回容器——否则内容与容器
     * 自己那份绕一圈回来，白跑一趟还可能把容器里更新的值盖掉。用内容比对而不是
     * 一次性布尔标记：有些 ROM 不一定回那次 onChanged，标记就会一直挂着，
     * 把用户下一次真正复制吞掉。</p>
     */
    @Nullable
    private String clipboardWrittenByContainer;
    /** 上面那次写入的时刻（elapsedRealtime）。 */
    private long clipboardWrittenAt;
    /**
     * 自己写进系统剪贴板之后，多久之内的同内容变化算回声。
     *
     * <p>不能"匹配一次就清标记"：一次 setPrimaryClip 在部分 ROM（这台 vivo 实测）会回
     * 两次 onPrimaryClipChanged，第二次没得比就把容器刚复制的内容当成"手机侧新复制"
     * 再推回容器，把 host 那份钉死成上一次的内容。</p>
     */
    private static final long CLIPBOARD_ECHO_WINDOW_MS = 2000L;
    /**
     * 「光标进输入框 / 窗口重新拿到焦点」这类顺带同步的最小间隔。
     *
     * <p>光标每动一次 wine 就发一次 set_cursor_rectangle，不夹一下就是每跳一次闪一次
     * binder 调用；一秒足够，用户从别处复制回来再点到输入框肯定落在新的那一秒里。</p>
     */
    private static final long CLIPBOARD_REFRESH_MIN_MS = 1000L;
    /** 上一次顺带同步剪贴板的时刻（elapsedRealtime）。 */
    private long clipboardRefreshAt;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityWineBinding.inflate(getLayoutInflater());
        WineActivityArgs args = WineActivityArgs.fromBundle(getIntent().getExtras());
        mode = LaunchMode.valueOf(args.getMode());
        uuid = args.getUuid();
        execPath = args.getExecPath();

        /* 容器/快捷方式要在装配视图之前解析出来：宿主方向由容器设置决定，而方向必须在
         * 第一帧之前就定好，否则会先按系统当前方向画一帧再转过去。 */
        resolveContainer(args);
        applyDisplayOrientation();

        /* 先于 setContentView：挖孔模式与 decorFits 是窗口属性，装配视图之前设好，
         * 第一帧就是整块屏幕，不会先画一帧带黑边的再跳。容器画面要的是"整块屏幕都
         * 归它画"，包括挖孔那一条。 */
        UiUtils.setActivityEdgeToEdge(this);
        setContentView(binding.getRoot());

        /* adjustNothing 下窗口不变形，系统键盘盖在画面最上层。面板内容区留出和它一样的高度，
         * 于是系统键盘正好坐在那块区域上，面板在两档之间也不会改高度。
         *
         * 悬浮键盘可见但不占底部（ime inset 为 0），不能拿"inset 是否为 0"判断键盘有没有弹，
         * 否则切成悬浮键盘会被当成收起、面板连同键盘一起关掉。可见性走 isVisible，高度另算。 */
        ViewCompat.setOnApplyWindowInsetsListener(binding.keyboardPanel, (v, insets) -> {
            boolean visible = insets.isVisible(WindowInsetsCompat.Type.ime());
            int bottom = visible
                    ? insets.getInsets(WindowInsetsCompat.Type.ime()).bottom : 0;
            if (visible == imeVisible && bottom == imeBottom)
                return insets;

            imeVisible = visible;
            imeBottom = bottom;
            if (visible) {
                if (bottom > 0) {
                    imeFloating = false;
                    lastImeHeight = bottom;
                } else {
                    /* 键盘窗口在，但没占底部：悬浮键盘 */
                    imeFloating = true;
                }
                applyKeyboardContentHeight();
            } else if (keyboardMode == KEYBOARD_MODE_IME
                    && binding.keyboardPanel.getVisibility() == VISIBLE) {
                /* 输入法档下系统键盘被用户收起（或返回键），面板跟着收掉。
                 * 切档时是我们主动收键盘，那时档位已经不是输入法，不能连面板一起收。 */
                hideKeyboardPanel();
            }
            return insets;
        });
        UiUtils.setActivityFullscreen(this);
        showLaunchProgressDialog();

        if (container == null && shortcut == null) {
            showErrorDialog(getString(R.string.invalid_container_or_shortcut));
            return;
        }

        setupTitle();
        setupDrawerLayout();
        setupBackPress();
        setupKeepScreenOn();
        setupFloatingBall();
        // 默认把系统指针收掉：容器里画指针的是容器自己，Android 这一层再画一个就会有两个鼠标。
        updateSystemPointer(true);
        // 把上下边缘从系统手势手里要回来，否则鼠标一到屏幕边缘就被 SystemUI 截走。
        applySystemGestureExclusion();
    }

    /** 按启动模式解析出容器或快捷方式；两者都不存在时由调用方报错。 */
    private void resolveContainer(@NonNull WineActivityArgs args) {
        switch (mode) {
            case Container -> container =
                    ContainerManager.getInstance().getContainerByUUID(args.getUuid());
            case Shortcut -> {
                shortcut = ShortcutManager.getInstance().getShortcutByUUID(args.getUuid());
                // 从桌面图标直接进来时进程是全新的，快捷方式缓存还是空的；
                // 不补这一次刷新，getShortcutByUUID 必然返回 null，桌面图标就点了没反应。
                if (shortcut == null) {
                    ShortcutManager.getInstance().refreshShortcuts();
                    shortcut = ShortcutManager.getInstance().getShortcutByUUID(args.getUuid());
                }
            }
        }
    }

    /**
     * 按容器设置决定宿主方向。
     *
     * <p>容器是一块自己的虚拟显示器：横向还是纵向由设置里的「屏幕方向」决定，不能像
     * 以前那样在 manifest 里写死 {@code landscape}——那样设置项永远是摆设。</p>
     *
     * <p>方向要自己锁定（{@code SCREEN_ORIENTATION_LANDSCAPE / PORTRAIT}）而不是跟随传感器：
     * 容器的输出分辨率是启动时按这个方向算的，中途跟着物理旋转转过去，画面比例就和
     * 合成器输出对不上了。</p>
     */
    private void applyDisplayOrientation() {
        SettingWrapper wrapper;
        if (container != null)
            wrapper = new SettingWrapper(container.getConfig());
        else if (shortcut != null)
            wrapper = new SettingWrapper(shortcut.getConfig());
        else
            return;

        boolean portrait = wrapper.getContainerDisplayOrientation()
                == SettingOptions.DisplayOrientation.Portrait;
        setRequestedOrientation(portrait
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
    }

    /**
     * 显示 / 隐藏 Android 自己画的那个鼠标指针。
     *
     * <p>容器里画指针的是容器自己（合成器 + Wine），Android 这一层按原始设备坐标另画一个，
     * 两个指针各走各的坐标，屏幕上就同时出现两个鼠标。容器接管输入时把系统指针收掉，只留容器
     * 那一个；抽屉打开、编辑 overlay 时要还回来，否则菜单上没有指针可用。
     *
     * <p>用 {@link android.view.View#setPointerIcon} 而不是别的办法：指针图标就是按指针位置
     * 在视图树上问出来的（{@code ViewGroup.onResolvePointerIcon}），把根视图和铺满画面的
     * overlay 都设成 {@link PointerIcon#TYPE_NULL}（"不画"），系统就不再画它。这里在输入事件
     * 之外调用，图标会立刻推给系统；在事件派发中间调用会被 framework 跳过，不生效。
     */
    private void updateSystemPointer(boolean hidden) {
        if (binding == null)
            return;
        // 该显示时传 null 而不是 PointerIcon.TYPE_DEFAULT：TYPE_DEFAULT 已废弃（它本身就是
        // TYPE_ARROW），而 null 的语义正好是「撤掉覆盖、让视图树按默认指针解析」，
        // 只有该藏起来的时候才用 TYPE_NULL 明确要求"不画"。
        PointerIcon icon = hidden
                ? PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)
                : null;
        binding.getRoot().setPointerIcon(icon);
        binding.overlay.setPointerIcon(icon);
    }

    /**
     * 把窗口的上下两条边缘带声明成"别在这里做系统手势"。
     *
     * <p>屏幕边缘归 SystemUI 的手势：底部上滑是"回桌面 / 最近任务"，顶部下拉是状态栏。鼠标
     * （主键会被系统提升成触摸）一进这些区域就可能被它截走。
     *
     * <p>系统允许应用声明 exclusion rect（{@code View#setSystemGestureExclusionRects}，API 29+），
     * 这份矩形由输入分发器从手势区域里减掉。
     *
     * <p>⚠ <b>这份声明拦不住底部那两条手势。</b>官方文档写得很明确：返回手势（左右边缘）可以
     * 逐块排除，"主屏 / 最近任务"（底部上滑）**应用无法退出**。真正把底部要回来的手段是指针
     * 捕获（见 {@link #updatePointerCapture}）——鼠标整个归本窗口之后，系统根本收不到那一片的
     * 指针事件。这里保留这两条带，是因为它在部分 ROM 上对顶部状态栏与边缘手势仍有效，且成本为零。
     *
     * <p>⚠ 还有总量上限：系统只考虑纵向合计约 200dp 的排除区
     * （{@code View#getSystemGestureExclusionLimit()}），**报整屏会被整个忽略**，所以只报上下
     * 两条带、各 {@link #GESTURE_EXCLUSION_BAND_DP}。也必须在布局完成之后再报：拿不到宽高就
     * 先 post 等一帧。
     */
    private void applySystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
            return;
        binding.getRoot().post(() -> {
            if (binding == null)
                return;
            int width = binding.getRoot().getWidth();
            int height = binding.getRoot().getHeight();
            if (width <= 0 || height <= 0)
                return;
            int band = Math.min((int) UiUtils.dpToPx(this, GESTURE_EXCLUSION_BAND_DP),
                    height / 2);
            binding.getRoot().setSystemGestureExclusionRects(List.of(
                    new Rect(0, 0, width, band),
                    new Rect(0, height - band, width, height)));
        });
    }

    /**
     * 把鼠标彻底交给容器：请求指针捕获，并让整棵视图树都能接住捕获后的鼠标事件。
     *
     * <p>捕获之后 Android 交给应用的是**相对位移**（系统指针就地不动，本来也没有绝对位置可
     * 给），而且**不经过** {@code dispatchTouchEvent} / {@code dispatchGenericMotionEvent}，
     * 走的是 {@code OnCapturedPointerListener}（或自定义 View 的 {@code onCapturedPointerEvent}）。
     * framework 把它送给"焦点所在的那个 View"，只要求那个 View 与请求捕获的 View 在同一棵视图
     * 树里——具体落到哪个不好保证（这棵树里还压着一个 1dp 的输入法 View），所以干脆整棵树都挂上
     * 同一个 listener：落到谁身上都进得了容器。
     *
     * <p>同时把捕获状态回调挂到画面 View 上：状态以系统为准（窗口失焦它会自己收走捕获），界面
     * 只负责在"该给容器"时请求、"该给界面"时还回去。
     */
    private void setupPointerCapture() {
        // launcher 可能没建起来（启动器构造失败时 startLauncher 会把它留成 null）。
        if (launcher != null) {
            binding.surface.setPointerCaptureListener(hasCapture -> {
                launcher.onPointerCaptureChanged(hasCapture);
                // 拿到了捕获，但这一刻不该由容器接管（抽屉打开 / 正在编辑 overlay / 输入未就绪）：
                // 立刻还回去。否则系统已经把鼠标从它自己手里要走了、系统指针也藏了，而事件又被
                // 下面那条判据挡掉——表现就是指针完全冻住，点一下也不恢复。
                if (hasCapture && (!inputGoesToContainer() || !launcher.isInputReady()))
                    binding.surface.releasePointerCapture();
            });
        }
        installCapturedPointerListener(getWindow().getDecorView());
    }

    private void installCapturedPointerListener(@NonNull android.view.View view) {
        // 抽屉/编辑态下不该再往容器送（与 dispatchTouchEvent / dispatchGenericMotionEvent 同一判据）：
        // 那种时候 capture 已经还回去了，这里再挡一道，免得状态切换的空档把鼠标喂进容器。
        //
        // 只有"这条通道此刻不该归容器"才还捕获（还回去，系统指针才会重新出现、hover 事件
        // 才会回来）。**单个事件认不出不等于通道该关**：认不出的动作本来就不该让捕获掉一次，
        // 否则拖动中途掉捕获，系统指针冒出来、下一条事件改走 hover 那条路，拖拽就断在半路。
        view.setOnCapturedPointerListener((v, event) -> {
            if (launcher == null)
                return false;
            if (!inputGoesToContainer() || !launcher.isInputReady()) {
                if (binding != null)
                    binding.surface.releasePointerCapture();
                return false;
            }
            return launcher.dispatchCapturedPointerEvent(event);
        });
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++)
                installCapturedPointerListener(group.getChildAt(i));
        }
    }

    /**
     * 鼠标归容器还是归界面。
     *
     * <p>给容器时请求指针捕获，好处有两个：系统不再画它自己那个指针（容器里画指针的是容器
     * 自己，屏幕上不会再多出一个），而且鼠标走到屏幕边缘也不再被 SystemUI 的手势区截走——
     * **底部那条是"主屏 / 最近任务"手势区，应用无法用 {@code setSystemGestureExclusionRects}
     * 排除它**（官方文档写明只有左右边缘的返回手势能被排除），指一进到那一片，容器里那个指针就
     * 卡住不动、要点一下才跟过来。要把这一片也要回来，只有把鼠标整个要过来这一条路。
     *
     * <p>开抽屉、编辑 overlay 时要还回去，那两个界面得用鼠标点。容器刚起来那一下不在这里请求
     * （那时可能还没起到能收输入的程度），由 {@code Launcher} 在鼠标事件里自己请求。
     */
    private void updatePointerCapture(boolean containerOwnsMouse) {
        if (binding == null)
            return;
        if (containerOwnsMouse && launcher != null && launcher.isInputReady()) {
            // 窗口没焦点时系统的 requestPointerCapture 会被直接丢掉（服务端只认焦点窗口），
            // 拿不回捕获、也没有回调；等 onWindowFocusChanged 拿到焦点时这里会再走一次。
            if (binding.surface.hasWindowFocus())
                binding.surface.requestPointerCapture();
            return;
        }
        binding.surface.releasePointerCapture();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (launcher == null)
            startLauncher();
        if (launcher != null)
            launcher.startControllerRouter();
        // launcher 到这一步才建好（见上），捕获状态回调要挂在它上面。
        setupPointerCapture();
    }

    @Override
    protected void onStop() {
        if (launcher != null)
            launcher.stopControllerRouter();
        // 页面离开就收起 HUD：后台不需要继续画，也省掉一次每秒的 invalidate
        if (binding != null)
            binding.androidHud.clear();
        super.onStop();
    }

    /**
     * 订阅容器里的 HUD 数据。
     *
     * <p>数据由容器内的 MangoHud 节点写进 hud.shm，驱动在轮询线程上读出来回调到这里。
     * 页面销毁时一定要注销 —— 驱动是 Launcher 持有的，活到容器结束，不注销就是把
     * Activity 的引用挂在那上面。</p>
     *
     * <p>显示时机不看「有没有收到过数据」，只看「最近还在不在写」：写方停了（游戏退出
     * 或切走）超过 {@link #HUD_STALE_MS} 就收起。判据用本地时刻，不比两侧的时间戳 ——
     * 容器里是 CLOCK_MONOTONIC，宿主是 CLOCK_BOOTTIME，两者相差设备累计休眠时长。</p>
     */
    /** 组装 HUD 标签颜色表（小写行名 → 颜色）。 */
    @NonNull
    private static java.util.Map<String, Integer> hudLabelColors(@NonNull SettingWrapper wrapper) {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        putColor(map, "cpu", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelCpuColor));
        putColor(map, "gpu", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelGpuColor));
        putColor(map, "ram", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelRamColor));
        putColor(map, "fps", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelFpsColor));
        putColor(map, "api", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelApiColor));
        putColor(map, "battery", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelBatteryColor));
        putColor(map, "temp", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelTempColor));
        putColor(map, "time", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudLabelTimeColor));
        return map;
    }

    /** 组装 HUD 内容颜色表（小写行名 → 颜色）。 */
    @NonNull
    private static java.util.Map<String, Integer> hudValueColors(@NonNull SettingWrapper wrapper) {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        putColor(map, "cpu", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueCpuColor));
        putColor(map, "gpu", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueGpuColor));
        putColor(map, "ram", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueRamColor));
        putColor(map, "fps", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueFpsColor));
        putColor(map, "api", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueApiColor));
        putColor(map, "battery", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueBatteryColor));
        putColor(map, "temp", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueTempColor));
        putColor(map, "time", wrapper.getContainerDisplayAndroidHudColor(
                com.winfusion.feature.setting.key.SettingKeys.ContainerDisplayAndroidHudValueTimeColor));
        return map;
    }

    /** 把 #RRGGBB 解析进颜色表；非法值跳过（用默认色）。 */
    private static void putColor(@NonNull java.util.Map<String, Integer> map,
                                 @NonNull String name, @NonNull String hex) {
        if (hex.isEmpty())
            return;
        String text = hex.startsWith("#") ? hex : "#" + hex;
        try {
            map.put(name, android.graphics.Color.parseColor(text));
        } catch (IllegalArgumentException ignored) {
        }
    }

    private void startHudUpdates() {
        // 幂等：理论上只会被 onHelperDriverReady 调一次，重复调用也没关系
        if (hudListener != null)
            return;
        if (launcher == null)
            return;
        WfHudDriver driver = launcher.getHudDriver();
        if (driver == null)
            return;
        Log.i(TAG, "Android HUD: subscribing to HUD driver");

        // HUD 显示哪些项：从容器/快捷方式的配置现读一次（进入页面时读，运行中改设置
        // 不会热更新 —— 设置页和运行中的容器是两个界面，改完下次启动生效即可）。
        String hudItems = "";
        if (container != null)
            hudItems = new SettingWrapper(container.getConfig()).getContainerDisplayAndroidHudItems();
        else if (shortcut != null)
            hudItems = new SettingWrapper(shortcut.getConfig()).getContainerDisplayAndroidHudItems();
        if (binding != null) {
            Config hudConfig = container != null ? container.getConfig()
                    : shortcut != null ? shortcut.getConfig() : null;
            SettingWrapper hudWrapper = hudConfig != null ? new SettingWrapper(hudConfig) : null;
            binding.androidHud.setVisibleItems(hudItems);
            binding.androidHud.setStyle(hudWrapper != null
                    ? hudWrapper.getContainerDisplayAndroidHudStyle() : null);
            if (hudWrapper != null) {
                binding.androidHud.setBgAlpha(hudWrapper.getContainerDisplayAndroidHudBgAlpha());
                binding.androidHud.setRowLabelColors(
                        hudLabelColors(hudWrapper));
                binding.androidHud.setRowValueColors(
                        hudValueColors(hudWrapper));
            }
        }

        hudListener = new WfHudDriver.Listener() {
            @Override
            public void onHud(@NonNull WfHudShm.Hud hud) {
                LifecycleUi.post(WineActivity.this, () -> {
                    lastHudAt = SystemClock.elapsedRealtime();
                    if (binding == null) {
                        Log.w(TAG, "Android HUD: binding is null, dropping sample");
                        return;
                    }
                    binding.androidHud.update(hud);
                });
            }
        };
        driver.addListener(hudListener);

        hudStaleCheck = new Runnable() {
            @Override
            public void run() {
                if (binding == null)
                    return;
                if (lastHudAt == 0 || SystemClock.elapsedRealtime() - lastHudAt > HUD_STALE_MS)
                    binding.androidHud.clear();
                handler.postDelayed(this, HUD_STALE_CHECK_MS);
            }
        };
        handler.postDelayed(hudStaleCheck, HUD_STALE_CHECK_MS);
    }

    private void stopHudUpdates() {
        if (launcher != null) {
            WfHudDriver driver = launcher.getHudDriver();
            if (driver != null && hudListener != null)
                driver.removeListener(hudListener);
        }
        hudListener = null;
        if (hudStaleCheck != null) {
            handler.removeCallbacks(hudStaleCheck);
            hudStaleCheck = null;
        }
        lastHudAt = 0;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 安卓 10 起读剪贴板要窗口有焦点，所以只在恢复的时候读一次
        registerClipboardListener();
    }

    @Override
    protected void onPause() {
        unregisterClipboardListener();
        if (binding != null)
            binding.overlay.resetInputState();
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (launcher != null && inputGoesToContainer() && launcher.dispatchKeyEvent(event))
            return true;
        return super.dispatchKeyEvent(event);
    }

    /**
     * 宿主键：{@code Ctrl + Alt + Esc}（键盘把 Esc 报成返回时就是 {@code Ctrl + Alt + 返回}）
     * —— 开着抽屉来回切，这是键鼠用户进出容器的通道。
     *
     * <p>说明：这条按用户要求**不保留**（用户原话「Ctrl+Alt+Esc 就算了，就让用户手动点屏幕」）。
     * 代价是抽屉只能靠触屏开：返回键被还原成容器里的 Esc / 右键，鼠标点击也被整条拦走，
     * 而抽屉是 {@code LOCK_MODE_LOCKED_CLOSED}（边缘滑不开）。要恢复的话把下面这段接回
     * {@link #dispatchKeyEvent} 即可。
     */
    @SuppressWarnings("unused")
    private boolean handleHostKey(@NonNull KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_ESCAPE && keyCode != KeyEvent.KEYCODE_BACK)
            return false;
        // binding 在 onDestroy 里置空，而窗口要等退场动画走完才消失，这段时间按键仍会派发到这里。
        if (binding == null)
            return false;

        if (event.getAction() == KeyEvent.ACTION_UP) {
            // 按下时被当成宿主键吃掉了，抬起也一并吃掉：放下去它会变成容器里的一个 Esc 抬起，
            // 或者被系统当成返回。没吃过的那次（标记为假）照旧放行。
            if (!hostKeyHeld)
                return false;
            hostKeyHeld = false;
            return true;
        }

        if (event.getAction() != KeyEvent.ACTION_DOWN)
            return false;
        if (!event.isCtrlPressed() || !event.isAltPressed())
            return false;

        hostKeyHeld = true;
        // 按住不放会不断送来重复按下：抽屉已经开/关过了，这里只吃掉、不再切换，否则它会被
        // 反复开合。
        if (event.getRepeatCount() != 0)
            return true;

        DrawerLayout drawerLayout = binding.getRoot();
        if (drawerLayout.isDrawerOpen(GravityCompat.START))
            drawerLayout.closeDrawer(GravityCompat.START);
        else
            drawerLayout.openDrawer(GravityCompat.START);
        return true;
    }

    @Override
    public boolean dispatchGenericMotionEvent(@NonNull MotionEvent event) {
        if (launcher != null && inputGoesToContainer()
                && launcher.dispatchGenericMotionEvent(event))
            return true;
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(@NonNull MotionEvent event) {
        // 外接鼠标的主键被 Android 合成为触摸事件，必须在这里拦下来，否则它会落进铺在画面上的
        // overlay 控件、被当成一根手指（见 Launcher#dispatchMouseTouchEvent）。
        if (launcher != null && inputGoesToContainer() && launcher.dispatchMouseTouchEvent(event))
            return true;
        return super.dispatchTouchEvent(event);
    }

    /**
     * 这一刻的键鼠事件该不该按"容器的输入"处理。
     *
     * <p>{@code binding} 在 {@link #onDestroy()} 里被置空，而窗口要等退场动画走完才消失：
     * 这段时间里键盘的按键、鼠标的点击仍会派发到这里。本文件其余地方
     * （{@code onPause} / {@code onWindowFocusChanged} / {@code onDestroy}）都判了
     * {@code binding != null}，而这三处输入派发最初漏了这一条——于是容器退出、或被系统
     * 重建的那一瞬间来一次点击，就是一个空指针，直接把进程带走。
     *
     * <p>抽屉开着或正在编辑 overlay 时不按容器输入处理：方向键要能选菜单，鼠标要能点菜单
     * 与拖动控件（放行给界面，见调用点）。
     */
    private boolean inputGoesToContainer() {
        if (binding == null || editingOverlay != null)
            return false;
        return !binding.getRoot().isDrawerOpen(GravityCompat.START);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            /* 重新拿到窗口焦点：可能是从别的应用/通知栏/小窗回来，而这条路径不一定走
             * onResume，剪贴板监听也不一定会送回调过来，所以在这里补一次同步。 */
            refreshClipboardIfNeeded();
            // 窗口重新拿到焦点：系统在失焦时已经把指针捕获收走了（它自己收的，不留给我们选），
            // 该给容器的话在这里重新要一次。容器还没起到能收输入时这一步只会"还回去"，无副作用。
            //
            // 判据跟输入派发用同一个（inputGoesToContainer），不是无条件 true：抽屉开着 /
            // 正在编辑 overlay 时那两块界面得能用鼠标点，这时把捕获要过来等于把点击全喂进容器。
            updatePointerCapture(inputGoesToContainer());
            return;
        }
        // 失焦之后按着的键不会再有抬起事件。不在这里补松开，容器里就一直留着"Ctrl / Shift
        // 还按着"，之后每个键都带着它——组合键全跟着变形，而且这个状态还会跨窗口带过去。
        if (launcher != null)
            launcher.releasePhysicalKeys();
        if (binding != null)
            binding.overlay.resetInputState();
        // 焦点没了，鼠标不能再算我们的（弹窗、分屏、回桌面都会走到这里）。
        updatePointerCapture(false);
    }

    @Override
    protected void onDestroy() {
        // 退出容器时把捕获还回去：窗口销毁系统也会自己收走，但显式还一次能让状态立刻一致，
        // 免得重进容器前有一段时间鼠标还被"框"着。
        updatePointerCapture(false);
        // 驱动活到容器结束，这里必须注销，否则它会一直挂着本 Activity
        stopHudUpdates();
        // 排着还没执行的弹 / 收输入法动作要摘掉：它捕获着本页，晚一步执行还会去动视图
        if (textInputFocusTask != null) {
            handler.removeCallbacks(textInputFocusTask);
            textInputFocusTask = null;
        }
        lastTextInputState = null;
        if (launcher != null) {
            launcher.terminator();
            launcher = null;
        }
        if (binding != null)
            binding.overlay.getController().setFinishEditListener(null);
        super.onDestroy();
        binding = null;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
            /* 启动进度框不能跟着关：按容器设置锁方向时，如果当前物理方向与容器方向不同，
             * 这一下配置变更就发生在 onCreate 之后、容器还没起来的时刻。 */
            if (fragment instanceof DialogFragment dialogFragment
                    && !(fragment instanceof LaunchProgressDialogFragment))
                dialogFragment.dismissAllowingStateLoss();
        }
        // 屏幕尺寸变了，原来那只球可能被挤到画面外：按当前边界重新夹一次。
        if (binding != null)
            binding.layoutBall.post(() -> {
                if (binding == null)
                    return;
                moveBallTo(binding.layoutBall.getTranslationX(),
                        binding.layoutBall.getTranslationY());
            });
        /* 手势排除矩形是按画面 View 的宽高算的，横竖对调之后要按新尺寸重报一遍，
         * 否则竖屏下上下两条带还是按横屏算的宽度。 */
        applySystemGestureExclusion();
    }

    private void setupTitle() {
        if (container != null)
            title = new SettingWrapper(container.getConfig()).getContainerInfoName();
        else if (shortcut != null)
            title = new SettingWrapper(shortcut.getConfig()).getShortcutInfoName();
    }

    /**
     * 按设置决定是否让屏幕常亮。
     * <p>
     * 容器里多数时间是在看画面而不触屏，等系统按熄屏超时把屏幕关掉很反直觉，
     * 所以「屏幕长亮」打开时给窗口加上 {@link WindowManager.LayoutParams#FLAG_KEEP_SCREEN_ON}。
     * 该标志随本 Activity 的窗口存在，退出容器页自动失效，不会影响其它页面。
     * </p>
     */
    private void setupKeepScreenOn() {
        Config config;
        if (container != null)
            config = container.getConfig();
        else if (shortcut != null)
            config = shortcut.getConfig();
        else
            return;

        if (new SettingWrapper(config).getContainerDisplayKeepScreenOn())
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /**
     * 右侧那颗可拖动的悬浮球：点一下向上展开「键盘」与「暂停」，再点收起。
     *
     * <p>拖动由 {@link BallDragListener} 处理，位置与开关都记在
     * {@link Constants#CONFIG_NAME} 里，重进容器还在原处。</p>
     */
    private void setupFloatingBall() {
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        binding.ballKeyboard.setOnClickListener(v -> {
            collapseBall();
            toggleKeyboardPanel();
        });
        binding.buttonHideKeyboard.setOnClickListener(v -> hideKeyboardPanel());
        binding.keyboardModeGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked)
                return;
            if (checkedId == R.id.button_mode_ime)
                applyKeyboardMode(KEYBOARD_MODE_IME);
            else if (checkedId == R.id.button_mode_shortcuts)
                applyKeyboardMode(KEYBOARD_MODE_SHORTCUTS);
            else
                applyKeyboardMode(KEYBOARD_MODE_COMPUTER);
        });
        setupShortcutGrid();
        binding.ballSuspend.setOnClickListener(v -> {
            collapseBall();
            toggleSuspend();
        });
        binding.ballMain.setOnTouchListener(new BallDragListener());

        ballEnabled = prefs().getBoolean(PREF_BALL_ENABLED, false);
        if (ballMenuItem != null)
            ballMenuItem.setChecked(ballEnabled);
        updateBallVisibility();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
    }

    /**
     * 打开 / 关闭悬浮球，并把选择记下来。
     *
     * @param enabled true 表示显示悬浮球
     */
    /** 手柄震动开关的当前值，以容器配置为准。 */
    private boolean isRumbleEnabled() {
        return container != null
                && new SettingWrapper(container.getConfig()).getContainerInputRumble();
    }

    /**
     * 切换手柄震动。
     *
     * <p>{@code SettingWrapper} 只改内存里的配置，写文件要显式 {@code saveConfig()}，
     * 否则这次会话有效、容器重启就丢。震动派发现在每一次都读配置，所以改完立刻生效。</p>
     */
    private void setRumbleEnabled(boolean enabled) {
        if (container == null)
            return;
        new SettingWrapper(container.getConfig()).setContainerInputRumble(enabled);
        container.saveConfig();
    }

    private void setBallEnabled(boolean enabled) {
        ballEnabled = enabled;
        if (ballMenuItem != null)
            ballMenuItem.setChecked(enabled);
        prefs().edit().putBoolean(PREF_BALL_ENABLED, enabled).apply();
        updateBallVisibility();
    }

    /**
     * 悬浮球该不该显示：开关打开且容器已经跑起来。
     *
     * <p>启动阶段即使开关是开的也不显示——那时容器还在配置前缀，露出暂停入口只会让用户
     * 把 wineboot 停住，前缀再也配不完。</p>
     */
    /** 呼出 / 收起键盘总面板。 */
    private void toggleKeyboardPanel() {
        if (binding == null)
            return;

        if (binding.keyboardPanel.getVisibility() == VISIBLE)
            hideKeyboardPanel();
        else
            showKeyboardPanel();
    }

    private void showKeyboardPanel() {
        if (binding == null)
            return;
        /* 容器没起来就别露出来：输入法桥接和发键通道都还没有，弹出来按什么都没反应。 */
        if (launcher == null)
            return;

        applyKeyboardContentHeight();
        binding.keyboardPanel.setVisibility(VISIBLE);
        ViewCompat.requestApplyInsets(binding.keyboardPanel);
        // 入口默认就是输入法，每次呼出都回到这一档。
        applyKeyboardMode(KEYBOARD_MODE_IME);
    }

    private void hideKeyboardPanel() {
        if (binding == null)
            return;
        // 收起前先松开：留着按住的键，容器里会一直压着它。
        binding.virtualKeyboard.releaseAll();
        binding.keyboardPanel.setVisibility(GONE);
        binding.textInput.hideKeyboard();
    }

    /**
     * 按当前档位与系统键盘形态计算内容区高度。
     *
     * <p>输入法档：内容区就是被系统键盘盖住的那一块。停靠键盘取最近一次的键盘高度；
     * 悬浮键盘不占屏幕底部，内容区收成 0，只留工具栏。</p>
     *
     * <p>快捷键 / 电脑键盘两档：需要一块实际放内容的高度。停靠键盘沿用最近一次的键盘高度，
     * 使这三档之间切换时面板高度不变；悬浮键盘（或本次会话还没量到过停靠键盘）没有这个
     * 高度可用，按面板宽度与键盘自身宽高比算。</p>
     */
    private void applyKeyboardContentHeight() {
        if (binding == null)
            return;

        if (keyboardMode == KEYBOARD_MODE_IME) {
            // 悬浮键盘收成 0；停靠键盘（或还没弹起但上次是停靠的）沿用 lastImeHeight，
            // 这样重新呼出面板时工具栏先出现在键盘上方，不会先缩在底部再被顶上去。
            setKeyboardContentHeight(imeFloating ? 0 : lastImeHeight);
            return;
        }

        int target = !imeFloating && lastImeHeight > 0
                ? lastImeHeight
                : fallbackKeyboardHeight();
        if (target > 0)
            setKeyboardContentHeight(target);
    }

    /**
     * 没有可沿用的 IME 高度时，按键盘自身宽高比算内容区高度。
     *
     * <p>宽度依次取内容区、面板、窗口：呼出面板时内容区还没布局，先退回窗口宽度。</p>
     */
    private int fallbackKeyboardHeight() {
        int width = binding.keyboardContent.getWidth();
        if (width <= 0)
            width = binding.keyboardPanel.getWidth();
        if (width <= 0)
            width = binding.getRoot().getWidth();
        return width > 0 ? Math.round(width / KeyboardRenderer.ASPECT_RATIO) : 0;
    }

    private void setKeyboardContentHeight(int height) {
        ViewGroup.LayoutParams params = binding.keyboardContent.getLayoutParams();
        if (params.height == height)
            return;
        params.height = height;
        binding.keyboardContent.setLayoutParams(params);
    }

    /** 快捷键网格的列数。 */
    private static final int ShortcutColumns = 6;

    /**
     * 往内容区里填常用快捷键卡片。只在第一次时构建。
     *
     * <p>按固定列数分行、每张卡 {@code layout_weight=1}：这样每张卡宽度严格相等。
     * 用 GridLayout 的 columnWeight 不行——它先按内容量自然宽度再分剩余空间，
     * 内容短的那张（Tab）就会明显更窄。</p>
     */
    private void setupShortcutGrid() {
        if (binding == null || binding.shortcutsGrid.getChildCount() > 0)
            return;

        LayoutInflater inflater = LayoutInflater.from(this);
        LinearLayout row = null;
        for (int i = 0; i < KeyShortcuts.length; i++) {
            if (i % ShortcutColumns == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                binding.shortcutsGrid.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            KeyShortcut shortcut = KeyShortcuts[i];
            ItemKeyboardShortcutBinding item = ItemKeyboardShortcutBinding.inflate(inflater, row, false);
            item.textKeys.setText(shortcut.text());
            /* 没有说明的卡片把说明行整个去掉：卡片高度是 match_parent、由同行最高的那张决定，
             * 剩下的按键名就落在卡片正中。 */
            if (shortcut.labelRes() == 0) {
                item.textLabel.setVisibility(GONE);
            } else {
                item.textLabel.setText(shortcut.labelRes());
            }
            item.getRoot().setOnClickListener(v -> sendShortcut(shortcut));
            row.addView(item.getRoot());
        }

        // 最后一行不满，补等宽空位，避免剩下的卡片被拉宽。
        int remainder = KeyShortcuts.length % ShortcutColumns;
        if (row != null && remainder != 0) {
            for (int i = remainder; i < ShortcutColumns; i++) {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }
    }

    /** 依次按下、再逆序抬起，一次组合键就发完了。 */
    private void sendShortcut(@NonNull KeyShortcut shortcut) {
        if (launcher == null)
            return;

        InputInterface input = launcher.getInputInterface();
        StandardKey[] keys = shortcut.keys();
        for (StandardKey key : keys)
            input.onKeyboardEvent(new KeyboardEvent(KeyState.Pressed, key));
        for (int i = keys.length - 1; i >= 0; i--)
            input.onKeyboardEvent(new KeyboardEvent(KeyState.Released, keys[i]));
    }

    /**
     * 切换面板内容区显示哪一档。
     *
     * @param mode {@link #KEYBOARD_MODE_IME} 手机输入法、
     *             {@link #KEYBOARD_MODE_SHORTCUTS} 快捷键、
     *             {@link #KEYBOARD_MODE_COMPUTER} 电脑键盘
     */
    private void applyKeyboardMode(int mode) {
        if (binding == null)
            return;

        int checkedId = switch (mode) {
            case KEYBOARD_MODE_SHORTCUTS -> R.id.button_mode_shortcuts;
            case KEYBOARD_MODE_COMPUTER -> R.id.button_mode_keyboard;
            default -> R.id.button_mode_ime;
        };
        keyboardMode = mode;
        binding.keyboardModeGroup.check(checkedId);

        applyKeyboardContentHeight();
        // 自绘键盘只在电脑键盘那一档出现；另外两档都要把它收掉并松开按着的键。
        if (mode == KEYBOARD_MODE_COMPUTER) {
            binding.virtualKeyboard.setInputInterface(launcher.getInputInterface());
            binding.virtualKeyboard.setVisibility(VISIBLE);
        } else {
            binding.virtualKeyboard.releaseAll();
            binding.virtualKeyboard.setVisibility(GONE);
        }
        binding.keyboardShortcuts.setVisibility(mode == KEYBOARD_MODE_SHORTCUTS ? VISIBLE : GONE);

        // 系统键盘只在输入法那一档拉起，另两档（含快捷键）都不该占着屏幕。
        if (mode == KEYBOARD_MODE_IME)
            binding.textInput.showKeyboard();
        else
            binding.textInput.hideKeyboard();
    }

    private void updateBallVisibility() {
        if (binding == null)
            return;
        boolean show = ballEnabled && containerStarted;
        if (!show) {
            setBallExpanded(false);
            binding.layoutBall.setVisibility(GONE);
            return;
        }
        binding.layoutBall.setVisibility(VISIBLE);
        if (ballPositionRestored)
            return;
        ballPositionRestored = true;
        // 位置要等球真的可见、且布局量完之后再恢复：GONE 的视图宽高都是 0，那时算出来的
        // 可拖范围会把负偏移（往左拖）截成 0，位置就丢了。
        binding.layoutBall.post(() -> {
            if (binding == null)
                return;
            moveBallTo(prefs().getFloat(PREF_BALL_X, 0f),
                    prefs().getFloat(PREF_BALL_Y, 0f));
        });
    }

    /**
     * 容器报上来的文本输入状态变了：先记下，防抖之后再动输入法。
     *
     * <p>只记最后一次状态、不按次数排队：一次切窗口会连着来好几条，排队执行就变成
     * 收一下弹一下。</p>
     */
    private void onTextInputStateChanged(@NonNull Weston.TextInputState state) {
        lastTextInputState = state;
        if (binding == null)
            return;
        if (textInputFocusTask != null)
            handler.removeCallbacks(textInputFocusTask);
        textInputFocusTask = () -> {
            textInputFocusTask = null;
            Weston.TextInputState latest = lastTextInputState;
            if (latest != null)
                applyTextInputState(latest);
        };
        handler.postDelayed(textInputFocusTask, AUTO_IME_DEBOUNCE_MS);
    }

    /**
     * 按容器状态弹 / 收输入法。
     *
     * <p>弹的判据是 {@link Weston.TextInputState#hasCaret()}，不是「窗口在收文本输入」：
     * wine 只要窗口拿到键盘焦点就 enable，用那个信号等于「一进容器就弹键盘」，
     * 而且用户把键盘收掉之后再点输入框也不会再弹（状态一直是 enable，没有新变化）。
     * 光标矩形是控件把 caret 立起来时客户端才发的那一条，才是「点进了输入框」。</p>
     *
     * <p>「聚焦但没有光标」什么都不做：不主动弹，也不去收用户手动点开的键盘。</p>
     *
     * <p>开关关掉时两个方向都不动。</p>
     */
    private void applyTextInputState(@NonNull Weston.TextInputState state) {
        /* 光标落进输入框，说明用户大概率马上要粘：先把手机侧最新的文本推过去。
         * 剪贴板监听在 Activity 没走 onPause/onResume 的情况下（下拉通知栏、小窗、
         * 分屏、输入法自己的剪贴板面板）不一定收得到回调，这里是另一个必过的入口。 */
        if (state.hasCaret())
            refreshClipboardIfNeeded();
        if (binding == null || !autoImeEnabled())
            return;
        if (!state.isFocused()) {
            binding.textInput.hideKeyboard();
            return;
        }
        if (!state.hasCaret())
            return;
        // 与键鼠派发同一判据：抽屉开着、正在编辑控件时，弹上来的输入法只会盖住
        // 界面自己的输入框；容器还没起来时也没有窗口在收输入。
        if (!containerStarted || !inputGoesToContainer())
            return;
        binding.textInput.showKeyboard();
    }

    /**
     * 注册系统剪贴板监听，并把当前内容先推一份给容器。
     *
     * <p>容器起来之前系统剪贴板里可能已经有东西了，不等下一次复制就永远同步不上。</p>
     */
    private void registerClipboardListener() {
        ClipboardManager manager = clipboardManager();
        if (manager == null || clipListener != null)
            return;
        clipListener = this::onSystemClipboardChanged;
        manager.addPrimaryClipChangedListener(clipListener);
        onSystemClipboardChanged();
    }

    private void unregisterClipboardListener() {
        ClipboardManager manager = clipboardManager();
        if (manager != null && clipListener != null)
            manager.removePrimaryClipChangedListener(clipListener);
        clipListener = null;
    }

    @Nullable
    private ClipboardManager clipboardManager() {
        return (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
    }

    /**
     * 顺带同步一次系统剪贴板（焦点回来、光标进输入框），按秒夹频。
     */
    private void refreshClipboardIfNeeded() {
        long now = SystemClock.elapsedRealtime();
        if (now - clipboardRefreshAt < CLIPBOARD_REFRESH_MIN_MS)
            return;
        clipboardRefreshAt = now;
        onSystemClipboardChanged();
    }

    /** 系统剪贴板变了：把最近一条剪贴板的文本推进容器。 */
    private void onSystemClipboardChanged() {
        String text = readSystemClipboard();
        Log.i(TAG, "clipboard push: share=" + clipboardShareEnabled()
                + " launcher=" + (launcher != null)
                + " text=" + (text == null ? "null" : text.length() + " chars"));
        if (!clipboardShareEnabled() || launcher == null)
            return;
        if (text == null || text.isEmpty())
            return;
        if (text.equals(clipboardWrittenByContainer) &&
                SystemClock.elapsedRealtime() - clipboardWrittenAt < CLIPBOARD_ECHO_WINDOW_MS) {
            // 是容器自己复制、我们刚写回去的那一份，不再推回去（标记留着，
            // 因为一次写入可能回好几次 onChanged）
            return;
        }
        launcher.pushClipboardText(text);
    }

    /**
     * 容器复制了文本，写进系统剪贴板。
     *
     * <p>只在主线程用（合成器线程的回调由 LifecycleUi 转过来）。</p>
     */
    private void applyContainerClipboard(@Nullable String text) {
        if (text == null || text.isEmpty() || !clipboardShareEnabled())
            return;
        ClipboardManager manager = clipboardManager();
        if (manager == null)
            return;
        clipboardWrittenByContainer = text;
        clipboardWrittenAt = SystemClock.elapsedRealtime();
        manager.setPrimaryClip(ClipData.newPlainText(getText(R.string.app_name), text));
        Log.i(TAG, "clipboard applied from container: " + text.length() + " chars");
    }

    @Nullable
    private String readSystemClipboard() {
        ClipboardManager manager = clipboardManager();
        if (manager == null || !manager.hasPrimaryClip())
            return null;
        ClipData data = manager.getPrimaryClip();
        if (data == null || data.getItemCount() == 0)
            return null;
        CharSequence text = data.getItemAt(0).getText();
        return text == null ? null : text.toString();
    }

    /** 「共享文本剪贴板」开关，在总设置的「通用设置」里，不按容器分。 */
    private boolean clipboardShareEnabled() {
        return GlobalSettingsConfig.getInstance().isClipboardShareEnabled();
    }

    /** 「自动弹出输入法」开关，同在总设置的「通用设置」里。 */
    private boolean autoImeEnabled() {
        return GlobalSettingsConfig.getInstance().isAutoImeEnabled();
    }

    private void toggleBallExpanded() {
        setBallExpanded(!ballExpanded);
    }

    private void collapseBall() {
        setBallExpanded(false);
    }

    private void setBallExpanded(boolean expanded) {
        if (binding == null || ballExpanded == expanded)
            return;
        ballExpanded = expanded;
        binding.ballKeyboard.setVisibility(expanded ? VISIBLE : GONE);
        binding.ballSuspend.setVisibility(expanded ? VISIBLE : GONE);
        // 展开时主球换成叉：一眼能看出再点一下是收起。
        binding.ballMain.setIconResource(expanded ? R.drawable.ic_close : R.drawable.ic_widgets);
    }

    /**
     * 把球挪到指定偏移处，并夹在父容器里面。
     *
     * @param translationX 相对布局位置的横向偏移
     * @param translationY 相对布局位置的纵向偏移
     */
    private void moveBallTo(float translationX, float translationY) {
        if (binding == null)
            return;
        View ball = binding.layoutBall;
        View parent = (View) ball.getParent();
        if (parent == null)
            return;
        float minX = -ball.getLeft();
        float maxX = parent.getWidth() - ball.getRight();
        float maxY = parent.getHeight() - ball.getBottom();
        // 顶部要留出展开两个动作按钮的高度：球要是能拖到最上面，展开时会顶出画面，
        // 那两个按钮就点不到了。展开后是两个 40dp 的按钮加两道 8dp 间距。
        float expandRoom = getResources().getDisplayMetrics().density * BALL_EXPAND_HEIGHT_DP;
        float minY = Math.min(-ball.getTop() + expandRoom, maxY);
        // 展开状态下 getTop 会变小（容器向上长），这里的范围按当前状态算即可：
        // 拖动前一定会先收起，所以量到的就是主球那一颗的高度。
        ball.setTranslationX(Math.max(minX, Math.min(maxX, translationX)));
        ball.setTranslationY(Math.max(minY, Math.min(maxY, translationY)));
    }

    private void saveBallPosition() {
        if (binding == null)
            return;
        prefs().edit()
                .putFloat(PREF_BALL_X, binding.layoutBall.getTranslationX())
                .putFloat(PREF_BALL_Y, binding.layoutBall.getTranslationY())
                .apply();
    }

    /**
     * 主球的拖动 / 点击。手指移动超过 touchSlop 才算拖动，否则抬起时当成点击去展开。
     */
    private final class BallDragListener implements View.OnTouchListener {

        private float downRawX;
        private float downRawY;
        private float downTranslationX;
        private float downTranslationY;
        private boolean dragging;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downTranslationX = binding.layoutBall.getTranslationX();
                    downTranslationY = binding.layoutBall.getTranslationY();
                    dragging = false;
                    // 自己接管了触摸，super.onTouchEvent 不会再跑，按压水波纹得自己点亮。
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > touchSlop) {
                        dragging = true;
                        v.setPressed(false);
                        // 拖动时先收起：两个动作按钮跟着球跑既挡视线，可拖范围也会随高度变化。
                        collapseBall();
                    }
                    if (dragging)
                        moveBallTo(downTranslationX + dx, downTranslationY + dy);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    if (dragging)
                        saveBallPosition();
                    else
                        toggleBallExpanded();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    if (dragging)
                        saveBallPosition();
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    /**
     * 暂停与恢复之间切换。
     */
    private void toggleSuspend() {
        if (WineSuspender.isSuspended()) {
            WineSuspender.resume();
            applySuspendState(false);
            UiUtils.showShortToast(this, getString(R.string.container_resumed));
            return;
        }
        if (!WineSuspender.suspend()) {
            // 一个进程都没停住：容器可能已经退出了，别把按钮切成「恢复」骗人。
            UiUtils.showShortToast(this, getString(R.string.container_suspend_failed));
            return;
        }
        applySuspendState(true);
        UiUtils.showShortToast(this, getString(R.string.container_suspended));
    }

    /**
     * 按暂停状态换悬浮球上的暂停动作与侧栏项的图标、文案。
     *
     * @param suspended true 表示容器当前是暂停的，入口该显示「恢复」
     */
    private void applySuspendState(boolean suspended) {
        if (binding != null) {
            binding.ballSuspend.setIconResource(
                    suspended ? R.drawable.ic_play_arrow : R.drawable.ic_pause);
            binding.ballSuspend.setContentDescription(getString(
                    suspended ? R.string.resume_container : R.string.suspend_container));
        }
        if (suspendMenuItem != null) {
            suspendMenuItem.setIcon(suspended ? R.drawable.ic_play_arrow : R.drawable.ic_pause);
            suspendMenuItem.setTitle(
                    suspended ? R.string.resume_container : R.string.suspend_container);
        }
    }

    private void setupDrawerLayout() {
        DrawerLayout drawerLayout = binding.getRoot();
        // Keep the drawer locked closed so edge-swipe cannot open it (avoids fighting
        // the system back gesture). Programmatic open/close still works.
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START);
        drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(@NonNull android.view.View drawerView) {
                // Stay open without re-enabling edge gestures.
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_OPEN,
                        GravityCompat.START);
                // 菜单要能用鼠标点，把系统指针还回来。
                updateSystemPointer(false);
                // 捕获也要还回去：捕获期间鼠标事件只会送到容器那条路上，抽屉里的条目点不动。
                updatePointerCapture(false);
                // 抽屉一开，键鼠就不往容器里送了（见 inputGoesToContainer），按着的键再也收不到
                // 抬起——比如开抽屉的那个 Ctrl+Alt，以及之前按着不放的 Shift。不补松开，容器里
                // 就一直留着它们，之后每个键都带着，组合键全跟着变形。
                if (launcher != null)
                    launcher.releasePhysicalKeys();
                // 虚拟按键同理：抽屉开着时触摸事件归抽屉，按着的控件收不到抬起，也要补一次。
                if (binding != null)
                    binding.overlay.resetInputState();
            }

            @Override
            public void onDrawerClosed(@NonNull android.view.View drawerView) {
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
                        GravityCompat.START);
                updateSystemPointer(true);
                // 抽屉关掉，鼠标重新归容器（容器没跑起来时这一步是"还回去"，见
                // updatePointerCapture 的判据）。
                updatePointerCapture(true);
            }
        });
        suspendMenuItem = binding.drawer.navView.getMenu().findItem(R.id.nav_suspend);
        if (suspendMenuItem != null) {
            // 还没起来的时候点它没有任何进程可停，而且真停住 wineboot 会把前缀配置卡死。
            suspendMenuItem.setEnabled(false);
        }
        ballMenuItem = binding.drawer.navView.getMenu().findItem(R.id.nav_floating_ball);
        binding.drawer.navView.setNavigationItemSelectedListener(item -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            int itemId = item.getItemId();
            if (itemId == R.id.nav_task_manager) {
                showTaskManagerDialog();
            } else if (itemId == R.id.nav_keyboard) {
                toggleKeyboardPanel();
            } else if (itemId == R.id.nav_log) {
                showLogDialog();
            } else if (itemId == R.id.nav_control_overlay) {
                showControlOverlayDialog();
            } else if (itemId == R.id.nav_floating_ball) {
                // 自己取反，不依赖 NavigationView 对 checkable 项的翻转行为：下面会
                // applyBallEnabled → setChecked 把菜单项状态再对齐一次。
                setBallEnabled(!ballEnabled);
            } else if (itemId == R.id.nav_suspend) {
                toggleSuspend();
            } else if (itemId == R.id.nav_quit) {
                if (launcher != null) {
                    launcher.terminator();
                    launcher = null;
                }
                finish();
            }
            return true;
        });
    }

    private void showControlOverlayDialog() {
        if (getSupportFragmentManager().findFragmentByTag(CONTROL_OVERLAY_DIALOG_TAG) != null)
            return;

        ControlOverlayDialogFragment dialog = new ControlOverlayDialogFragment();
        dialog.setRumbleEnabled(isRumbleEnabled());
        dialog.setCallback(new ControlOverlayDialogFragment.Callback() {
            @Override
            public void onCreateOverlay() {
                dismissControlOverlayDialog();
                showCreateOverlayDialog();
            }

            @Override
            public void onImportOverlay() {
                /* 不关这个对话框：选文件要离开一会儿，回来还得落在同一个列表上
                 * （列表在 onResume 里刷新）。 */
                chooseOverlayToImport();
            }

            @Override
            public void onRumbleChanged(boolean enabled) {
                setRumbleEnabled(enabled);
            }

            @Override
            public void onAdjustOpacity() {
                dismissControlOverlayDialog();
                // 全局一份，滑条自己落盘，不需要在这里额外保存。
                binding.overlay.getController().showOverlayOpacityDialog(null);
            }

            @Override
            public void onDisableOverlay() {
                dismissControlOverlayDialog();
                // 只停掉虚拟按键，不把覆盖层一起藏掉：触摸板就挂在覆盖层上，
                // 视图 GONE 之后屏幕上就再没有能移动指针的入口了。
                binding.overlay.getController().clearProfile();
                binding.overlay.setVisibility(VISIBLE);
            }

            @Override
            public void onSelectOverlay(@NonNull Overlay overlay) {
                dismissControlOverlayDialog();
                showOverlayActionDialog(overlay);
            }
        });
        dialog.show(getSupportFragmentManager(), CONTROL_OVERLAY_DIALOG_TAG);
    }

    private void dismissControlOverlayDialog() {
        androidx.fragment.app.Fragment fragment =
                getSupportFragmentManager().findFragmentByTag(CONTROL_OVERLAY_DIALOG_TAG);
        if (fragment instanceof DialogFragment dialogFragment)
            dialogFragment.dismissAllowingStateLoss();
    }

    /** 选一个 .iec 文件导进来；导入后直接进「加载 / 编辑」那一步，省一次点击。 */
    private void chooseOverlayToImport() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        /* 方案文件是自定义后缀 .iec，系统没有为它注册 MIME，只能整体放开再靠解析兜底。 */
        intent.setType("*/*");
        try {
            overlayImportLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            UiUtils.showShortToast(this, R.string.file_picker_unavailable);
        }
    }

    private void importOverlay(@NonNull Uri uri) {
        Overlay overlay = OverlayManager.getInstance().importOverlay(uri);
        if (overlay == null) {
            UiUtils.showShortToast(this, R.string.import_failed);
            return;
        }
        UiUtils.showShortToast(this, R.string.import_success);
        dismissControlOverlayDialog();
        showOverlayActionDialog(overlay);
    }

    private void showCreateOverlayDialog() {
        EditTextDialogFragment dialog = new EditTextDialogFragment(result -> {
            Overlay overlay = OverlayManager.getInstance().createOverlay(result);
            enterEditMode(overlay);
        }, null);
        dialog.setArguments(new EditTextDialogFragmentArgs.Builder(R.string.overlay_name,
                getString(R.string.untitled_overlay)).build().toBundle());
        dialog.show(getSupportFragmentManager(), null);
    }

    private void showOverlayActionDialog(@NonNull Overlay overlay) {
        String[] actions = {getString(R.string.load_and_run), getString(R.string.edit),
                getString(R.string.delete)};
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(overlay.getProfile().getName())
                        .setItems(actions, (dialog, which) -> {
                            if (which == 0)
                                loadOverlay(overlay);
                            else if (which == 1)
                                enterEditMode(overlay);
                            else
                                showDeleteOverlayDialog(overlay);
                        })
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void showDeleteOverlayDialog(@NonNull Overlay overlay) {
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.delete)
                        .setMessage(R.string.delete_overlay_description)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            OverlayManager.getInstance().deleteOverlay(overlay);
                            if (editingOverlay != null
                                    && editingOverlay.getFileName().equals(overlay.getFileName())) {
                                binding.overlay.getController().setFinishEditListener(null);
                                binding.overlay.getController().updateStatus(
                                        WidgetProvider.Status.Control);
                                // 和「关闭」同一个道理：只清掉控件，覆盖层留着给触摸板用。
                                binding.overlay.getController().clearProfile();
                                editingOverlay = null;
                                binding.overlay.setVisibility(VISIBLE);
                                // 退出编辑态要把指针还给容器，不然系统指针和捕获状态会停在编辑时。
                                updateSystemPointer(true);
                                updatePointerCapture(true);
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void loadOverlay(@NonNull Overlay overlay) {
        binding.overlay.getController().setProfile(overlay.getProfile());
        binding.overlay.getController().updateStatus(WidgetProvider.Status.Control);
        binding.overlay.setVisibility(VISIBLE);
    }

    private void enterEditMode(@NonNull Overlay overlay) {
        OverlayController controller = binding.overlay.getController();
        editingOverlay = overlay;
        // 进编辑态之后键鼠就不往容器里送了（见 inputGoesToContainer），按着的键收不到抬起，
        // 在这里补一次松开，否则容器里留着卡住的修饰键。
        if (launcher != null)
            launcher.releasePhysicalKeys();
        controller.setProfile(overlay.getProfile());
        controller.resetWidgetChanged();
        controller.setFinishEditListener(this::finishEditing);
        controller.updateStatus(WidgetProvider.Status.Edit);
        binding.overlay.setVisibility(VISIBLE);
        // 编辑要把控件拖来拖去，系统指针得在。
        updateSystemPointer(false);
        // 同理，编辑态下鼠标要归界面，否则拖不动控件、点不到编辑栏。
        updatePointerCapture(false);
    }

    private void finishEditing() {
        OverlayController controller = binding.overlay.getController();
        if (controller.isWidgetChanged()) {
            new WrappedDialogFragment(
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.save)
                            .setMessage(R.string.save_overlay_warning_description)
                            .setPositiveButton(R.string.save, (dialog, which) -> {
                                if (editingOverlay != null)
                                    OverlayManager.getInstance().saveOverlay(
                                            controller.toProfile(), editingOverlay.getFileName());
                                exitEditMode();
                            })
                            .setNegativeButton(R.string.quit, (dialog, which) -> exitEditMode())
                            .setNeutralButton(android.R.string.cancel, null)
                            .create()
            ).show(getSupportFragmentManager(), null);
        } else {
            exitEditMode();
        }
    }

    private void exitEditMode() {
        OverlayController controller = binding.overlay.getController();
        controller.setFinishEditListener(null);
        if (editingOverlay != null) {
            Overlay latest = OverlayManager.getInstance()
                    .getOverlayByFileName(editingOverlay.getFileName());
            if (latest != null)
                controller.setProfile(latest.getProfile());
        }
        controller.updateStatus(WidgetProvider.Status.Control);
        editingOverlay = null;
        updateSystemPointer(true);
        // 编辑结束，鼠标重新归容器。
        updatePointerCapture(true);
    }

    private void showTaskManagerDialog() {
        TaskManagerDialogFragment existing =
                (TaskManagerDialogFragment) getSupportFragmentManager()
                        .findFragmentByTag(TASK_MANAGER_DIALOG_TAG);
        if (existing != null && existing.isAdded()) {
            existing.setDriver(launcher != null ? launcher.getHelperDriver() : null);
            return;
        }
        TaskManagerDialogFragment dialog = new TaskManagerDialogFragment(
                launcher != null ? launcher.getHelperDriver() : null);
        dialog.show(getSupportFragmentManager(), TASK_MANAGER_DIALOG_TAG);
    }

    private void showLogDialog() {
        LogDialogFragment existing =
                (LogDialogFragment) getSupportFragmentManager().findFragmentByTag(LOG_DIALOG_TAG);
        if (existing != null && existing.isAdded())
            return;
        LogDialogFragment dialog = new LogDialogFragment(getWineLog());
        dialog.show(getSupportFragmentManager(), LOG_DIALOG_TAG);
    }

    /**
     * 获取当前容器的日志缓冲器，供日志弹窗绑定。
     * <p>
     * 走 {@link Launcher#getWineLog()}：Launcher 构造时就已经持有实例，
     * 因此容器还在启动阶段（wine 尚未跑起来）打开日志弹窗也能绑到同一个对象，
     * 后续写进去的日志会实时出现在弹窗里。
     * </p>
     *
     * @return 日志缓冲器；launcher 尚未创建时返回 null
     */
    @Nullable
    @Override
    public WineLog getWineLog() {
        return launcher == null ? null : launcher.getWineLog();
    }

    private void setupBackPress() {
        getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (editingOverlay != null) {
                    finishEditing();
                    return;
                }
                DrawerLayout drawerLayout = binding.getRoot();
                if (drawerLayout.isDrawerOpen(GravityCompat.START))
                    drawerLayout.closeDrawer(GravityCompat.START);
                else
                    drawerLayout.openDrawer(GravityCompat.START);
            }
        });
    }

    private void startLauncher() {
        launcher = new Launcher(this, mode, uuid, execPath);
        // HUD 的订阅不能放在这里：helperDriver 是 Launcher.launch() 在后台线程里才建的，
        // 此刻还是 null。改由 onHelperDriverReady 回调订阅（见 startHudUpdates）。
        binding.textInput.setCallback(new WestonInputConnection.Callback() {
            @Override
            public void onTextUpdate(@Nullable byte[] preedit, int cursorBegin,
                                     int cursorEnd, @Nullable byte[] commit) {
                if (launcher != null)
                    launcher.updateText(preedit, cursorBegin, cursorEnd, commit);
            }

            @Override
            public boolean onKeyEvent(@NonNull KeyEvent event) {
                return launcher != null && launcher.dispatchImeKeyEvent(event);
            }

            @Override
            public boolean onPreImeKeyEvent(@NonNull KeyEvent event) {
                // 输入法之前的那一级：字符键的按下会被输入法抢先吃掉（见 WestonInputConnection
                // #dispatchKeyEventPreIme），所以外接键盘的按键必须在这里截住转发给容器，否则
                // 容器只收得到抬起、游戏里按了没反应。容器没起来 / 抽屉开着 / 正在编辑 overlay
                // 时照放行，让输入法与界面按原样工作。
                return launcher != null && inputGoesToContainer()
                        && launcher.dispatchKeyEvent(event);
            }
        });
        getLaunchProgressDialog().setTitle(title);
        launcher.launch(new Launcher.Callback() {
            @Override
            public void onStageChanged(boolean finished, int resId) {
                if (finished) {
                    LifecycleUi.post(WineActivity.this,
                            () -> dismissLaunchProgressDialog());
                    return;
                }

                String stage = String.format("%s %s…", getString(R.string.configuring),
                        getString(resId));
                launchProgress = -1;
                LifecycleUi.post(WineActivity.this, () -> {
                    LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
                    if (dialog == null)
                        return;
                    dialog.setStage(stage);
                    // 阶段开始先显示循环动画，等有真实进度数据时再切回百分比
                    dialog.setIndeterminate();
                });
            }

            @Override
            public void onHelperDriverReady() {
                // 到这一步共享映射已经建好，可以挂 HUD 监听了。
                // 回调在启动线程上，订阅本身是线程安全的（驱动内部有锁）。
                startHudUpdates();
            }

            @Override
            public void onContainerStarted() {
                // wine 起来了，这时露出悬浮球才有意义：启动阶段就能点的话，用户一点就会把
                // wineboot 停住，前缀配置卡在那里再也出不来。
                LifecycleUi.post(WineActivity.this, () -> {
                    if (binding == null)
                        return;
                    containerStarted = true;
                    if (suspendMenuItem != null)
                        suspendMenuItem.setEnabled(true);
                    updateBallVisibility();
                    applySuspendState(WineSuspender.isSuspended());
                    /* 合成器这会儿才接得住剪贴板推送：进容器之前在安卓复制的内容
                     * 在 onResume 那一次推是空的（launcher 还没建），这里补一次。 */
                    onSystemClipboardChanged();
                });
            }

            @Override
            public void onClipboardText(@Nullable String text) {
                // 合成器线程上来的，剪贴板 API 要在主线程用
                LifecycleUi.post(WineActivity.this, () -> applyContainerClipboard(text));
            }

            @Override
            public void onTextInputState(@NonNull Weston.TextInputState state) {
                /* 这条来自合成器线程，而 showKeyboard/hideKeyboard 要动视图焦点与输入法，
                 * 必须在主线程。LifecycleUi 在页面销毁后会自动丢掉任务。 */
                LifecycleUi.post(WineActivity.this, () -> onTextInputStateChanged(state));
            }

            @Override
            public void onProgressChanged(long currentBytes, long totalBytes) {
                int progress = totalBytes <= 0 ? -1 : (int) Math.min(100,
                        Math.round(currentBytes * 100.0 / totalBytes));
                if (progress == launchProgress)
                    return;
                launchProgress = progress;
                LifecycleUi.post(WineActivity.this, () -> {
                    LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
                    if (dialog == null)
                        return;
                    if (progress < 0)
                        dialog.setIndeterminate();
                    else
                        dialog.setProgress(progress);
                });
            }

            @Override
            public void onLaunchFailed(@Nullable String reason) {
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> {
                    // 启动进度弹窗得先收掉：它只在下一个阶段开始时才会被更新，启动已经失败了，
                    // 屏幕上再没有下一个阶段——它就会永远停在最后那个阶段（「正在配置 音频…」）。
                    dismissLaunchProgressDialog();
                    showErrorDialog(reason == null ? getString(R.string.unknown_error) : reason);
                });
                Log.e(TAG, reason == null ? "" : reason);
            }

            @Override
            public void onWarning(@NonNull String message) {
                /* 不影响启动的问题（壁纸没画上、音频没起来）：一条土司就够。绝不能再像
                 * 以前那样弹「必须点确认、点完还退出」的对话框——容器本来能进，被这种
                 * 纯观感的问题挡在门外，用户连进去改设置的机会都没有。 */
                Log.w(TAG, message);
                LifecycleUi.post(WineActivity.this,
                        () -> UiUtils.showShortToast(WineActivity.this, message));
            }

            @Override
            public void onRunningFatal(@NonNull String reason) {
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> {
                    dismissLaunchProgressDialog();
                    showErrorDialog(reason);
                });
                Log.e(TAG, reason);
            }

            @Override
            public void onShellOutput(@NonNull String out) {
                // TODO: 实现日志后端
                Log.d(TAG, out);
            }

            @Override
            public void onShellExit(int exitCode) {
                Log.d(TAG, "Shell exit with: " + exitCode);
                if (launcher != null)
                    launcher.terminator();
                LifecycleUi.post(WineActivity.this, () -> finish());
            }

            @Override
            public void onOpenLinkRequest(@NonNull String target) {
                // 总设置里的「打开链接」选了「每次询问」：容器里点开的链接先问一句，
                // 别自己就跳出 App（这条在后台线程上回调，弹窗要切主线程）。
                LifecycleUi.post(WineActivity.this, () -> new MaterialAlertDialogBuilder(WineActivity.this)
                        .setTitle(R.string.open_link_request_title)
                        .setMessage(getString(R.string.open_link_request_message, target))
                        .setPositiveButton(R.string.open_link_open, (dialog, which) -> {
                            if (launcher != null)
                                launcher.openLink(target);
                        })
                        .setNegativeButton(R.string.open_link_ignore, null)
                        .show());
            }
        }, binding.surface, binding.overlay);
    }

    private void showLaunchProgressDialog() {
        LaunchProgressDialogFragment dialog = new LaunchProgressDialogFragment();
        dialog.show(getSupportFragmentManager(), LAUNCH_PROGRESS_DIALOG_TAG);
    }

    private void showErrorDialog(@NonNull String errorMsg) {
        WrappedDialogFragment fragment = new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.error)
                        .setMessage(errorMsg)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
                        .setCancelable(false)
                        .create()
        );
        // Dialog 上的 setCancelable(false) 管不住返回键：DialogFragment.prepareDialog() 会用**自己**
        // 的 mCancelable（默认 true）回头覆盖 Dialog 上那个值（fragment 1.6.2，DialogFragment.java:939）。
        // 只设 Dialog 的话，返回键会把弹窗取消掉——Activity 既没 finish 也没人接着走，
        // 屏幕上只剩一个卡在最后阶段的进度弹窗。
        fragment.setCancelable(false);
        fragment.show(getSupportFragmentManager(), null);
    }

    @NonNull
    private LaunchProgressDialogFragment getLaunchProgressDialog() {
        return (LaunchProgressDialogFragment) Objects.requireNonNull(getSupportFragmentManager().
                findFragmentByTag(LAUNCH_PROGRESS_DIALOG_TAG));
    }

    @Nullable
    private LaunchProgressDialogFragment findLaunchProgressDialog() {
        return (LaunchProgressDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(LAUNCH_PROGRESS_DIALOG_TAG);
    }

    private void dismissLaunchProgressDialog() {
        LaunchProgressDialogFragment dialog = findLaunchProgressDialog();
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }
}
