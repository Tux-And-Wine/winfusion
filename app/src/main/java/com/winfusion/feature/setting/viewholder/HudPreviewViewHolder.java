package com.winfusion.feature.setting.viewholder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.databinding.ListItemSettingsHudPreviewBinding;
import com.winfusion.feature.setting.model.HudPreviewModel;

/**
 * 安卓 HUD 设置页里的预览块：壁纸桌面背景 + 一个缩小的 HUD 预览。
 *
 * <p>缩放由 {@code AndroidHudView#setPreviewScale} 在 HUD 内部完成（布局尺寸与
 * 绘制同步缩小），本类只负责把当前设置灌进 HUD 并加载壁纸，不做任何缩放逻辑。</p>
 */
public class HudPreviewViewHolder
        extends BaseViewHolder<HudPreviewModel, ListItemSettingsHudPreviewBinding> {

    /** 预览里 HUD 的缩放比例：预览窗比真实屏幕窄，等比缩小更像「缩小的桌面」。 */
    private static final float HUD_PREVIEW_SCALE = 0.6f;

    /** 上一次渲染用的完整配置签名（items+style+alpha+10 色）；变了才重画。 */
    @Nullable
    private String lastSignature;

    public HudPreviewViewHolder(@NonNull ListItemSettingsHudPreviewBinding binding,
                                @NonNull ViewHolderCallback viewHolderCallback) {
        super(binding, viewHolderCallback);
    }

    @Override
    public void bind(@NonNull HudPreviewModel model) {
        String items = model.getItems();
        String style = model.getStyle();

        // 配置变了（或首绑）才重画：对话框保存后 notifyItemRangeChanged 会 rebind
        // 全部可见项，预览在这里读到的是最新配置，立刻反映到预览图上。
        String signature = items + "|" + style + "|" + model.getBgAlpha()
                + "|" + colorSignature(model);
        if (signature.equals(lastSignature))
            return;
        lastSignature = signature;

        binding.viewHudPreview.setPreviewScale(HUD_PREVIEW_SCALE);
        binding.viewHudPreview.setVisibleItems(items);
        binding.viewHudPreview.setStyle(style);
        binding.viewHudPreview.setBgAlpha(model.getBgAlpha());
        binding.viewHudPreview.setRowLabelColors(buildColorMap(model, true));
        binding.viewHudPreview.setRowValueColors(buildColorMap(model, false));
        binding.viewHudPreview.showPreview();

        // 壁纸底图：当前生效的壁纸（用户选的或内置默认），模拟真实桌面背景。
        android.graphics.Bitmap wallpaper =
                com.winfusion.core.wallpaper.WineThemeManager
                        .decodeWallpaperForPreview(binding.getRoot().getContext());
        if (wallpaper != null)
            binding.imageWallpaper.setImageBitmap(wallpaper);
    }

    /** 10 个颜色的签名，用于判断预览是否需要重画。 */
    @NonNull
    private static String colorSignature(@NonNull HudPreviewModel model) {
        StringBuilder sb = new StringBuilder();
        for (String name : new String[]{"cpu", "gpu", "ram", "battery", "temp", "fps", "api", "time"}) {
            sb.append(model.getLabelColor(name)).append(',');
            sb.append(model.getValueColor(name)).append(';');
        }
        return sb.toString();
    }

    /** 从模型读 5 行颜色，组一张行名 → 颜色的表。 */
    @NonNull
    private static java.util.Map<String, Integer> buildColorMap(@NonNull HudPreviewModel model,
                                                                 boolean label) {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        for (String name : new String[]{"cpu", "gpu", "ram", "battery", "temp", "fps", "api", "time"}) {
            String hex = label ? model.getLabelColor(name) : model.getValueColor(name);
            if (hex.isEmpty())
                continue;
            String text = hex.startsWith("#") ? hex : "#" + hex;
            try {
                map.put(name, android.graphics.Color.parseColor(text));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return map;
    }
}
