package com.winfusion.dialog;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogTaskManagerBinding;
import com.winfusion.databinding.ListItemProcessBinding;
import com.winfusion.feature.taskmanager.SystemStats;
import com.winfusion.feature.taskmanager.shm.WfHelperDriver;
import com.winfusion.feature.taskmanager.shm.WfHelperShm;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.ThemeUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 任务管理器页面。
 *
 * <p>数据与操作全部来自 {@link WfHelperDriver} —— 也就是容器里 {@code winfusionhelper.exe}
 * 经共享文件映射送出来的进程表，以及回传给它的命令。菜单项对齐 wine taskmgr 进程页的
 * 右键菜单：结束进程 / 结束进程树 / 设置优先级 / 设置 CPU 亲和性 / 置于前台，
 * 外加对话框正按钮的「新任务」。
 *
 * <p>点整行或行尾的「⋮」都会弹同一个菜单。
 */
public class TaskManagerDialogFragment extends DialogFragment {

    private static final String TAG = "TaskManagerDialog";

    private static final long REFRESH_MS = 1000L;

    /** 对话框上下各留的边距：列表预算 = 可见区域高度 − 这个值 × 2 − 列表以外的部分。 */
    private static final int DIALOG_VERTICAL_MARGIN_DP = 12;

    /**
     * 列表绝对最小高度（约一行半）。正常屏幕的预算远大于它，只有小到放不下的屏幕
     * 才会用到 —— 那时宁可列表只露一行，也不能把按钮栏顶出屏幕（那样连关都关不掉）。
     */
    private static final int LIST_MIN_DP = 96;

    /** 布局还没完成时最多重试几次，避免无限自我 post。 */
    private static final int LIST_HEIGHT_RETRIES = 5;

    /** 电池温度超过这个值就标红（℃）。到这个温度说明机身已经开始烫手。 */
    private static final float BATTERY_TEMP_WARN_C = 45f;
    /** SoC 温度超过这个值就标红（℃）。多数手机会在 80℃ 上下开始降频。 */
    private static final float SOC_TEMP_WARN_C = 80f;

    private static final int MENU_END = 1;
    private static final int MENU_END_TREE = 2;
    private static final int MENU_PRIORITY = 3;
    private static final int MENU_AFFINITY = 4;
    private static final int MENU_FRONT = 5;

    /** 与 wine taskmgr 的 Set Priority 子菜单同序（Realtime → Low）。 */
    private static final int[] PRIORITIES = {
            WfHelperShm.PRIO_REALTIME,
            WfHelperShm.PRIO_HIGH,
            WfHelperShm.PRIO_ABOVE_NORMAL,
            WfHelperShm.PRIO_NORMAL,
            WfHelperShm.PRIO_BELOW_NORMAL,
            WfHelperShm.PRIO_IDLE,
    };

    private static final int[] PRIORITY_LABELS = {
            R.string.priority_realtime,
            R.string.priority_high,
            R.string.priority_above_normal,
            R.string.priority_normal,
            R.string.priority_below_normal,
            R.string.priority_low,
    };

    private DialogTaskManagerBinding binding;
    private WfHelperDriver driver;
    private ProcessAdapter adapter;
    /**
     * 系统状态采样结果。采样在 {@link #statsExecutor} 的后台线程里跑，主线程只读这几个
     * volatile 字段 —— 读 {@code /proc/stat}、遍历 thermal zone 都是 IO，放在每秒一次的
     * 列表刷新里会直接把界面拖卡。
     */
    private volatile SystemStats stats;
    private ScheduledExecutorService statsExecutor;
    /** 标红用的 colorError，第一次渲染时从主题里取一次。 */
    private int errorColorValue;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = this::refreshFromDriver;
    private final WfHelperDriver.Listener listener = new WfHelperDriver.Listener() {
        @Override
        public void onProcessList(@NonNull List<WfHelperShm.Process> processes) {
            LifecycleUi.post(TaskManagerDialogFragment.this,
                    TaskManagerDialogFragment.this::refreshFromDriver);
        }

        @Override
        public void onCommandResult(int opcode, int pid, int result) {
            LifecycleUi.post(TaskManagerDialogFragment.this,
                    () -> showResult(opcode, result));
        }
    };

    public TaskManagerDialogFragment() {
    }

    public TaskManagerDialogFragment(@Nullable WfHelperDriver driver) {
        this.driver = driver;
    }

