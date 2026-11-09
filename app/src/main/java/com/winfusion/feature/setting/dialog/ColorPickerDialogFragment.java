package com.winfusion.feature.setting.dialog;

import android.app.Dialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.winfusion.R;
import com.winfusion.utils.UiUtils;

import java.util.Locale;

/**
 * 颜色选择对话框：一排预设色卡 + #RRGGBB 输入框，确认后回调新颜色。
 *
 * <p>不依赖任何设置模型：谁打开它谁负责把回调里的颜色写进自己的配置。HUD 的颜色
 * 设置项都走这一个对话框。</p>
 */
public class ColorPickerDialogFragment extends BaseDialogFragment {

    /** 预设色卡，与壁纸页同一套观感。 */
    private static final int[] PRESET_COLORS = {
            0xFFFFFFFF, 0xFF000000, 0xFFB0B0B0, 0xFFE0E0E0,
            0xFFD0D0D0, 0xFF808080, 0xFFFF4444, 0xFF44FF44,
            0xFF4488FF, 0xFFFFFF44, 0xFFFF44FF, 0xFF44FFFF,
    };

    private final int initialColor;
    private final ColorListener listener;
    private TextInputEditText editColor;
    private LinearLayout listSwatches;
    private int selectedColor;

    public interface ColorListener {
        void onColorPicked(int color);
    }

    public ColorPickerDialogFragment(int initialColor, @NonNull ColorListener listener,
                                     @Nullable Runnable onDismissCallback) {
        super(onDismissCallback);
        this.initialColor = initialColor;
        this.listener = listener;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        selectedColor = initialColor;

        LinearLayout root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = UiUtils.dpToPx(requireContext(), 24);
        root.setPadding(pad, pad, pad, pad);

        // 预设色卡行：包一层 HorizontalScrollView，色卡超出屏幕宽度时可左右滑动。
        android.widget.HorizontalScrollView scrollSwatches =
                new android.widget.HorizontalScrollView(requireContext());
        scrollSwatches.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        scrollSwatches.setLayoutParams(scrollParams);

        listSwatches = new LinearLayout(requireContext());
        listSwatches.setOrientation(LinearLayout.HORIZONTAL);
        buildSwatches();
        scrollSwatches.addView(listSwatches);
        root.addView(scrollSwatches);

        // #RRGGBB 输入
        TextInputLayout inputLayout = new TextInputLayout(requireContext());
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = UiUtils.dpToPx(requireContext(), 16);
        inputLayout.setLayoutParams(inputParams);
        inputLayout.setHint("#RRGGBB");

        editColor = new TextInputEditText(requireContext());
        editColor.setText(String.format(Locale.US, "#%06X", 0xFFFFFF & selectedColor));
        editColor.setOnEditorActionListener((v, actionId, event) -> {
            applyInputColor();
            return true;
        });
        inputLayout.addView(editColor);
        root.addView(inputLayout);

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.android_hud_color_picker_title)
                .setView(root)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    applyInputColor();
                    listener.onColorPicked(selectedColor);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    private void buildSwatches() {
        int size = UiUtils.dpToPx(requireContext(), 40);
        int margin = UiUtils.dpToPx(requireContext(), 6);
        listSwatches.removeAllViews();
        for (int color : PRESET_COLORS) {
            View swatch = new View(requireContext());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.setMarginEnd(margin);
            swatch.setLayoutParams(params);
            swatch.setBackground(makeSwatch(color, color == selectedColor));
            swatch.setTag(color);
            swatch.setOnClickListener(v -> {
                selectedColor = color;
                editColor.setText(String.format(Locale.US, "#%06X", 0xFFFFFF & selectedColor));
                updateSelection();
            });
            listSwatches.addView(swatch);
        }
    }

    @NonNull
    private android.graphics.drawable.Drawable makeSwatch(int color, boolean selected) {
        android.graphics.drawable.GradientDrawable drawable = new android.graphics.drawable.GradientDrawable();
        drawable.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        drawable.setColor(color);
        drawable.setStroke(UiUtils.dpToPx(requireContext(), selected ? 3 : 1),
                selected ? 0xFF000000 : 0x33000000);
        return drawable;
    }

    private void updateSelection() {
        listSwatches.removeAllViews();
        buildSwatches();
    }

    private void applyInputColor() {
        String text = editColor.getText() == null ? "" : editColor.getText().toString().trim();
        if (android.text.TextUtils.isEmpty(text))
            return;
        if (!text.startsWith("#"))
            text = "#" + text;
        try {
            int color = Color.parseColor(text);
            selectedColor = color;
            editColor.setText(String.format(Locale.US, "#%06X", 0xFFFFFF & selectedColor));
            updateSelection();
        } catch (IllegalArgumentException ignored) {
        }
    }
}
