package com.winfusion.feature.hud;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.taskmanager.SystemStats;
import com.winfusion.feature.taskmanager.shm.WfHelperShm;
import com.winfusion.utils.SystemUtils;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 安卓侧 HUD：在容器画面上方叠一层半透明卡片，从上到下依次显示
 * CPU 型号、GPU 型号、整机内存、帧率、图形 API，每行都是「标签: 值」。
 *
 * <p>与 MangoHud 自己的 HUD 是两件事：那个由 MangoHud 画在游戏窗口里，这个画在安卓
 * 这一层，两者各自开关、互不影响。帧率与图形 API 来自容器里的采集节点（经共享映射），
 * GPU 型号随采样一起送过来，CPU 型号与内存是宿主自己的属性、纯 Java 现采。</p>
 *
 * <p>所有文字同一字号：标签灰色、值白色，不靠大小分主次。位置固定在容器画面左上角，
 * 与游戏窗口的坐标天然对齐（这个 View 就盖在 Weston 画面上面）。</p>
 *
 * <p>显示时机由调用方决定：{@link #update} 收到数据就画，{@link #clear} 收起。
 * 本类不做超时判断 —— 那是驱动那边按 tick 新鲜度判的。</p>
 */
public class AndroidHudView extends View {

    /** 卡片与画面边缘的距离，跟 MangoHud 的默认 margin 一致。 */
    private static final float MARGIN_DP = 10f;
    /** 卡片内边距。 */
    private static final float PADDING_DP = 8f;
    /** 全部文字统一字号。 */
    private static final float TEXT_DP = 12f;
    /** 行与行的垂直间距。 */
    private static final float LINE_GAP_DP = 3f;
    /** 卡片圆角，与 MangoHud 的半透明面板观感一致。 */
    private static final float CORNER_DP = 4f;

    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GradientDrawable card;

    private final float margin;
    private final float padding;
    private final float lineGap;
    private final float lineHeight;

    /** 一行显示内容。label 只画名字（画的时候补冒号），value 画实际值。
     *  name 是小写行名（cpu/gpu/ram/fps/api），用于查这一行的颜色配置。 */
    private static final class Row {
        final String label;
        final String value;
        final String name;

        Row(String label, String value, String name) {
            this.label = label;
            this.value = value;
            this.name = name;
        }
    }

    private final List<Row> rows = new ArrayList<>();

    /** 显示哪些项（null = 全部显示）。值对应 SettingKeys 里的小写名字：cpu/gpu/ram/fps/api。 */
    @Nullable
    private java.util.Set<String> visibleItems;

    /** 显示顺序：配置里逗号分隔的先后（保序）。null = 用默认顺序。 */
    @Nullable
    private List<String> visibleItemOrder;

    /** 默认显示顺序（配置缺失时的兜底，与 Provider 的候选数组一致）。 */
    private static final String[] DEFAULT_ORDER = {
            "cpu", "gpu", "ram", "battery", "temp", "fps", "api", "time"
    };

    /** 布局样式：true = 横式（顶部横条），false = 竖式（左上角卡片）。默认竖式。 */
    private boolean horizontal = false;

    /** 预览缩放：布局尺寸与绘制统一乘这个比例；运行时恒为 1。 */
    private float previewScale = 1f;

    /** 电量 / 处理器温度采样器，与任务管理器同一套实现。 */
    private final SystemStats systemStats = new SystemStats();

    /** 时间显示格式。 */
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    /** 背景不透明度（0~100），默认 50。 */
    private int bgAlpha = 50;

    /** 各行的标签/内容颜色（#RRGGBB 解析后的 int）。null = 用默认。 */
    @Nullable
    private java.util.Map<String, Integer> labelColors;
    @Nullable
    private java.util.Map<String, Integer> valueColors;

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

        // 半透明深色圆角卡，照 MangoHud 的 background_alpha 观感。颜色在
        // onDraw 前按 bgAlpha 重算（setBgAlpha 后可动态改）。
        card = new GradientDrawable();
        card.setCornerRadius(CORNER_DP * density);

        float textSize = TEXT_DP * density;
        labelPaint.setTextSize(textSize);
        labelPaint.setColor(0xFFB0B0B0);

        valuePaint.setTextSize(textSize);
        valuePaint.setColor(Color.WHITE);

        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        lineHeight = fm.descent - fm.ascent;
    }

    /**
     * 收到一份新采样就更新显示。
     *
     * @param hud 驱动读出来的采样，调用方保证 {@code valid}
     */
    public void update(@NonNull WfHelperShm.Hud hud) {
        rows.clear();

        // 按配置顺序逐项产出（顺序自由），值由各数据源现取。
        // 电量/温度先采好（一次采样全采），遍历时直接取值。
        String cpu = SystemUtils.queryCpuName();
        if (isVisible("battery") || isVisible("temp"))
            systemStats.sample(getContext().getApplicationContext());

        for (String name : currentOrder()) {
            if (!isVisible(name))
                continue;
            switch (name) {
                case "cpu":
                    if (cpu != null)
                        rows.add(new Row("CPU", cpu, "cpu"));
                    break;
                case "gpu":
                    if (!hud.gpuName.isEmpty())
                        rows.add(new Row("GPU", hud.gpuName, "gpu"));
                    break;
                case "ram": {
                    String ram = sampleRamText();
                    if (ram != null)
                        rows.add(new Row("RAM", ram, "ram"));
                    break;
                }
                case "battery":
                    if (systemStats.batteryPercent >= 0)
                        rows.add(new Row("BAT", systemStats.batteryPercent + "%", "battery"));
                    break;
                case "temp":
                    if (!Float.isNaN(systemStats.socTempC))
                        rows.add(new Row("TEMP", Math.round(systemStats.socTempC) + "°C", "temp"));
                    break;
                case "fps":
                    rows.add(new Row("FPS", String.format(Locale.ROOT, "%.0f", hud.fps), "fps"));
                    break;
                case "api":
                    rows.add(new Row("API", WfHelperShm.engineName(hud.engine), "api"));
                    break;
                case "time":
                    rows.add(new Row("TIME", timeFormat.format(new Date()), "time"));
                    break;
                default:
                    break;
            }
        }

        if (getVisibility() != VISIBLE)
            setVisibility(VISIBLE);
        invalidate();
    }

    /**
     * 设定 HUD 显示哪些项。
     *
     * @param items 逗号分隔的小写名字列表（cpu/gpu/ram/fps/api）；null 或空串表示全部显示
     */
    public void setVisibleItems(@Nullable String items) {
        if (items == null || items.trim().isEmpty()) {
            visibleItems = null;
            visibleItemOrder = null;
            return;
        }
        java.util.Set<String> set = new java.util.HashSet<>();
        List<String> order = new ArrayList<>();
        for (String part : items.split(",")) {
            String name = part.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty() || !set.add(name))
                continue;      // 重复项只进一次
            order.add(name);
        }
        visibleItems = set.isEmpty() ? null : set;
        visibleItemOrder = order.isEmpty() ? null : order;
    }

    /** 当前生效的显示顺序（配置缺失时用默认顺序）。 */
    @NonNull
    private List<String> currentOrder() {
        if (visibleItemOrder != null)
            return visibleItemOrder;
        List<String> order = new ArrayList<>(DEFAULT_ORDER.length);
        for (String name : DEFAULT_ORDER)
            order.add(name);
        return order;
    }

    /**
     * 设定布局样式。
     *
     * @param style "horizontal" 为横式（顶部横条），其余一律竖式
     */
    public void setStyle(@Nullable String style) {
        horizontal = "horizontal".equalsIgnoreCase(style);
    }

    /**
     * 设定背景不透明度（0~100）。
     */
    public void setBgAlpha(int alpha) {
        bgAlpha = Math.max(0, Math.min(100, alpha));
        invalidate();
    }

    /**
     * 设定各行标签颜色。key 是小写行名（cpu/gpu/ram/fps/api），value 是 #RRGGBB。
     */
    public void setRowLabelColors(@Nullable java.util.Map<String, Integer> colors) {
        labelColors = colors;
        invalidate();
    }

    /**
     * 设定各行内容颜色。key 是小写行名（cpu/gpu/ram/fps/api），value 是 #RRGGBB。
     */
    public void setRowValueColors(@Nullable java.util.Map<String, Integer> colors) {
        valueColors = colors;
        invalidate();
    }

    /**
     * 设定预览缩放。测量与绘制全部按此比例缩小，布局高度与视觉高度一致，
     * 不存在 setScale 那种「视觉缩了、布局没缩」的虚占问题。
     */
    public void setPreviewScale(float scale) {
        previewScale = scale <= 0f ? 1f : scale;
        requestLayout();
        invalidate();
    }

    /** 某一行是否允许显示。 */
    private boolean isVisible(@NonNull String name) {
        return visibleItems == null || visibleItems.contains(name);
    }

    /**
     * 渲染一份假数据预览（设置页里的预览图用）。
     *
     * <p>与 {@link #update} 同一条组装路径，只是数值是假的：预览要让用户看到「会显示
     * 哪几行、长什么样」，而不是真的帧率。</p>
     */
    public void showPreview() {
        rows.clear();

        // 预览用占位符而不是真实数值：用户在这里看的是「哪些行会显示、长什么样」，
        // 不是本机参数。真实值留给运行时 HUD 去读。顺序同样按配置。
        for (String name : currentOrder()) {
            if (!isVisible(name))
                continue;
            switch (name) {
                case "cpu":
                    rows.add(new Row("CPU", "CPU_NAME", "cpu"));
                    break;
                case "gpu":
                    rows.add(new Row("GPU", "GPU_NAME", "gpu"));
                    break;
                case "ram":
                    rows.add(new Row("RAM", "USED/TOTAL", "ram"));
                    break;
                case "battery":
                    rows.add(new Row("BAT", "100%", "battery"));
                    break;
                case "temp":
                    rows.add(new Row("TEMP", "45°C", "temp"));
                    break;
                case "fps":
                    rows.add(new Row("FPS", "60", "fps"));
                    break;
                case "api":
                    rows.add(new Row("API", "DXVK", "api"));
                    break;
                case "time":
                    rows.add(new Row("TIME", "12:34:56", "time"));
                    break;
                default:
                    break;
            }
        }

        if (getVisibility() != VISIBLE)
            setVisibility(VISIBLE);
        invalidate();
    }

    /**
     * 收起 HUD。写方停写（游戏退出、切走）时调。
     */
    public void clear() {
        rows.clear();
        if (getVisibility() != GONE)
            setVisibility(GONE);
    }

    /**
     * 按当前行内容量出自己需要的尺寸。
     *
     * <p>这个 View 的尺寸不能靠默认测量：卡片是 onDraw 里按文字量出来的，wrap_content
     * 的父容器（设置页的预览块）会把它量成 0×0。这里自己算：宽度 = 最宽一行的文字宽 +
     * 2×padding + 2×margin，高度 = 行高总和 + 行距 + 2×padding + 2×margin。</p>
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (rows.isEmpty()) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        int width;
        int height;
        if (horizontal) {
            // 横式：宽吃满父容器给的宽度（顶部横条）。AT_MOST / EXACTLY 直接取 size；
            // UNSPECIFIED（外层 wrap_content 不约束时）退回文字内容的总宽，保证
            // 预览里也能量出合理的宽度，而不是 0 或半个屏。
            int specWidth = MeasureSpec.getSize(widthMeasureSpec);
            int mode = MeasureSpec.getMode(widthMeasureSpec);
            if (mode == MeasureSpec.UNSPECIFIED) {
                float total = 0f;
                for (int i = 0; i < rows.size(); i++) {
                    Row row = rows.get(i);
                    if (i > 0)
                        total += valuePaint.measureText("  ·  ");
                    total += labelPaint.measureText(row.label + " ")
                            + valuePaint.measureText(row.value);
                }
                // 横式宽度永远通栏（语义如此），不随预览缩放；高度随缩放。
                width = (int) Math.ceil(total + padding * 2);
            } else {
                width = specWidth;
            }
            height = (int) Math.ceil((lineHeight + padding * 2) * previewScale);
        } else {
            float contentWidth = 0f;
            for (Row row : rows) {
                float labelWidth = labelPaint.measureText(row.label + ": ");
                float w = labelWidth + valuePaint.measureText(row.value);
                if (w > contentWidth)
                    contentWidth = w;
            }
            // 含 margin×2：margin 是「卡片离屏幕边缘的距离」，onDraw 里卡片画在
            // (margin, margin) 处，所以 View 自身要多留一圈 margin 才装得下。
            width = (int) Math.ceil((contentWidth + padding * 2 + margin * 2) * previewScale);
            height = (int) Math.ceil((rows.size() * lineHeight
                    + (rows.size() - 1) * lineGap + padding * 2 + margin * 2) * previewScale);
        }

        // 竖式按内容自量（不 resolveSize）：预览容器 match_parent 给的是 EXACTLY，
        // 直接采纳会被拉满整行宽，卡片就不是「贴着内容」了；横式恰恰相反要吃满。
        // 这里的宽高就是 View 的最终尺寸，父容器按它布局。
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);

        if (rows.isEmpty())
            return;

        Paint.FontMetrics fm = labelPaint.getFontMetrics();

        // 预览缩放统一入口：整个绘制（卡片 + 文字）缩放一次；布局尺寸在
        // onMeasure 里已同步缩放，所以画布缩放后内容正好落在自己的边界内。
        if (previewScale != 1f) {
            canvas.save();
            canvas.scale(previewScale, previewScale);
        }

        if (horizontal) {
            drawHorizontal(canvas, fm);
        } else {
            drawVertical(canvas, fm);
        }

        if (previewScale != 1f)
            canvas.restore();
    }

    /** 竖式：左上角圆角卡片，从上到下逐行「标签: 值」。 */
    private void drawVertical(@NonNull Canvas canvas, @NonNull Paint.FontMetrics fm) {
        float contentWidth = 0f;
        for (Row row : rows) {
            float labelWidth = labelPaint.measureText(row.label + ": ");
            float width = labelWidth + valuePaint.measureText(row.value);
            if (width > contentWidth)
                contentWidth = width;
        }

        float cardHeight = rows.size() * lineHeight
                + (rows.size() - 1) * lineGap + padding * 2;

        float left = margin;
        float top = margin;
        card.setColor((int) (bgAlpha / 100f * 255) << 24 | 0x000000);
        card.setBounds((int) left, (int) top,
                (int) Math.ceil(left + contentWidth + padding * 2),
                (int) Math.ceil(top + cardHeight));
        card.draw(canvas);

        float x = left + padding;
        float baseline = top + padding - fm.ascent;

        for (Row row : rows) {
            int labelColor = rowColor(labelColors, row.name, 0xFFB0B0B0);
            int valueColor = rowColor(valueColors, row.name, Color.WHITE);
            labelPaint.setColor(labelColor);
            valuePaint.setColor(valueColor);

            String labelText = row.label + ": ";
            canvas.drawText(labelText, x, baseline, labelPaint);
            canvas.drawText(row.value, x + labelPaint.measureText(labelText), baseline, valuePaint);
            baseline += lineHeight + lineGap;
        }
    }

    /** 横式：顶部通栏深色条，各项从左到右单行排开，用「 · 」分隔。 */
    private void drawHorizontal(@NonNull Canvas canvas, @NonNull Paint.FontMetrics fm) {
        // 背景通栏：铺满整个 View 宽度，高度一行。预览缩放时画布已被 scale，
        // 这里用「未缩放的语义宽」= getWidth() / scale，缩完视觉上正好铺满 View。
        float semanticWidth = previewScale != 1f ? getWidth() / previewScale : getWidth();
        card.setCornerRadius(0f);
        card.setColor((int) (bgAlpha / 100f * 255) << 24 | 0x000000);
        card.setBounds(0, 0, (int) Math.ceil(semanticWidth),
                (int) Math.ceil(lineHeight + padding * 2));
        card.draw(canvas);
        card.setCornerRadius(CORNER_DP * getResources().getDisplayMetrics().density);

        // 分隔符宽度（含两侧留白）
        String sep = "  ·  ";
        float sepWidth = valuePaint.measureText(sep);

        // 先量出全部项的总宽，居中还是左对齐：横条内容总宽超出屏宽时左对齐
        // （超出的部分自然被裁掉），放得下时也左对齐 —— 与竖式一样从左侧读起。
        float x = padding;
        float baseline = padding - fm.ascent;

        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            int labelColor = rowColor(labelColors, row.name, 0xFFB0B0B0);
            int valueColor = rowColor(valueColors, row.name, Color.WHITE);
            labelPaint.setColor(labelColor);
            valuePaint.setColor(valueColor);

            if (i > 0)
                canvas.drawText(sep, x, baseline, valuePaint);
            x += (i > 0 ? sepWidth : 0f);

            String labelText = row.label + " ";
            canvas.drawText(labelText, x, baseline, labelPaint);
            x += labelPaint.measureText(labelText);

            canvas.drawText(row.value, x, baseline, valuePaint);
            x += valuePaint.measureText(row.value);
        }
    }

    /* ---- 内存 ---- */

    /**
     * 采一次整机内存并格式化成「已用/总量 (百分比)」。
     *
     * <p>照搬任务管理器 {@code SystemStats.sampleMemory()} 的取法（标准 API，无权限），
     * 格式同 {@code TaskManagerDialogFragment.formatBytesShort}。采样频率跟着 HUD 数据
     * 走（每秒一次），一次 binder 调用开销可忽略，直接在主线程做。</p>
     *
     * @return 如 {@code "2.4G/6.0G (40%)"}；取不到时返回 {@code null}（不显示这一行）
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

    /** 查一行文字的颜色配置；没有配置就用默认。 */
    private static int rowColor(@Nullable java.util.Map<String, Integer> colors,
                                @NonNull String name, int defaultColor) {
        if (colors == null)
            return defaultColor;
        Integer color = colors.get(name);
        return color == null ? defaultColor : color;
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
}
