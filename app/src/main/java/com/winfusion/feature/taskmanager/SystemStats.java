package com.winfusion.feature.taskmanager;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 任务管理器顶部的系统状态采样：CPU 占用、内存、电池、SoC 温度。
 *
 * <p>四项都不需要 root，也不用声明权限，但取法各不相同：
 * <ul>
 *   <li>CPU 占用：{@code /proc/stat} 第一行的累计 tick。它是开机以来的累计值，
 *       必须两次采样求差才有意义，所以第一次 {@link #sample} 只建立基线、返回 -1；
 *   </li>
 *   <li>内存：{@link ActivityManager.MemoryInfo}，标准 API，取的是整机 RAM；</li>
 *   <li>电池电量与温度：{@code ACTION_BATTERY_CHANGED} 的 sticky intent，传 null
 *       receiver 只读当前值，不需要注册广播、也不需要权限；</li>
 *   <li>SoC 温度：{@code /sys/class/thermal/thermal_zone*}{@code /temp}。这一项能不能
 *       读到取决于 ROM 的 SELinux 策略 —— 多数零售机把 thermal 节点只开给 root /
 *       system_server，读不到就返回 {@link Float#NaN}，界面不显示这一项，不报错。</li>
 * </ul>
 *
 * <p>本类不加锁：字段都是 volatile 的单个数值，且每秒才变一次。主线程读到的必然是
 * 某一次采样留下的值，最多是几毫秒前的旧值，不值得为它上 seqlock。
 */
public final class SystemStats {

    private static final String PROC_STAT = "/proc/stat";
    private static final String THERMAL_DIR = "/sys/class/thermal";
    private static final String THERMAL_PREFIX = "thermal_zone";
    /** /proc/stat 第一行里参与统计的列数上限（user nice system idle iowait irq softirq steal）。 */
    private static final int CPU_STAT_FIELDS = 8;

    /** CPU 总占用百分比；-1 表示还没有两次采样，算不出来。 */
    public volatile int cpuPercent = -1;
    /** 整机内存总量（字节）；0 表示取不到。 */
    public volatile long memTotal;
    /** 当前可用内存（字节）。 */
    public volatile long memAvail;
    /** 电池电量百分比；-1 表示取不到。 */
    public volatile int batteryPercent = -1;
    /** 电池温度（摄氏度）；{@link Float#NaN} 表示取不到。 */
    public volatile float batteryTempC = Float.NaN;
    public volatile boolean charging;
    /** SoC 温度（摄氏度）；{@link Float#NaN} 表示这台机器不允许普通应用读。 */
    public volatile float socTempC = Float.NaN;

    private long lastTotalTicks;
    private long lastIdleTicks;

    /**
     * 采一次。调用方负责放到后台线程。
     *
     * @param context 建议传 application context：采样线程可能比界面活得久一点
     */
    public void sample(@NonNull Context context) {
        int cpu = sampleCpu();
        // 首次只有基线、没有占用率，这时不能拿 -1 盖掉上一次的有效值。
        if (cpu >= 0)
            cpuPercent = cpu;
        sampleMemory(context);
        sampleBattery(context);
        socTempC = readSocTemp();
    }

    /* ---- CPU ---- */

    private int sampleCpu() {
        String line = readFirstLine(new File(PROC_STAT));
        if (line == null || !line.startsWith("cpu "))
            return -1;

        String[] parts = line.trim().split("\\s+");
        if (parts.length < 5)
            return -1;

        long total = 0;
        for (int i = 1; i < parts.length && i <= CPU_STAT_FIELDS; i++) {
            total += parseLong(parts[i]);
        }
        // idle 是第 4 列（parts[0] 是 "cpu"），iowait 是第 5 列。等 I/O 的时间不算忙。
        long idle = parseLong(parts[4]);
        if (parts.length > 5)
            idle += parseLong(parts[5]);

        int percent = -1;
        if (lastTotalTicks > 0 && total > lastTotalTicks) {
            long deltaTotal = total - lastTotalTicks;
            long deltaIdle = Math.max(0, idle - lastIdleTicks);
            // 采样间隔跨过了一次计数器重置之类的情况，deltaIdle 可能大于 deltaTotal。
            if (deltaIdle > deltaTotal)
                deltaIdle = deltaTotal;
            percent = (int) Math.round((deltaTotal - deltaIdle) * 100.0 / deltaTotal);
            if (percent < 0)
                percent = 0;
            if (percent > 100)
                percent = 100;
        }

        lastTotalTicks = total;
        lastIdleTicks = idle;
        return percent;
    }

    /* ---- 内存 ---- */

    private void sampleMemory(@NonNull Context context) {
        ActivityManager manager =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null)
            return;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        if (info.totalMem > 0) {
            memTotal = info.totalMem;
            memAvail = info.availMem;
        }
    }

    /* ---- 电池 ---- */

    private void sampleBattery(@NonNull Context context) {
        // 传 null receiver 只取 sticky intent 的当前值：不注册广播、没有权限要求。
        // targetSdk 28 不需要 API 33 那套 RECEIVER_NOT_EXPORTED flag。
        Intent intent;
        try {
            intent = context.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (RuntimeException e) {
            return;
        }
        if (intent == null)
            return;

        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level >= 0 && scale > 0)
            batteryPercent = Math.min(100, Math.round(level * 100f / scale));

        // EXTRA_TEMPERATURE 的单位是 0.1 摄氏度，缺省值是 Integer.MIN_VALUE。
        int tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        if (tenths != Integer.MIN_VALUE)
            batteryTempC = tenths / 10f;

        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
    }

    /* ---- SoC 温度 ---- */

    /**
     * 在 thermal zone 里找 SoC 温度。
     *
     * <p>优先取 type 里带 {@code cpu} 的 zone（那是 CPU 自己的 sensor）；一个都没有时
     * 才退回 {@code soc} / {@code tsens} / {@code ap} 这些。同一类里取最热的那个 ——
     * 降频由最热的 sensor 决定，取平均只会看着很凉。
     *
     * @return 摄氏度；读不到任何可用 sensor 时返回 {@link Float#NaN}
     */
    private static float readSocTemp() {
        File dir = new File(THERMAL_DIR);
        String[] names = dir.list();
        if (names == null)
            return Float.NaN;

        float cpuBest = Float.NaN;
        float socBest = Float.NaN;
        for (String name : names) {
            if (!name.startsWith(THERMAL_PREFIX))
                continue;
            File zone = new File(dir, name);
            String type = readFirstLine(new File(zone, "type"));
            if (type == null)
                continue;
            type = type.trim().toLowerCase(Locale.ROOT);
            if (type.isEmpty())
                continue;

            float celsius = parseCelsius(readFirstLine(new File(zone, "temp")));
            if (Float.isNaN(celsius))
                continue;

            if (type.contains("cpu")) {
                if (Float.isNaN(cpuBest) || celsius > cpuBest)
                    cpuBest = celsius;
            } else if (isSocZoneType(type)) {
                if (Float.isNaN(socBest) || celsius > socBest)
                    socBest = celsius;
            }
        }
        return Float.isNaN(cpuBest) ? socBest : cpuBest;
    }

    /**
     * 非 CPU 专名、但通常也报 SoC 温度的 zone 名。
     *
     * <p>各家的命名毫无统一：高通 {@code tsens_tz_sensor*}、联发科 {@code mtktscpu}
     * （含 cpu，走第一级）、三星 {@code soc_thermal}、平板/容器上的 {@code acpitz}。
     * 裸 {@code ap} 不放进来 —— 它会误撞 {@code map}、{@code gap} 这类字。
     */
    private static boolean isSocZoneType(@NonNull String type) {
        return type.contains("soc")
                || type.contains("tsens")
                || type.contains("acpitz")
                || type.contains("ap_thermal")
                || type.contains("ap-thermal");
    }

    /**
     * 解析 thermal 的 temp 文件。
     *
     * <p>单位不统一：多数驱动给摄氏度（45000 这种是少数），有的给毫摄氏度，所以大于
     * 1000 的值按毫摄氏度处理。顺手挡掉 -273、0 之类的无效值 —— 那些 zone 读得到但没有
     * 意义，混进"最热值"里会算出离谱的数字。
     */
    private static float parseCelsius(@Nullable String raw) {
        if (raw == null)
            return Float.NaN;
        double value;
        try {
            value = Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
        if (Math.abs(value) > 1000)
            value /= 1000.0;
        if (value < -40 || value > 150)
            return Float.NaN;
        return (float) value;
    }

    /* ---- 基础 IO ---- */

    @Nullable
    private static String readFirstLine(@NonNull File file) {
        // sysfs / procfs 里的"文件"读不出来是常态（不存在、无权限、节点读了返回 EINVAL），
        // 这里一律当"没有这个值"，不向上抛。
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            return reader.readLine();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static long parseLong(@NonNull String text) {
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
