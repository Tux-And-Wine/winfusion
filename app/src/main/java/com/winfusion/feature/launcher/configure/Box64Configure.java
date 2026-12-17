package com.winfusion.feature.launcher.configure;

import static com.winfusion.feature.launcher.Constants.BUILTIN_BOX64EC_VERSION;
import static com.winfusion.feature.launcher.Constants.BUILTIN_BOX64_VERSION;
import static com.winfusion.feature.launcher.Constants.BUILTIN_WOWBOX64_VERSION;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.R;
import com.winfusion.core.box64.Box64Preset;
import com.winfusion.core.box64.Box64PresetManager;
import com.winfusion.core.box64.Box64RcManager;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.fs.CacheDirectory;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.feature.launcher.LauncherException;
import com.winfusion.feature.launcher.Profile;
import com.winfusion.feature.manager.ContentManager;
import com.winfusion.feature.setting.key.SettingWrapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * box64 这一步：定位二进制并记进 profile。
 *
 * <p>
 * 环境变量（{@code BOX64_LD_LIBRARY_PATH}、{@code BOX64_PREFER_EMULATED} 与预设里的那些）
 * 不在这里写 —— 由 {@link com.winfusion.feature.launcher.LaunchPlan} 一处算。
 * </p>
 *
 * <p>
 * 这里只额外管一件事：box64 的 DynaCache 目录按 box64 版本作废。DynaCache 里存的是翻译好的
 * 机器码，换版本后旧文件不是"过期"而是"错的那套代码"——box64 自己也会校验并删掉无效的，
 * 但那是在它已经尝试加载之后；版本一变就先清掉，省掉这一轮。wowbox64 是 box64 编成的 dll，
 * 同一批 {@code BOX64_*} 变量、同一个目录，所以跟着它自己的版本走。
 * </p>
 */
public class Box64Configure extends Configure {

    private static final String TAG = "Box64Configure";

    @Override
    public void configure(@NonNull Profile profile, @NonNull Context context) throws LauncherException {
        // arm64ec 的 wine 是 aarch64 原生二进制，不经 box64
        SettingWrapper wrapper = profile.getSettingWrapper();

        if (profile.isArm64EC()) {
            // 64 位选 box64ec、32 位选 wowbox64 时才是 box64 的代码在跑。
            // 两层共用同一个缓存目录，所以指纹要把两层一起算进去 —— 分开调用会
            // 每轮互相覆盖对方的指纹，等于每次启动都清一次缓存。
            // 预设只有一份（BOX64_* 只能注入一套），两条分支用到的是同一个值
            String preset = presetItems(context, wrapper.getContainerBox64Preset());
            String rc = rcFingerprint(context, wrapper.getContainerBox64RunControlFile());
            List<String> parts = new ArrayList<>();
            if (wrapper.isContainerBox64EcSelected())
                parts.add("box64ec:" + box64EcVersion(profile) + '|' + preset + rc);
            if (wrapper.isContainerWowBox64Selected())
                parts.add("wowbox64:" + wowBox64Version(profile) + '|' + preset + rc);
            if (!parts.isEmpty())
                syncDynarecCache(profile, String.join(";", parts));
            return;
        }

        String box64Version = resolveBox64Version(profile);
        setupBox64BinaryPath(profile, box64Version);
        syncDynarecCache(profile, "box64:" + box64Version
                + '|' + presetItems(context, wrapper.getContainerBox64Preset())
                + rcFingerprint(context, wrapper.getContainerBox64RunControlFile()));
    }

    @Override
    public int stageResId() {
        return R.string.box64;
    }

    @NonNull
    private static String resolveBox64Version(@NonNull Profile profile) {
        String version = profile.getSettingWrapper().getContainerBox64Version();
        return version.isEmpty() ? BUILTIN_BOX64_VERSION : version;
    }

    @NonNull
    private static String box64EcVersion(@NonNull Profile profile) {
        String version = profile.getSettingWrapper().getContainerBox64EcVersion();
        return version.isEmpty() ? BUILTIN_BOX64EC_VERSION : version;
    }

    @NonNull
    private static String wowBox64Version(@NonNull Profile profile) {
        String version = profile.getSettingWrapper().getContainerWowBox64Version();
        return version.isEmpty() ? BUILTIN_WOWBOX64_VERSION : version;
    }

    private void setupBox64BinaryPath(@NonNull Profile profile, @NonNull String box64Version)
            throws LauncherException {
        Path box64BinaryPath = BuiltinManager.getBox64Dir().resolve("box64");
        Path wfpDir = ContentManager.getInstance().getWfpDirIfExtracted(
                box64Version, WfpType.Box64);
        if (wfpDir != null)
            box64BinaryPath = wfpDir.resolve("box64");
        if (!Files.isRegularFile(box64BinaryPath))
            throw new LauncherException("Box64 binary is not found: " + box64Version);

        profile.setBox64BinaryPath(box64BinaryPath);
    }

    /**
     * 预设里那些 {@code BOX64_DYNAREC_*} 是 DynaCache 的另一个输入：{@code BIGBLOCK}、
     * {@code SAFEFLAGS}、{@code X87DOUBLE} 这类直接决定翻译出来的指令是什么，换一档设置，
     * 旧缓存里那段机器码就是按另一套规则生成的。所以指纹里必须带上预设内容，不能只看版本号。
     *
     * <p>
     * 拿不到预设时退化成只用名字：这种情况下宁可多清一次，也不要让两套设置共用一份缓存。
     * </p>
     */
    @NonNull
    private static String presetItems(@NonNull Context context, @NonNull String presetName) {
        Box64Preset preset = Box64PresetManager.findPreset(context, presetName);
        if (preset == null)
            return "preset:" + presetName;

        List<String> pairs = new ArrayList<>();
        for (EnvItem item : preset.getEnvItems())
            pairs.add(item.getKey() + '=' + item.getValue());
        // 预设里参数的顺序不该影响指纹，排一下再拼
        Collections.sort(pairs);
        return "preset:" + presetName + '{' + String.join(",", pairs) + '}';
    }

    /**
     * 所选 box64rc 的指纹片段。
     *
     * <p>rcfile 的优先级高于环境变量，段里写的 {@code BOX64_DYNAREC_*} 会覆盖预设注入的
     * 同名项，所以它和预设内容一样是 DynaCache 的输入。选择内置或没有配置时不追加片段，
     * 保持与旧版本相同的指纹，避免升级后首次启动白白清一次缓存。</p>
     *
     * @param rcName 容器设置里选中的文件名
     * @return 以 {@code |rc:} 开头的指纹片段；内置选项返回空串
     */
    @NonNull
    private static String rcFingerprint(@NonNull Context context, @NonNull String rcName) {
        if (rcName.isEmpty() || Box64RcManager.isReservedName(rcName))
            return "";
        Box64RcManager.Entry entry = Box64RcManager.find(context, rcName);
        if (entry == null)
            return "|rc:missing:" + rcName;
        return "|rc:" + rcName + '{' + entry.content() + '}';
    }

    /**
     * 按指纹同步 DynaCache 目录。
     *
     * <p>
     * 失败只记日志：缓存清不掉顶多是接着用旧机器码，或者浪费一次翻译，不该因此让容器起不来。
     * </p>
     */
    private static void syncDynarecCache(@NonNull Profile profile, @NonNull String fingerprint) {
        try {
            CacheDirectory.sync(profile.getContainer().getCacheDir(),
                    CacheDirectory.BOX64, fingerprint);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to sync box64 dynarec cache.", e);
        }
    }
}
