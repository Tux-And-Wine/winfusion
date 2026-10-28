package com.winfusion.core.gpu;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 显卡伪装可选的型号，数据取自 wine 的 wined3d 显卡表。
 * <p>
 * 表在 {@code dlls/wined3d/directx.c} 的 {@code gpu_description_table[]}，其中每条记录同时
 * 提供 PCI 厂商号、设备号、设备描述与显存大小。之所以要照抄这张表，是因为 wined3d 的
 * 用户覆盖只做一次查表（{@code wined3d_get_user_override_gpu_description}）：它拿
 * {@code VideoPciVendorID} / {@code VideoPciDeviceID} 去表里找，找到就用整条记录替换掉真实
 * 显卡的描述、厂商号、设备号与显存，找不到就报一句 "Invalid GPU override" 并退回真实显卡。
 * 所以配置里的 vid/did 必须是这张表里真实存在的一对，随便编一组数字是无效的。
 * </p>
 * <p>
 * 数据文件是 {@code assets/builtin/gpu_presets.json}，由 wine 源码生成（生成脚本不在仓库里，
 * 换 wine 版本后重新跑一遍即可），这里只负责读。
 * </p>
 */
public final class WfGpuPreset {

    private static final String TAG = "WfGpuPreset";

    /** 数据文件：{@code {"gpus": [{"code","name","vid","did","vram","vendor"}]}}。 */
    private static final String ASSET_NAME = "builtin/gpu_presets.json";

    private static final String GPUS = "gpus";
    private static final String CODE = "code";
    private static final String NAME = "name";
    private static final String VID = "vid";
    private static final String DID = "did";

    /**
     * 默认型号的 {@code code}，即 NVIDIA GeForce GTX 480（{@code 10de:06c0}）。
     * <p>
     * 这个值同时是设置项 {@code ContainerGraphicsGpuPreset} 的默认值，必须与数据文件里的
     * 一条记录对应；对不上时 {@link #from} 会退回第一条可用的记录。
     * </p>
     */
    public static final String DEFAULT_CODE = "10de:06c0";

    /** 数据文件读不出来时的兜底：与 {@link #DEFAULT_CODE} 同一条，保证伪装不会因为资源损坏而失效。 */
    private static final WfGpuPreset FALLBACK =
            new WfGpuPreset(DEFAULT_CODE, "NVIDIA GeForce GTX 480", 0x10de, 0x06c0);

    private static volatile List<WfGpuPreset> cached;

    private final String code;
    private final String name;
    private final int vid;
    private final int did;

    private WfGpuPreset(@NonNull String code, @NonNull String name, int vid, int did) {
        this.code = code;
        this.name = name;
        this.vid = vid;
        this.did = did;
    }

    /** 配置里存的稳定字符串，形如 {@code 10de:06c0}。 */
    @NonNull
    public String code() {
        return code;
    }

    /** 设备描述，就是 Windows 里「设备管理器」显示的那一行。 */
    @NonNull
    public String name() {
        return name;
    }

    /** PCI 厂商号，如 {@code 0x10de}。 */
    public int vid() {
        return vid;
    }

    /** PCI 设备号，如 {@code 0x06c0}。 */
    public int did() {
        return did;
    }

    /**
     * 全部可选型号，按「厂商分组、同厂商新的在前」排好序。
     * <p>
     * 只读一次：数据来自安装包内的资源，运行期间不会变。返回的列表不可修改。
     * </p>
     */
    @NonNull
    public static List<WfGpuPreset> all(@NonNull Context context) {
        List<WfGpuPreset> presets = cached;
        if (presets == null) {
            presets = load(context);
            cached = presets;
        }
        return presets;
    }

    /**
     * 按 {@code code} 取型号。
     * <p>
     * 认不出来时退回默认型号而不是抛异常：配置可能是被手改过、或者来自删掉过某个型号的旧
     * 版本，那种情况下按默认型号继续跑，比让整个容器起不来要好。
     * </p>
     */
    @NonNull
    public static WfGpuPreset from(@NonNull Context context, @Nullable String code) {
        List<WfGpuPreset> presets = all(context);
        if (code != null) {
            for (WfGpuPreset preset : presets) {
                if (preset.code.equals(code))
                    return preset;
            }
        }
        for (WfGpuPreset preset : presets) {
            if (preset.code.equals(DEFAULT_CODE))
                return preset;
        }
        return presets.isEmpty() ? FALLBACK : presets.get(0);
    }

    @NonNull
    private static List<WfGpuPreset> load(@NonNull Context context) {
        try (InputStream inputStream = context.getAssets().open(ASSET_NAME);
             InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray array = root.getAsJsonArray(GPUS);
            if (array == null)
                throw new IOException("No \"" + GPUS + "\" array in " + ASSET_NAME);

            List<WfGpuPreset> presets = new ArrayList<>(array.size());
            for (JsonElement element : array) {
                JsonObject object = element.getAsJsonObject();
                presets.add(new WfGpuPreset(
                        object.get(CODE).getAsString(),
                        object.get(NAME).getAsString(),
                        parseId(object.get(VID).getAsString()),
                        parseId(object.get(DID).getAsString())));
            }
            if (presets.isEmpty())
                throw new IOException("Empty gpu table in " + ASSET_NAME);
            return Collections.unmodifiableList(presets);
        } catch (IOException | RuntimeException e) {
            // RuntimeException 一并接住：Gson 在字段缺失或格式不对时抛的是它，
            // 显卡伪装挂掉不该让设置页打不开。
            Log.e(TAG, "Failed to load " + ASSET_NAME + ", using the built-in default.", e);
            return Collections.singletonList(FALLBACK);
        }
    }

    /** {@code "0x10de"} 这类文本转成整数；写的是十进制也认。 */
    private static int parseId(@NonNull String text) {
        String value = text.trim();
        return value.startsWith("0x") || value.startsWith("0X")
                ? Integer.parseInt(value.substring(2), 16)
                : Integer.parseInt(value);
    }
}
