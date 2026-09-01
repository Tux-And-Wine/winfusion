package com.winfusion.core.fex;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.fex.exception.FEXProfileBadFormatException;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * FEX 预设管理器。
 * <p>
 * 统一管理内置预设（assets）与用户自定义预设（{@code files/fex_presets.json}），
 * 并提供预设的导入导出能力。结构与 {@code Box64PresetManager} 保持一致。
 * </p>
 */
public final class FEXPresetManager {

    private static final String BUILTIN_PRESETS_ASSET = "builtin/fex_presets.json";
    private static final String CUSTOM_PRESETS_FILE = "fex_presets.json";

    private FEXPresetManager() {
    }

    /**
     * 获取内置预设列表。
     */
    @NonNull
    public static List<FEXPreset> getBuiltinPresets(@NonNull Context context)
            throws IOException, FEXProfileBadFormatException {
        List<FEXPreset> presets = FEXPresetParser.parseFromAssets(BUILTIN_PRESETS_ASSET, context);
        for (FEXPreset preset : presets)
            preset.setBuiltin(true);
        return presets;
    }

    /**
     * 获取用户自定义预设列表。
     *
     * @return 自定义预设列表，文件不存在或损坏时返回空列表
     */
    @NonNull
    public static List<FEXPreset> getCustomPresets(@NonNull Context context) {
        Path path = getCustomPresetsPath(context);
        if (!Files.isRegularFile(path))
            return new ArrayList<>();
        try {
            return FEXPresetParser.parse(path);
        } catch (IOException | FEXProfileBadFormatException e) {
            return new ArrayList<>();
        }
    }

    /**
     * 获取全部预设（内置 + 自定义）。
     */
    @NonNull
    public static List<FEXPreset> getAllPresets(@NonNull Context context)
            throws IOException, FEXProfileBadFormatException {
        List<FEXPreset> presets = new ArrayList<>(getBuiltinPresets(context));
        presets.addAll(getCustomPresets(context));
        return presets;
    }

    /**
     * 按名称查找预设。
     *
     * @param name 预设名称
     * @return 找到的预设，不存在返回 null
     */
    @Nullable
    public static FEXPreset findPreset(@NonNull Context context, @NonNull String name) {
        try {
            for (FEXPreset preset : getAllPresets(context)) {
                if (preset.getName().equals(name))
                    return preset;
            }
        } catch (IOException | FEXProfileBadFormatException ignored) {
        }
        return null;
    }

    /**
     * 获取预设对应的环境变量。
     *
     * @param name 预设名称
     * @return 预设对应的环境变量集合，预设不存在时返回空集合
     */
    @NonNull
    public static EnvVars getEnvVars(@NonNull Context context, @NonNull String name) {
        EnvVars envVars = new EnvVars();
        FEXPreset preset = findPreset(context, name);
        if (preset == null)
            return envVars;
        for (EnvItem item : preset.getEnvItems())
            envVars.put(item.getKey(), item.getValue());
        return envVars;
    }

    /**
     * 新增自定义预设。
     */
    public static void addCustomPreset(@NonNull Context context, @NonNull FEXPreset preset)
            throws IOException {
        List<FEXPreset> presets = getCustomPresets(context);
        presets.removeIf(p -> Objects.equals(p.getName(), preset.getName()));
        presets.add(preset);
        saveCustomPresets(context, presets);
    }

    /**
     * 检查预设名称是否已存在（内置或自定义）。
     */
    public static boolean isPresetNameExists(@NonNull Context context, @NonNull String name) {
        return findPreset(context, name) != null;
    }

    /**
     * 复制预设为指定名称的自定义副本。内置或自定义均可复制。
     *
     * @param name    要复制的预设名
     * @param newName 副本的新名称（调用方需确保不与现有预设冲突）
     * @return 复制出的自定义预设
     */
    @NonNull
    public static FEXPreset duplicatePreset(@NonNull Context context, @NonNull String name,
                                            @NonNull String newName)
            throws IOException, FEXProfileBadFormatException {
        FEXPreset origin = findPreset(context, name);
        if (origin == null)
            throw new FEXProfileBadFormatException("Preset not found: " + name);

        FEXPreset copy = new FEXPreset(origin);
        copy.setName(newName);
        copy.setBuiltin(false);
        addCustomPreset(context, copy);
        return copy;
    }

    /**
     * 将内置预设名映射为本地化名称（如 "performance" -> "性能"），未知名称原样返回。
     */
    @NonNull
    public static String getLocalizedPresetName(@NonNull Context context,
                                                @NonNull String presetName) {
        int resId = context.getResources().getIdentifier(presetName, "string",
                context.getPackageName());
        if (resId == 0)
            return presetName;
        return context.getString(resId);
    }

    /**
     * 更新自定义预设（按名称替换）。
     */
    public static void updatePreset(@NonNull Context context, @NonNull FEXPreset preset)
            throws IOException {
        addCustomPreset(context, preset);
    }

    /**
     * 删除自定义预设。
     */
    public static void removeCustomPreset(@NonNull Context context, @NonNull String name)
            throws IOException {
        List<FEXPreset> presets = getCustomPresets(context);
        presets.removeIf(p -> Objects.equals(p.getName(), name));
        saveCustomPresets(context, presets);
    }

    /**
     * 从 Uri 解析预设文件并返回第一个预设（不写入自定义列表）。
     *
     * @param uri 预设文件 Uri
     * @return 解析出的预设
     */
    @NonNull
    public static FEXPreset parsePresetFromUri(@NonNull Context context, @NonNull Uri uri)
            throws IOException, FEXProfileBadFormatException {
        List<FEXPreset> presets;
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
            if (inputStream == null)
                throw new IOException("Failed to open preset file.");
            presets = FEXPresetParser.parse(inputStream);
        }
        if (presets.isEmpty())
            throw new FEXProfileBadFormatException("Preset file contains no preset.");

        FEXPreset preset = presets.get(0);
        if (preset.getName().isEmpty())
            preset.setName("imported");
        return preset;
    }

    /**
     * 导出预设到下载目录 {@code Download/WinFusion/<名称>.json}。
     *
     * @return 导出文件的 Uri
     */
    @NonNull
    public static Uri exportPreset(@NonNull Context context, @NonNull FEXPreset preset)
            throws IOException {
        Path directory = FileUtils.getOrCreateWinFusionDir();
        String safeName = preset.getName().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        Path path = directory.resolve(safeName + ".json");
        FEXPresetParser.save(path, preset);
        return Uri.fromFile(path.toFile());
    }

    @NonNull
    private static Path getCustomPresetsPath(@NonNull Context context) {
        return Paths.get(context.getFilesDir().getAbsolutePath(), CUSTOM_PRESETS_FILE);
    }

    private static void saveCustomPresets(@NonNull Context context,
                                          @NonNull List<FEXPreset> presets) throws IOException {
        FEXPresetParser.save(getCustomPresetsPath(context), presets);
    }
}