    public void setDriver(@Nullable WfHelperDriver driver) {
        if (this.driver != null)
            this.driver.removeListener(listener);
        this.driver = driver;
        if (this.driver != null &&
                getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) {
            this.driver.addListener(listener);
            refreshFromDriver();
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCancelable(true);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogTaskManagerBinding.inflate(getLayoutInflater());
        adapter = new ProcessAdapter(this::showProcessMenu);
        binding.listProcesses.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listProcesses.setAdapter(adapter);
        // 操作按钮在布局里（见 dialog_task_manager.xml 的说明）：MaterialAlertDialog 自带的
        // 按钮栏左右各留一大块 padding、按钮还有最小宽度，为两个词占掉五十多 dp。
        binding.textNewTask.setOnClickListener(v -> showNewTaskPrompt());
        binding.textCancel.setOnClickListener(v -> dismiss());
        showUnavailable();
        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
        // 宽度由 fitToScreen 定（屏宽上限 560dp）。高度不设窗口高度，让它保持
        // WRAP_CONTENT，改由 applyListHeight 把列表撑到「可见区域减掉其它部分」——
        // 自定义视图挂在 wrap_content 的容器里，靠 layout_weight 是分不到高度的。
        if (binding != null)
            binding.getRoot().post(() -> applyListHeight(0));
        startStatsSampling();
        if (driver != null)
            driver.addListener(listener);
        refreshFromDriver();
    }

    /**
     * 启动系统状态采样。
     *
     * <p>先同步采一次：内存、电池、温度都是即时值，第一帧就该有；只有 CPU 占用需要两次
     * 采样求差，1 秒后才会出现。同步这一次的代价是读几十个 sysfs 文件（约十几毫秒），
     * 发生在 {@code onStart} 还没画完的时候，感知不到。
     */
    private void startStatsSampling() {
        stopStatsSampling();
        if (getContext() == null)
            return;
        // 采样线程可能比界面多活一拍，只持有 application context。
        Context appContext = requireContext().getApplicationContext();
        SystemStats snapshot = new SystemStats();
        snapshot.sample(appContext);
        stats = snapshot;

        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "taskmanager-stats");
            thread.setDaemon(true);
            return thread;
        });
        statsExecutor = executor;
        // scheduleWithFixedDelay 的任务一旦抛异常就再也不会跑，所以这里必须自己兜住：
        // 某个 sysfs 节点偶发读失败不该让整条状态条永久停更。
        executor.scheduleWithFixedDelay(() -> {
            try {
                snapshot.sample(appContext);
            } catch (RuntimeException e) {
                Log.w(TAG, "system stats sampling failed", e);
            }
        }, REFRESH_MS, REFRESH_MS, TimeUnit.MILLISECONDS);
    }

    private void stopStatsSampling() {
        if (statsExecutor != null) {
            statsExecutor.shutdownNow();
            statsExecutor = null;
        }
        stats = null;
    }

    /**
     * 按屏幕可见区域算出列表容器该多高，让一屏能放下十来行进程。
     *
     * <p>为什么高度只能在代码里设：{@code setView()} 塞进去的自定义视图是挂在 AlertDialog
     * 的 customPanel / custom 两层 {@code wrap_content} 的 FrameLayout 里的（并不在
     * ScrollView 里），整条链只从窗口拿到 AT_MOST 规格。{@code LinearLayout} 在 AT_MOST
     * 下 {@code delta} 为 0，{@code 0dp + weight=1} 的子项分不到任何空间，量出来就是
     * 0 高 —— 列表一行都看不见。所以只能先量出「标题行、计数行、按钮栏」占了多少，再把
     * 剩下的全给列表。
     *
     * <p>原先布局里写 320dp、代码里再夹到 96~320dp；320dp 除以 56dp 的行高只够四行，
     * 而这个屏幕本来放得下十二行。
     *
     * @param tries 已经重试过的次数，布局还没完成时用来兜底
     */
    private void applyListHeight(int tries) {
        Dialog dialog = getDialog();
        if (binding == null || dialog == null || dialog.getWindow() == null)
            return;

        View root = binding.getRoot();
        View list = binding.containerList;
        View decor = dialog.getWindow().getDecorView();
        int rootHeight = root.getHeight();
        int containerHeight = list.getHeight();
        int decorHeight = decor.getHeight();
        // 首次 layout 之前这些都还是 0，算出来会是负数，等下一帧再试。
        if (rootHeight <= 0 || containerHeight <= 0 || decorHeight <= 0) {
            if (tries < LIST_HEIGHT_RETRIES)
                root.post(() -> applyListHeight(tries + 1));
            return;
        }

        Rect frame = new Rect();
        decor.getWindowVisibleDisplayFrame(frame);
        // 极少数情况下（窗口还没真正挂上）这里拿到 0，退回屏幕高度，
        // 否则预算会算成负值，列表直接塌掉。
        int available = frame.height() > 0
                ? frame.height()
                : getResources().getDisplayMetrics().heightPixels;

        // 列表以外的一切：上下 padding、标题行、计数行，再加上窗口里不属于本布局的
        // 按钮栏（decor 比根布局高的那部分就是它，不用猜 52dp 之类的常数）。
        int chrome = rootHeight - containerHeight;
        int windowExtra = Math.max(0, decorHeight - rootHeight);
        int budget = available - dp(DIALOG_VERTICAL_MARGIN_DP) * 2 - chrome - windowExtra;
        int height = Math.max(dp(LIST_MIN_DP), budget);

        // 已经量对就别反复设：这是每秒都会刷新的页面，无谓的重排会让列表闪。
        ViewGroup.LayoutParams params = list.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            list.setLayoutParams(params);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Activity 声明了 configChanges，屏幕尺寸变了（分屏、折叠屏展开、改显示分辨率）
        // 不会重建本对话框；不重算的话列表高度会停在按旧屏幕算出来的值上 —— 变大就留一片
        // 空白，变小就把按钮栏顶出屏幕。
        if (binding != null)
            binding.getRoot().post(() -> applyListHeight(0));
    }

    @Override
    public void onStop() {
        if (driver != null)
            driver.removeListener(listener);
        stopStatsSampling();
        handler.removeCallbacks(refreshRunnable);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        stopStatsSampling();
        handler.removeCallbacks(refreshRunnable);
        binding = null;
        adapter = null;
        super.onDestroy();
    }

    private void refreshFromDriver() {
        if (binding == null)
            return;
        if (driver == null || !driver.isConnected()) {
            showUnavailable();
        } else {
            updateList(driver.getProcesses());
        }
        // 系统状态和容器接没接上无关，两条分支都要刷。
        renderSystemStats();
        handler.removeCallbacks(refreshRunnable);
        handler.postDelayed(refreshRunnable, REFRESH_MS);
    }

    /**
     * 把后台采样到的系统状态拼成一行。
     *
     * <p>只显示取得到的项：CPU 占用要两次采样所以开头一秒没有、SoC 温度在多数零售机上
     * 被 SELinux 挡住。缺项直接跳过，不留占位符 —— 一条「--」比没有更让人困惑。
     */
    private void renderSystemStats() {
        if (binding == null)
            return;
        SystemStats snapshot = stats;
        if (snapshot == null)
            return;

        Context context = binding.getRoot().getContext();
        SpannableStringBuilder line = new SpannableStringBuilder();
        if (snapshot.cpuPercent >= 0) {
            appendStat(line, context.getString(R.string.task_manager_stat_cpu,
                    snapshot.cpuPercent), 0, true);
        }

        if (snapshot.memTotal > 0) {
            long used = Math.max(0, snapshot.memTotal - snapshot.memAvail);
            appendStat(line, context.getString(R.string.task_manager_stat_ram,
                    formatBytesShort(used), formatBytesShort(snapshot.memTotal)), 0, true);
        }

        boolean hasBattery = snapshot.batteryPercent >= 0;
        if (hasBattery) {
            appendStat(line, context.getString(snapshot.charging
                            ? R.string.task_manager_stat_charging
                            : R.string.task_manager_stat_battery,
                    snapshot.batteryPercent), 0, true);
        }
        if (!Float.isNaN(snapshot.batteryTempC)) {
            boolean hot = snapshot.batteryTempC >= BATTERY_TEMP_WARN_C;
            // 紧跟电量词条而不是用「·」隔开：两者是同一件事的两个数字。
            appendStat(line, context.getString(R.string.task_manager_stat_temp,
                            Math.round(snapshot.batteryTempC)),
                    hot ? errorColor(context) : 0, !hasBattery);
        }
        if (!Float.isNaN(snapshot.socTempC)) {
            boolean hot = snapshot.socTempC >= SOC_TEMP_WARN_C;
            appendStat(line, context.getString(R.string.task_manager_stat_soc,
                            Math.round(snapshot.socTempC)),
                    hot ? errorColor(context) : 0, true);
        }

        boolean show = line.length() > 0;
        if (show)
            binding.textSystem.setText(line);
        int wanted = show ? View.VISIBLE : View.GONE;
        if (binding.textSystem.getVisibility() != wanted) {
            binding.textSystem.setVisibility(wanted);
            // 状态条占的高度也算「列表以外的部分」，它出现或消失之后列表得让回/让出这一行。
            // post 两次：第一次 post 排在下一趟 layout 之前，那时新高度还没量出来；
            // 第二次才落在那趟 layout 之后。
            View root = binding.getRoot();
            root.post(() -> root.post(() -> applyListHeight(0)));
        }
    }

    /**
     * 追加一个状态词条。
     *
     * @param color    0 表示用布局里的默认色；非 0 时给这一段上色（温度超阈值标红）
     * @param separate true 用「·」与前一项隔开，false 只隔一个空格（同一件事的续接数字）
     */
    private static void appendStat(@NonNull SpannableStringBuilder out, @NonNull String text,
                                   int color, boolean separate) {
        if (out.length() > 0)
            out.append(separate ? " · " : " ");
        int start = out.length();
        out.append(text);
        if (color != 0) {
            out.setSpan(new ForegroundColorSpan(color), start, out.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /**
     * 标红用的颜色。
     *
     * @param context 用视图自己的 context，不要用 {@code requireContext()} —— 这个方法是
     *                每秒刷新时调的，万一有一拍落在 fragment 已 detach 之后，
     *                {@code requireContext()} 会抛 IllegalStateException
     */
    private int errorColor(@NonNull Context context) {
        if (errorColorValue == 0) {
            // colorError 由 appcompat 声明（material 的 R 里没有），主题里已有定义。
            errorColorValue = ThemeUtils.getColorFromAttr(context,
                    androidx.appcompat.R.attr.colorError);
        }
        return errorColorValue;
    }

    /** 状态条用的紧凑内存单位：{@code 4.1G}、{@code 512M}。 */
    private static String formatBytesShort(long bytes) {
        if (bytes < 1024)
            return bytes + "B";
        if (bytes < 1024L * 1024)
            return Math.round(bytes / 1024.0) + "K";
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1fM", bytes / 1048576.0);
        return String.format(Locale.US, "%.1fG", bytes / 1073741824.0);
    }

    /** 「没接上」和「接上了但一个进程都没有」是两回事，别混成一句话。 */
    private void showUnavailable() {
        if (binding == null || adapter == null)
            return;
        adapter.submitList(new ArrayList<>());
        binding.layoutEmpty.setVisibility(View.VISIBLE);
        binding.textEmpty.setText(R.string.task_manager_unavailable);
        binding.listProcesses.setVisibility(View.GONE);
        binding.textProcessCount.setText(getString(R.string.processes) + ": 0");
    }

    private void updateList(@NonNull List<WfHelperShm.Process> processes) {
        if (binding == null || adapter == null)
            return;
        List<WfHelperShm.Process> snapshot = new ArrayList<>(processes);
        adapter.submitList(snapshot);
        binding.textProcessCount.setText(getString(R.string.processes) + ": " + snapshot.size());
        boolean empty = snapshot.isEmpty();
        binding.layoutEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty)
            binding.textEmpty.setText(R.string.task_manager_empty);
        binding.listProcesses.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /* ---- 右键菜单 ---- */

    private void showProcessMenu(@NonNull View anchor, @NonNull WfHelperShm.Process process) {
        Context context = getContext();
        if (context == null || driver == null)
            return;

        PopupMenu popup = new PopupMenu(context, anchor);
        Menu menu = popup.getMenu();
        menu.add(Menu.NONE, MENU_END, 0, R.string.end_process);
        menu.add(Menu.NONE, MENU_END_TREE, 1, R.string.end_process_tree);
        menu.add(Menu.NONE, MENU_PRIORITY, 2, R.string.set_priority);
        menu.add(Menu.NONE, MENU_AFFINITY, 3, R.string.set_affinity);
        menu.add(Menu.NONE, MENU_FRONT, 4, R.string.bring_to_front);

        popup.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_END) {
                confirmEndProcess(process, false);
                return true;
            }
            if (id == MENU_END_TREE) {
                confirmEndProcess(process, true);
                return true;
            }
            if (id == MENU_FRONT) {
                driver.bringToFront(process.pid);
                return true;
            }
            if (id == MENU_PRIORITY) {
                showPriorityDialog(process);
                return true;
            }
            if (id == MENU_AFFINITY) {
                showAffinityDialog(process);
                return true;
            }
            return false;
        });
        popup.show();
    }

    /**
     * 优先级面板：单选，和亲和性面板同款。
     *
     * <p>原先这里是 {@link PopupMenu} 的二级子菜单（{@code menu.addSubMenu}）。子菜单不是主
     * 弹出菜单的一部分，而是叠在它上面的另一个 panel 窗口，在本对话框（也是一个独立窗口）里
     * 展开时会被对话框自己压住 —— 点了「设置优先级」看不到选项。改成独立对话框就没有这一层，
     * 顺带还能把当前档写清楚：子菜单只能靠 checked 状态，单选面板可以。
     */
    private void showPriorityDialog(@NonNull WfHelperShm.Process process) {
        Context context = getContext();
        if (context == null || driver == null)
            return;

        String[] labels = new String[PRIORITY_LABELS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = context.getString(PRIORITY_LABELS[i]);

        // GetPriorityClass 可能带回组合值，一档都不等时就传 -1 让它别选任何一项 ——
        // 传 0 会谎报成 Realtime 已被选中。
        int checked = -1;
        for (int i = 0; i < PRIORITIES.length; i++) {
            if (PRIORITIES[i] == process.priority) {
                checked = i;
                break;
            }
        }

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.set_priority)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    if (driver != null)
                        driver.setPriority(process.pid, PRIORITIES[which]);
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmEndProcess(@NonNull WfHelperShm.Process process, boolean tree) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(tree ? R.string.end_process_tree : R.string.end_process)
                .setMessage(getString(tree ? R.string.end_process_tree_confirm
                        : R.string.end_process_confirm)
                        + "\n" + process.name + " (" + process.pid + ")")
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (driver == null)
                        return;
                    if (tree)
                        driver.endProcessTree(process.pid);
                    else
                        driver.endProcess(process.pid);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * 亲和性面板：按「系统可用处理器掩码」铺勾选框，勾上的是这个进程当前能跑在哪些核上。
     *
     * <p>系统掩码为 0（个别进程取不到）时退化成用进程自己的掩码铺，至少还能改。
     */
    private void showAffinityDialog(@NonNull WfHelperShm.Process process) {
        Context context = getContext();
        if (context == null || driver == null)
            return;

        int systemMask = process.systemAffinity != 0 ? process.systemAffinity : process.affinity;
        if (systemMask == 0) {
            Toast.makeText(context, R.string.set_affinity_none, Toast.LENGTH_SHORT).show();
            return;
        }

        int[] cpus = new int[Integer.bitCount(systemMask)];
        final boolean[] checked = new boolean[cpus.length];
        int index = 0;
        for (int bit = 0; bit < 32 && index < cpus.length; bit++) {
            if ((systemMask & (1 << bit)) == 0)
                continue;
            cpus[index] = bit;
            checked[index] = (process.affinity & (1 << bit)) != 0;
            index++;
        }

        String[] labels = new String[cpus.length];
        for (int i = 0; i < cpus.length; i++)
            labels[i] = "CPU " + cpus[i];

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.set_affinity)
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> {
                    checked[which] = isChecked;
                })
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    int mask = 0;
                    for (int i = 0; i < cpus.length; i++) {
                        if (checked[i])
                            mask |= (1 << cpus[i]);
                    }
                    if (mask == 0) {
                        // 空掩码会被 SetProcessAffinityMask 拒绝，也会让进程无处可跑：
                        // 与其发一条必然失败的命令，不如当场告诉用户。
                        Toast.makeText(context, R.string.set_affinity_empty, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    driver.setAffinity(process.pid, mask);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showNewTaskPrompt() {
        if (driver == null) {
            Context context = getContext();
            if (context != null)
                Toast.makeText(context, R.string.task_manager_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(R.string.new_task_hint);
        input.setText("taskmgr.exe");
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.new_task)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String command = input.getText() == null ? "" : input.getText().toString().trim();
                    if (command.isEmpty() || driver == null)
                        return;
                    // 整串交给容器侧的 ShellExecuteW：它自己会分词，别在宿主侧按空格硬拆
                    // （路径里带空格、带引号的情况都会被拆坏）。
                    driver.newTask(command);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showResult(int opcode, int result) {
        Context context = getContext();
        if (context == null)
            return;
        @StringRes int message;
        if (result == WfHelperShm.RESULT_OK)
            message = R.string.task_manager_result_ok;
        else if (result == WfHelperShm.RESULT_NOT_FOUND)
            message = R.string.task_manager_result_not_found;
        else if (result == WfHelperShm.RESULT_BAD_ARGS)
            message = R.string.task_manager_result_bad_args;
        else if (result == WfHelperShm.RESULT_UNSUPPORTED)
            message = R.string.task_manager_result_unsupported;
        else if (result == WfHelperShm.RESULT_TIMEOUT)
            message = R.string.task_manager_result_timeout;
        else
            message = R.string.task_manager_result_failed;
        // 新任务起没起来只有容器知道，这条回执对它是唯一反馈；其余操作同理。
        Log.d(TAG, "helper command result " + result + " for opcode " + opcode);
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private static String formatMemory(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    private static int priorityLabel(int priority) {
        for (int i = 0; i < PRIORITIES.length; i++) {
            if (PRIORITIES[i] == priority)
                return PRIORITY_LABELS[i];
        }
        return R.string.priority_normal;
    }

    private static class ProcessAdapter
            extends ListAdapter<WfHelperShm.Process, ProcessAdapter.Holder> {

        interface ProcessMenuCallback {
            void onMenu(@NonNull View anchor, @NonNull WfHelperShm.Process process);
        }

        private final ProcessMenuCallback menuCallback;

        ProcessAdapter(@NonNull ProcessMenuCallback menuCallback) {
            super(new DiffCallback());
            this.menuCallback = menuCallback;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemProcessBinding itemBinding = ListItemProcessBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            WfHelperShm.Process info = Objects.requireNonNull(getItem(position));
            Context context = holder.itemView.getContext();

            String name = info.name;
            if (info.isWow64())
                name = name + " *32";
            holder.binding.textName.setText(name);
            holder.binding.textDetails.setText(buildDetails(context, info));
            // 「未响应」是名字行右侧的独立标签，不塞进详情行：详情行是 maxLines=1，
            // 塞进去会被 ellipsize 截掉，而且行高要从 56dp 涨到 76dp 上下。
            holder.binding.textStatus.setVisibility(
                    info.isNotResponding() ? View.VISIBLE : View.GONE);

            // 整行和行尾的「⋮」是同一个菜单：前者好点，后者看得见入口。
            View.OnClickListener openMenu = v -> menuCallback.onMenu(v, info);
            holder.itemView.setOnClickListener(openMenu);
            holder.binding.buttonMenu.setOnClickListener(openMenu);
        }

        /**
         * 详情行：PID · 内存 · 线程数 · 优先级。挤成一行是为了行高恒定 —— 列表每秒刷新，
         * 一旦某行换成两行，滚动时高度会跳。
         */
        private String buildDetails(@NonNull Context context,
                                    @NonNull WfHelperShm.Process info) {
            return context.getString(R.string.pid) + " " + info.pid
                    + " · " + formatMemory(info.memory)
                    + " · " + info.threads + " " + context.getString(R.string.threads)
                    + " · " + context.getString(priorityLabel(info.priority));
        }

        static class Holder extends RecyclerView.ViewHolder {
            final ListItemProcessBinding binding;

            Holder(@NonNull ListItemProcessBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }

        private static class DiffCallback extends DiffUtil.ItemCallback<WfHelperShm.Process> {
            @Override
            public boolean areItemsTheSame(@NonNull WfHelperShm.Process oldItem,
                                           @NonNull WfHelperShm.Process newItem) {
                return oldItem.pid == newItem.pid;
            }

            @Override
            public boolean areContentsTheSame(@NonNull WfHelperShm.Process oldItem,
                                              @NonNull WfHelperShm.Process newItem) {
                return oldItem.pid == newItem.pid
                        && oldItem.memory == newItem.memory
                        && oldItem.affinity == newItem.affinity
                        && oldItem.priority == newItem.priority
                        && oldItem.threads == newItem.threads
                        && oldItem.cpuTime == newItem.cpuTime
                        && oldItem.flags == newItem.flags
                        && Objects.equals(oldItem.name, newItem.name);
            }
        }
    }
}
