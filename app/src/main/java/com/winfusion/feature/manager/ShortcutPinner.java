package com.winfusion.feature.manager;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

import com.winfusion.activity.WineActivity;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;

/**
 * 把容器里的快捷方式发送到 Android 桌面。
 *
 * <p>用系统的固定快捷方式（{@link ShortcutManagerCompat#requestPinShortcut}）：
 * 调用后由系统弹一个「添加到主屏幕」的确认框，用户确认才会真正落到桌面，
 * 应用没有权限静默添加，也不该有。
 * </p>
 *
 * <p>快捷方式的 id 固定为该 {@link Shortcut} 的 UUID：同一个快捷方式重复添加时，
 * 系统按 id 替换，不会在桌面上堆出一排同名图标。
 * </p>
 */
public final class ShortcutPinner {

    private static final String TAG = "ShortcutPinner";

    /**
     * 图标送给系统前先缩到这个尺寸以内。
     *
     * <p>图标是直接塞进 {@link ShortcutInfoCompat} 随 Binder 传出去的，不是文件引用 ——
     * 桌面进程没有权限读应用私有的文件，用 content URI 会拿不到权限，图标就显示不出来。
     * 缩到 192 既够清晰，也让这次传输不超过 Binder 事务上限。
     * </p>
     */
    private static final int ICON_MAX_SIZE = 192;

    private ShortcutPinner() {

    }

    /**
     * 请求把快捷方式固定到桌面。
     *
     * <p>系统不支持固定快捷方式（部分定制 ROM 会关掉）时返回 false，调用方负责提示。
     * </p>
     *
     * @param context  上下文
     * @param shortcut 要固定的快捷方式
     * @return 是否成功发起请求；false 表示设备不支持
     */
    public static boolean requestPinShortcut(@NonNull Context context, @NonNull Shortcut shortcut) {

        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context))
            return false;

        Context appContext = context.getApplicationContext();
        String label = resolveLabel(shortcut);
        IconCompat icon = buildIcon(shortcut);

        ShortcutInfoCompat.Builder builder = new ShortcutInfoCompat.Builder(appContext,
                shortcut.getUUID())
                .setShortLabel(label)
                .setLongLabel(label)
                .setIntent(buildLaunchIntent(appContext, shortcut));
        if (icon != null)
            builder.setIcon(icon);

        ShortcutManagerCompat.requestPinShortcut(appContext, builder.build(), null);
        return true;
    }

    /**
     * 判断当前设备是否支持固定快捷方式。
     *
     * @param context 上下文
     * @return 支持返回 true
     */
    public static boolean isSupported(@NonNull Context context) {
        return ShortcutManagerCompat.isRequestPinShortcutSupported(context);
    }

    /**
     * 快捷方式在桌面上的显示名。
     * 取不到名字时退回容器的名字，再取不到就用 UUID，避免桌面上出现无名图标。
     */
    @NonNull
    private static String resolveLabel(@NonNull Shortcut shortcut) {
        String name = new SettingWrapper(shortcut.getConfig()).getShortcutInfoName();
        if (name != null && !name.trim().isEmpty())
            return name.trim();
        String containerName = new SettingWrapper(
                shortcut.getContainer().getConfig()).getContainerInfoName();
        if (containerName != null && !containerName.trim().isEmpty())
            return containerName.trim();
        return shortcut.getUUID();
    }

    /**
     * 组装桌面图标。
     *
     * <p>图标优先用 {@link Shortcut} 自己的（用户在 App 里换过的、或者从 exe 提取出来的），
     * 取不到时返回 null，由系统套用应用图标 —— 比强行给一个空白图要好。
     * </p>
     *
     * @return 图标，取不到时为 null
     */
    @Nullable
    private static IconCompat buildIcon(@NonNull Shortcut shortcut) {
        Bitmap bitmap = shortcut.getIconLoader().getIcon();
        if (bitmap == null)
            return null;
        return IconCompat.createWithBitmap(scaleDown(bitmap));
    }

    /**
     * 超过 {@link #ICON_MAX_SIZE} 的图标等比缩到该尺寸以内。
     * 已经够小的直接返回原图。
     */
    @NonNull
    private static Bitmap scaleDown(@NonNull Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int max = Math.max(width, height);
        if (max <= ICON_MAX_SIZE)
            return bitmap;

        float scale = (float) ICON_MAX_SIZE / max;
        int targetWidth = Math.max(1, Math.round(width * scale));
        int targetHeight = Math.max(1, Math.round(height * scale));
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true);
    }

    /**
     * 桌面图标被点击时打开的意图：直接进 {@link WineActivity} 跑这个快捷方式。
     *
     * <p>与 App 内双击快捷方式的入口完全一致（同样的 mode / uuid），两条路走同一套启动链路。
     * 这里刻意不带 {@code FLAG_ACTIVITY_CLEAR_TASK}：容器里可能正有会话在跑，清任务栈会
     * 把那个会话一起清掉。桌面启动器自己会补 {@code FLAG_ACTIVITY_NEW_TASK}。
     * </p>
     */
    @NonNull
    private static Intent buildLaunchIntent(@NonNull Context context,
                                            @NonNull Shortcut shortcut) {
        Intent intent = new Intent(context, WineActivity.class);
        intent.setAction(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.putExtra("mode", LaunchMode.Shortcut.name());
        intent.putExtra("uuid", shortcut.getUUID());
        return intent;
    }

    /**
     * 已固定的快捷方式是否还在桌面上。
     *
     * <p>用来决定按钮语义：已固定时再点应当提示「已在桌面」，而不是重复弹确认框。
     * </p>
     *
     * @param context  上下文
     * @param shortcut 快捷方式
     * @return 已经固定在桌面返回 true
     */
    public static boolean isPinned(@NonNull Context context, @NonNull Shortcut shortcut) {
        try {
            for (ShortcutInfoCompat info : ShortcutManagerCompat.getShortcuts(context,
                    ShortcutManagerCompat.FLAG_MATCH_PINNED)) {
                if (shortcut.getUUID().equals(info.getId()))
                    return true;
            }
        } catch (RuntimeException e) {
            // 个别 ROM 的 ShortcutService 会对固定列表查询抛异常；查不到就当没固定，
            // 顶多让用户多点一次确认框，不该因此让整个按钮失效。
            Log.w(TAG, "Failed to query pinned shortcuts.", e);
        }
        return false;
    }
}
