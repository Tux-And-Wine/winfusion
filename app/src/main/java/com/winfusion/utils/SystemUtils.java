package com.winfusion.utils;

import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.Locale;

/**
 * 和系统有关的工具类。
 */
public final class SystemUtils {

    private SystemUtils() {

    }

    /**
     * 获取系统的区域代号。
     * 例如 {@code "zh_cn"}
     *
     * @return 区域代号
     */
    @NonNull
    public static String getRegion() {
        return Locale.getDefault().toString().split("_#")[0];
    }

    /**
     * 查询设备 CPU 名称，依次尝试 {@code /proc/cpuinfo} 的 Hardware 字段、
     * {@link Build#SOC_MODEL}（API 31+）与 {@link Build#HARDWARE}，失败返回 null。
     *
     * <p>关于界面与安卓侧 HUD 共用这一份逻辑，改一处两边生效。</p>
     */
    @Nullable
    public static String queryCpuName() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Hardware")) {
                    int index = line.indexOf(':');
                    if (index >= 0) {
                        String value = line.substring(index + 1).trim();
                        if (!value.isEmpty())
                            return value;
                    }
                }
            }
        } catch (IOException ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String socManufacturer = Build.SOC_MANUFACTURER;
            String socModel = Build.SOC_MODEL;
            if (socModel != null && !socModel.isEmpty()) {
                return socManufacturer == null || socManufacturer.isEmpty()
                        ? socModel : socManufacturer + " " + socModel;
            }
        }
        if (!Build.HARDWARE.isEmpty())
            return Build.HARDWARE;
        return null;
    }
}
