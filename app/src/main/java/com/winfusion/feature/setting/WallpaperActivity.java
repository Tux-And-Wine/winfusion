package com.winfusion.feature.setting;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.winfusion.R;
import com.winfusion.core.wallpaper.WineThemeManager;
import com.winfusion.databinding.ActivityWallpaperBinding;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 桌面壁纸与配色设置界面。
 * <p>
 * 允许为容器选择浅色、无主题浅色或无主题深色主题、图片或纯色背景，并选择自定义壁纸图片。
 * 壁纸参数以 {@code THEME,BackgroundType,#RRGGBB,stamp} 字符串保存在容器设置中，
 * 容器启动时由 {@link com.winfusion.feature.launcher.configure.WineConfigure}
 * 生成 BMP 并写入注册表。
 * </p>
 */
public class WallpaperActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private static final int[] PRESET_COLORS = {
            0xFF448AFF, 0xFF154294, 0xFF0B3D8F, 0xFF006783,
            0xFF585E71, 0xFF2E7D32, 0xFFD32F2F, 0xFFFF8F00,
            0xFF607D8B, 0xFF000000, 0xFFFFFFFF
    };

    /**
     * 导入时保留的最长边。
     * <p>
     * 要跟 {@link WineThemeManager} 的出图上限对齐（4K）：壁纸是按桌面分辨率出图的，
     * 存下来的图比桌面还小，就只能由我们硬放大，那就白存了。原先取 1920，而采样率只能
     * 按 1/2、1/4 这样整档缩，4000 宽的照片会被直接砍到 1000 —— 在 4K 桌面上要放大近
     * 4 倍，比内置那张 1080p 壁纸还糊。
     * </p>
     * <p>
     * 代价是存下来的 PNG 会大一些（4K 十几 MB），但就一个文件，且只在导入时写一次。
     * </p>
     */
    private static final int MAX_DECODE_SIZE = 3840;

    private ActivityWallpaperBinding binding;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;

    private WineThemeManager.Theme theme = WineThemeManager.Theme.LIGHT;
    private WineThemeManager.BackgroundType backgroundType = WineThemeManager.BackgroundType.IMAGE;
    private int backgroundColor = Color.parseColor("#448AFF");
    private long wallpaperStamp = 0;

    private final ActivityResultLauncher<String> imagePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            this::onImagePicked
    );

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityWallpaperBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        if (!setupConfig())
            return;

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                saveAndFinish();
            }
        });

        setupToolbar();
        setupViews();
        refreshUi();
    }

    private boolean setupConfig() {
        Bundle extras = getIntent().getExtras();
        if (extras == null)
            return false;
        String modeName = extras.getString(EXTRA_MODE);
        if (modeName == null)
            return false;
        LaunchMode mode = LaunchMode.valueOf(modeName);
        String uuid = extras.getString(EXTRA_UUID);
        if (uuid == null)
            return false;
        if (mode == LaunchMode.Container) {
            container = ContainerManager.getInstance().getContainerByUUID(uuid);
            if (container == null)
                return false;
            settingWrapper = new SettingWrapper(container.getConfig());
        } else if (mode == LaunchMode.Shortcut) {
            shortcut = ShortcutManager.getInstance().getShortcutByUUID(uuid);
            if (shortcut == null)
                return false;
            settingWrapper = new SettingWrapper(shortcut.getConfig());
        } else {
            return false;
        }
        return true;
    }

    private void setupToolbar() {
        binding.layoutAppbar.textTitle.setText(R.string.wallpaper);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v -> saveAndFinish());
    }

    private void setupViews() {
        WineThemeManager.ThemeInfo info =
                new WineThemeManager.ThemeInfo(settingWrapper.getContainerWallpaper());
        theme = info.theme;
        backgroundType = info.backgroundType;
        backgroundColor = info.backgroundColor;
        wallpaperStamp = info.stamp;

        binding.groupTheme.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.btn_theme_light_classic)
                theme = WineThemeManager.Theme.LIGHT_CLASSIC;
            else if (checkedId == R.id.btn_theme_dark)
                theme = WineThemeManager.Theme.DARK;
            else if (checkedId == R.id.btn_theme_light)
                theme = WineThemeManager.Theme.LIGHT;
        });
        binding.groupTheme.check(themeButtonId(theme));

        binding.groupBackground.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked)
                return;
            backgroundType = checkedId == R.id.btn_background_color
                    ? WineThemeManager.BackgroundType.COLOR
                    : WineThemeManager.BackgroundType.IMAGE;
            refreshUi();
        });
        binding.groupBackground.check(backgroundType == WineThemeManager.BackgroundType.COLOR
                ? R.id.btn_background_color : R.id.btn_background_image);

        binding.btnChooseImage.setOnClickListener(v -> imagePickerLauncher.launch("image/*"));
        binding.btnRestoreDefault.setOnClickListener(v -> {
            File userWallpaper = WineThemeManager.getUserWallpaperFile(this);
            if (userWallpaper.isFile() && !userWallpaper.delete())
                UiUtils.showShortToast(this, R.string.wallpaper_image_pick_failed);
            wallpaperStamp = 0;
            refreshUi();
        });

        buildColorSwatches();
    }

    /**
     * 把主题映射到对应的切换按钮。
     *
     * @param theme 主题
     * @return 按钮 id
     */
    @IdRes
    private static int themeButtonId(@NonNull WineThemeManager.Theme theme) {
        switch (theme) {
            case LIGHT_CLASSIC:
                return R.id.btn_theme_light_classic;
            case DARK:
                return R.id.btn_theme_dark;
            case LIGHT:
            default:
                return R.id.btn_theme_light;
        }
    }

    private void buildColorSwatches() {
        binding.listColorSwatches.removeAllViews();
        int size = UiUtils.dpToPx(this, 40);
        int margin = UiUtils.dpToPx(this, 4);

        for (int color : PRESET_COLORS) {
            FrameLayout swatchContainer = new FrameLayout(this);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.setMarginEnd(margin);
            swatchContainer.setLayoutParams(params);

            View swatch = new View(this);
            FrameLayout.LayoutParams swatchParams =
                    new FrameLayout.LayoutParams(size, size, Gravity.CENTER);
            swatch.setLayoutParams(swatchParams);
            swatch.setBackground(createSwatchDrawable(color, color == backgroundColor));
            swatch.setTag(color);
            swatch.setOnClickListener(v -> {
                backgroundColor = color;
                binding.editColor.setText(String.format("#%06X", 0xFFFFFF & color));
                updateSwatchSelection();
            });
            swatchContainer.addView(swatch);
            binding.listColorSwatches.addView(swatchContainer);
        }

        binding.editColor.setText(String.format("#%06X", 0xFFFFFF & backgroundColor));
        binding.editColor.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus)
                applyColorFromInput();
        });
        binding.editColor.setOnEditorActionListener((v, actionId, event) -> {
            applyColorFromInput();
            return false;
        });
    }

    private void applyColorFromInput() {
        String text = binding.editColor.getText() == null
                ? "" : binding.editColor.getText().toString().trim();
        if (TextUtils.isEmpty(text))
            return;
        if (!text.startsWith("#"))
            text = "#" + text;
        try {
            int color = Color.parseColor(text);
            if (color == backgroundColor)
                return;
            backgroundColor = color;
            binding.editColor.setText(String.format("#%06X", 0xFFFFFF & color));
            updateSwatchSelection();
        } catch (IllegalArgumentException ignored) {
        }
    }

    private void updateSwatchSelection() {
        for (int i = 0; i < binding.listColorSwatches.getChildCount(); i++) {
            ViewGroup child = (ViewGroup) binding.listColorSwatches.getChildAt(i);
            if (child.getChildCount() == 0)
                continue;
            View swatch = child.getChildAt(0);
            Object tag = swatch.getTag();
            if (tag instanceof Integer color)
                swatch.setBackground(createSwatchDrawable(color, color == backgroundColor));
        }
    }

    @NonNull
    private GradientDrawable createSwatchDrawable(int color, boolean selected) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        if (selected)
            drawable.setStroke(UiUtils.dpToPx(this, 3), contrastColor(color));
        else
            drawable.setStroke(UiUtils.dpToPx(this, 1), 0x33000000);
        return drawable;
    }

    private static int contrastColor(int color) {
        double luminance = 0.2126 * Color.red(color)
                + 0.7152 * Color.green(color)
                + 0.0722 * Color.blue(color);
        return luminance > 160 ? 0xFF000000 : 0xFFFFFFFF;
    }

    private void onImagePicked(@Nullable Uri uri) {
        if (uri == null)
            return;
        Bitmap bitmap = decodeBitmap(uri);
        if (bitmap == null) {
            UiUtils.showShortToast(this, R.string.wallpaper_image_pick_failed);
            return;
        }

        File userWallpaper = WineThemeManager.getUserWallpaperFile(this);
        try {
            savePng(bitmap, userWallpaper);
            wallpaperStamp = userWallpaper.lastModified();
            if (backgroundType != WineThemeManager.BackgroundType.IMAGE) {
                backgroundType = WineThemeManager.BackgroundType.IMAGE;
                binding.groupBackground.check(R.id.btn_background_image);
            }
        } catch (IOException e) {
            UiUtils.showShortToast(this, R.string.wallpaper_image_pick_failed);
        } finally {
            bitmap.recycle();
        }
        refreshUi();
    }

    @Nullable
    private Bitmap decodeBitmap(@NonNull Uri uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
                return null;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight);
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, options);
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static int calculateInSampleSize(int width, int height) {
        int inSampleSize = 1;
        while (width / inSampleSize > MAX_DECODE_SIZE || height / inSampleSize > MAX_DECODE_SIZE)
            inSampleSize *= 2;
        return inSampleSize;
    }

    private static void savePng(@NonNull Bitmap bitmap, @NonNull File output) throws IOException {
        try (OutputStream out = new FileOutputStream(output)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private void refreshUi() {
        boolean imageMode = backgroundType == WineThemeManager.BackgroundType.IMAGE;
        binding.groupImage.setVisibility(imageMode ? View.VISIBLE : View.GONE);
        binding.groupColor.setVisibility(imageMode ? View.GONE : View.VISIBLE);

        if (!imageMode)
            return;

        File userWallpaper = WineThemeManager.getUserWallpaperFile(this);
        if (wallpaperStamp > 0 && userWallpaper.isFile()) {
            binding.imagePreview.setImageBitmap(BitmapFactory.decodeFile(userWallpaper.getPath()));
            binding.textDefaultHint.setVisibility(View.GONE);
            binding.btnRestoreDefault.setVisibility(View.VISIBLE);
        } else {
            binding.imagePreview.setImageBitmap(loadDefaultPreview());
            binding.textDefaultHint.setVisibility(View.VISIBLE);
            binding.btnRestoreDefault.setVisibility(View.GONE);
        }
    }

    @Nullable
    private Bitmap loadDefaultPreview() {
        try (InputStream in = getResources().openRawResource(R.drawable.wallpaper)) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            return null;
        }
    }

    private void saveAndFinish() {
        if (binding == null) {
            finish();
            return;
        }
        if (settingWrapper != null) {
            WineThemeManager.ThemeInfo info = new WineThemeManager.ThemeInfo(
                    theme, backgroundType, backgroundColor, wallpaperStamp);
            settingWrapper.setContainerWallpaper(info.serialize());
            if (container != null)
                container.saveConfig();
            else if (shortcut != null)
                shortcut.saveConfig();
        }
        finish();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshUi();
    }
}
