package com.winfusion.feature.launcher.log;

import android.content.Context;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.R.attr;
import com.winfusion.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 日志弹窗的列表适配器。
 * <p>
 * 用 {@link RecyclerView} 虚拟化渲染：无论缓冲里有多少行，每次布局只绑定可见的几十行，
 * 追加 / 裁剪都是 O(可见行) 的代价。旧实现把上千行带样式的文本塞进单个 TextView，
 * 每次 append 都要整串重新测量布局，输出高峰时主线程被渲染占满，界面卡死乃至 ANR 闪退。
 * </p>
 * <p>
 * 只在主线程调用（由 {@code LogDialogFragment} 成批投递后执行）。内部维护一份有界的
 * 行缓冲，超限时从头部丢弃，保证内存占用恒定。
 * </p>
 */
public class LogLineAdapter extends RecyclerView.Adapter<LogLineAdapter.Holder> {

    /** 渲染缓冲上限。与 {@code WineLog.MAX_LINES} 一致，RecyclerView 虚拟化后行数不再影响渲染成本。 */
    private static final int MAX_LINES = 5000;
    /** 我们自己往日志里写的行（启动 banner、写文件失败提示等）的行首标记。 */
    private static final String SELF_PREFIX = "[winfusion]";
    /** 行首时间戳 {@code [HH:mm:ss] } 的长度上限，用于快速跳过它。 */
    private static final int TIMESTAMP_MAX_LENGTH = 12;

    private final ArrayList<String> lines = new ArrayList<>();

    // 各类别的底色（0 表示不上色）与正文文字色。构造时读一次，逐行 bind 不再查资源。
    private final int colorErr;
    private final int colorWarn;
    private final int colorFixme;
    private final int colorTrace;
    private final int colorSelf;
    private final int colorText;

    public LogLineAdapter(@NonNull Context context) {
        colorErr = ContextCompat.getColor(context, R.color.log_line_err);
        colorWarn = ContextCompat.getColor(context, R.color.log_line_warn);
        colorFixme = ContextCompat.getColor(context, R.color.log_line_fixme);
        colorTrace = ContextCompat.getColor(context, R.color.log_line_trace);
        colorSelf = ContextCompat.getColor(context, R.color.log_line_self);
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(attr.colorOnSurfaceVariant, value, true);
        colorText = value.data;
    }

    /**
     * 用一份快照整体替换当前内容（打开弹窗、恢复滚动时用）。
     */
    public void replaceAll(@NonNull List<String> newLines) {
        lines.clear();
        lines.addAll(newLines);
        trimToCap();
        notifyDataSetChanged();
    }

    /**
     * 追加一批日志行，一次 {@code notifyItemRangeInserted}，超限部分从头部裁掉。
     */
    public void appendBatch(@NonNull List<String> batch) {
        if (batch.isEmpty())
            return;
        int start = lines.size();
        lines.addAll(batch);
        notifyItemRangeInserted(start, batch.size());
        trimToCap();
    }

    /**
     * 清空内容。
     */
    public void clear() {
        if (lines.isEmpty())
            return;
        lines.clear();
        notifyDataSetChanged();
    }

    private void trimToCap() {
        int excess = lines.size() - MAX_LINES;
        if (excess > 0) {
            lines.subList(0, excess).clear();
            notifyItemRangeRemoved(0, excess);
        }
    }

    @Override
    public int getItemCount() {
        return lines.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        TextView text = (TextView) LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_log_line, parent, false);
        text.setTextColor(colorText);
        return new Holder(text);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        String line = lines.get(position);
        holder.text.setText(line);
        holder.text.setBackgroundColor(backgroundColorOf(line));
    }

    static class Holder extends RecyclerView.ViewHolder {
        final TextView text;

        Holder(@NonNull TextView text) {
            super(text);
            this.text = text;
        }
    }

    /**
     * 取一行日志对应的底色；不属于任何已知类别时返回 0（透明，露出列表底色）。
     * 判定只做前缀比较，O(1)，不引入正则。
     */
    private int backgroundColorOf(@NonNull String line) {
        int from = channelStart(line);
        if (line.startsWith("err:", from))
            return colorErr;
        if (line.startsWith("warn:", from))
            return colorWarn;
        if (line.startsWith("fixme:", from))
            return colorFixme;
        if (line.startsWith("trace:", from))
            return colorTrace;
        if (line.startsWith(SELF_PREFIX, from))
            return colorSelf;
        return 0;
    }

    /**
     * 找到日志正文起点，跳过行首时间戳与 Wine 的线程号。
     * 打开 WINEDEBUG 后行首形如 {@code 0024:fixme:...}，也有直接 {@code fixme:...} 的，两种都要能跳过。
     */
    private static int channelStart(@NonNull String line) {
        int from = 0;
        if (line.startsWith("[")) {
            int close = line.indexOf("] ", 1);
            if (close > 0 && close <= TIMESTAMP_MAX_LENGTH)
                from = close + 2;
        }
        if (from + 5 <= line.length() && line.charAt(from + 4) == ':'
                && isHexThreadId(line, from))
            from += 5;
        return from;
    }

    private static boolean isHexThreadId(@NonNull String line, int from) {
        for (int i = 0; i < 4; i++) {
            char c = line.charAt(from + i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex)
                return false;
        }
        return true;
    }
}
