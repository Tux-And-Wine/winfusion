package com.winfusion.feature.hud;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.taskmanager.shm.WfHelperShm;

import java.util.Locale;

/**
 * 安卓侧 HUD：在容器画面上方叠一层帧率、图形 API 与 GPU 型号。
 *
 * <p>与 MangoHud 自己的 HUD 是两件事：那个由 MangoHud 画在游戏窗口里，这个画在安卓
 * 这一层，两者各自开关、互不影响。这里只负责「拿到什么就画什么」，数据从
 * {@link WfHelperShm.Hud} 来。
 * </p>
 *
 * <p>布局照 MangoHud 的观感：一个半透明圆角卡片，四行等大的文字 —— 第一行帧率
 * （数字 + FPS 单位），第二行图形 API，第三行 GPU 型号，第四行整机内存（已用/总量）。
 * 内存照搬任务管理器的取法与格式（{@link ActivityManager.MemoryInfo}，标准 API，
 * 不需要 root 与权限）；所有文字同一字号，位置固定在容器画面左上角，与游戏窗口的
 * 坐标天然对齐（这个 View 就盖在 Weston 画面上面）。</p>
 *
 * <p>显示时机由调用方决定：{@link #update} 收到数据就画，{@link #clear} 收起。
 * 本类不做超时判断 —— 那是驱动那边按 tick 新鲜度判的。</p>
 */
public class AndroidHudView extends View {

    /** 卡片与画面边缘的距离，跟 MangoHud 的默认 margin 一致。 */
    private static final float MARGIN_DP = 10f;
    /** 卡片内边距。 */
    private static final float PADDING_DP = 8f;
    /** 全部文字统一字号：FPS 数字、FPS 单位、图形 API、GPU 型号同等大小。 */
    private static final float TEXT_DP = 12f;
    /** 行与行的垂直间距。 */
    private static final float LINE_GAP_DP = 3f;
    /** 卡片圆角，与 MangoHud 的半透明面板观感一致。 */
    private static final float CORNER_DP = 4f;

    private final Paint fpsPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GradientDrawable card;

    private final float margin;
    private final float padding;
    private final float lineGap;
    private final float textSize;
    private final float lineHeight;

    @Nullable
    private String fpsText;
    @Nullable
    private String apiText;
    @Nullable
    private String gpuText;
    @Nullable
    private String ramText;

    public AndroidHudView(Context context) {
        this(context, null);
    }

    public AndroidHudView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AndroidHudView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        float density = getResources().getDisplayMetrics().density;
        margin = MARGIN_DP * density;
        padding = PADDING_DP * density;
        lineGap = LINE_GAP_DP * density;
        textSize = TEXT_DP * density;

        // 半透明深色圆角卡，照 MangoHud 的 background_alpha 观感。
        card = new GradientDrawable();
        card.setCornerRadius(CORNER_DP * density);
        card.setColor(0x80000000);

        // 所有文字同一字号：只有颜色和粗细区分，不靠大小分主次。
        fpsPaint.setColor(Color.WHITE);
        fpsPaint.setTextSize(textSize);
        fpsPaint.setTypeface(Typeface.DEFAULT_BOLD);

        unitPaint.setColor(0xFFD0D0D0);
        unitPaint.setTextSize(textSize);

        smallPaint.setColor(0xFFE0E0E0);
        smallPaint.setTextSize(textSize);

