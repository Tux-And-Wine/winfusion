package com.winfusion.core.time;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * 容器的虚拟时间（伪造 wine 看到的墙钟）。
 * <p>
 * 配置里存的是用户选的**目标时刻**（设备时区的 ISO-8601 本地日期时间），不是偏移量：
 * 每次启动按「目标时刻 - 当时的真实时刻」现算偏移写给 wine，所以容器每次起来都是从那一天
 * 开始走钟，而不是「比现在快 N 天」那种越用越偏的东西。
 * </p>
 * <p>
 * wine 侧读的是前缀 {@code system.reg} 里的 {@code HKLM\Software\Wine\Clock} 的
 * {@code RealtimeOffset}（REG_QWORD，秒），见 {@code wine-gura} 的 {@code patches/time}
 * 与 {@link com.winfusion.core.registry.WineRegistryConfigurator#applyClockOffset}。
 * </p>
 */
public final class VirtualClock {

    /** 配置里的存储格式，例如 {@code 2026-12-25T00:00}。 */
    private static final DateTimeFormatter STORED = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    /** 界面上的显示格式（不带秒：伪造精度到分钟够用，行也更短）。 */
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private VirtualClock() {
    }

    /**
     * 解析配置值。
     *
     * @param stored 存储的目标时刻，空串或写坏了的值都按「没设」处理
     * @return 目标时刻；未设置返回 null
     */
    @Nullable
    public static LocalDateTime parse(@Nullable String stored) {
        if (stored == null || stored.isEmpty())
            return null;
        try {
            return LocalDateTime.parse(stored, STORED);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * 把目标时刻写成配置值。
     *
     * @param when 目标时刻
     * @return 存储字符串
     */
    @NonNull
    public static String store(@NonNull LocalDateTime when) {
        return when.format(STORED);
    }

    /**
     * 目标时刻的界面显示文本。
     *
     * @param when 目标时刻
     * @return 形如 {@code 2026-12-25 00:00}
     */
    @NonNull
    public static String format(@NonNull LocalDateTime when) {
        return when.format(DISPLAY);
    }

    /**
     * 算这次启动该写给 wine 的偏移秒数。
     * <p>
     * 偏移是一次算定的常数，进程内不再变：wine 里凡是「相对区间转绝对到期、再取回差值」
     * 的地方（{@code get_absolute_timeout} / {@code update_timeout}）两端读同一个钟，
     * 恒定偏移会在差值里自己抵消，等待时长因此还是真实的。做成变速（乘系数）就会让
     * 这些差值骗过内核的 futex / poll，等待要么秒回要么永不返回。
     * </p>
     *
     * @param target 目标时刻（设备时区）
     * @param now    现在的 epoch 毫秒
     * @return 偏移秒数，可以是负数（回到过去）
     */
    public static long offsetSeconds(@NonNull LocalDateTime target, long now) {
        LocalDateTime real = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDateTime();
        return Duration.between(real, target).getSeconds();
    }
}