        Paint.FontMetrics fm = fpsPaint.getFontMetrics();
        lineHeight = fm.descent - fm.ascent;
    }

    /**
     * 收到一份新采样就更新显示。
     *
     * @param hud 驱动读出来的采样，调用方保证 {@code valid}
     */
    public void update(@NonNull WfHelperShm.Hud hud) {
        fpsText = String.format(Locale.ROOT, "%.0f", hud.fps);
        apiText = WfHelperShm.engineName(hud.engine);
        gpuText = hud.gpuName.isEmpty() ? null : hud.gpuName;
        ramText = sampleRamText();
        if (getVisibility() != VISIBLE)
            setVisibility(VISIBLE);
        invalidate();
    }

    /**
     * 采一次整机内存并格式化成「已用/总量」。
     *
     * <p>照搬任务管理器 {@code SystemStats.sampleMemory()} 的取法（标准 API，无权限），
     * 格式同 {@code TaskManagerDialogFragment.formatBytesShort}。采样频率跟着 HUD 数据
     * 走（每秒一次），一次 binder 调用开销可忽略，直接在主线程做。</p>
     *
     * @return 如 {@code "2.4G/6.0G"}；取不到时返回 {@code null}（不显示这一行）
     */
    @Nullable
    private String sampleRamText() {
        ActivityManager manager =
                (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null)
            return null;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        if (info.totalMem <= 0)
            return null;
        long used = Math.max(0, info.totalMem - info.availMem);
        int percent = (int) Math.round(used * 100.0 / info.totalMem);
        return formatBytesShort(used) + "/" + formatBytesShort(info.totalMem)
                + " (" + percent + "%)";
    }

    /** 照搬任务管理器里的短格式：B / K / 一位小数 M / 一位小数 G。 */
    @NonNull
    private static String formatBytesShort(long bytes) {
        if (bytes < 1024)
            return bytes + "B";
        if (bytes < 1024L * 1024)
            return Math.round(bytes / 1024.0) + "K";
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1fM", bytes / 1048576.0);
        return String.format(Locale.US, "%.1fG", bytes / 1073741824.0);
    }

    /**
     * 收起 HUD。写方停写（游戏退出、切走）时调。
     */
    public void clear() {
        fpsText = null;
        apiText = null;
        gpuText = null;
        ramText = null;
        if (getVisibility() != GONE)
            setVisibility(GONE);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);

        if (fpsText == null || apiText == null)
            return;

        float density = getResources().getDisplayMetrics().density;

        // 行内容宽度：FPS 行 = 数字 + 间距 + FPS 单位；其余行各自量。
        float unitGap = 2f * density;
        float fpsRowWidth = fpsPaint.measureText(fpsText) + unitGap + unitPaint.measureText("FPS");
        float apiRowWidth = smallPaint.measureText(apiText);
        float gpuRowWidth = gpuText != null ? smallPaint.measureText(gpuText) : 0f;
        float ramRowWidth = ramText != null ? smallPaint.measureText(ramText) : 0f;

        float contentWidth = Math.max(Math.max(fpsRowWidth, apiRowWidth),
                Math.max(gpuRowWidth, ramRowWidth));

        // 行数：FPS + API + GPU（有则）+ RAM（有则）。所有行等高。
        int rows = 2 + (gpuText != null ? 1 : 0) + (ramText != null ? 1 : 0);
        float cardHeight = rows * lineHeight + (rows - 1) * lineGap + padding * 2;

        // 卡片与文字共用一个原点（margin, margin）：卡片在 margin 处起笔，
        // 文字在 margin + padding 处起笔，右侧和底部都留够 padding，不会溢出。
        float left = margin;
        float top = margin;
        card.setBounds((int) left, (int) top,
                (int) Math.ceil(left + contentWidth + padding * 2),
                (int) Math.ceil(top + cardHeight));
        card.draw(canvas);

        Paint.FontMetrics fm = fpsPaint.getFontMetrics();
        float x = left + padding;

        // 第 1 行：FPS 数字（白色粗体）+ 单位（同字号灰色），基线相同。
        float baseline = top + padding - fm.ascent;
        canvas.drawText(fpsText, x, baseline, fpsPaint);
        canvas.drawText("FPS", x + fpsPaint.measureText(fpsText) + unitGap, baseline, unitPaint);

        // 第 2 行：图形 API。
        baseline += lineHeight + lineGap;
        canvas.drawText(apiText, x, baseline, smallPaint);

        // 第 3 行：GPU 型号。
        if (gpuText != null) {
            baseline += lineHeight + lineGap;
            canvas.drawText(gpuText, x, baseline, smallPaint);
        }

        // 第 4 行：整机内存。
        if (ramText != null) {
            baseline += lineHeight + lineGap;
            canvas.drawText(ramText, x, baseline, smallPaint);
        }
    }
}
