package com.winfusion.utils;

import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.Px;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.shape.AbsoluteCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;

import java.util.List;

/**
 * 把列表里的独立卡片连成一个视觉分组：首行上圆角、末行下圆角、中间行接近方角。
 *
 * <p>这是参考项目（AppManager）{@code M3PreferenceGroupDecoration} 的同款做法 ——
 * 分组不是靠「外面套一个大卡片 + 里面画分隔线」，而是每行本身就是卡片，
 * 只是外侧两角用大圆角、相邻行之间用小圆角，拼起来像一整块。
 * 好处是行与行之间有 1dp 细缝，不会像分隔线那样把内容黏成一坨。</p>
 *
 * <p>分组边界由「分组标题行」自然界定：标题不是卡片，夹在两组卡片之间。
 * 与参考项目一致，判断依据是相邻行是不是标题 —— 不依赖位置索引，
 * 所以增减行（例如切换驱动类型导致某些行消失）不需要额外维护。</p>
 */
public class CardGroupDecoration extends RecyclerView.ItemDecoration {

    /** 判断某一行是不是分组标题（非卡片行）。 */
    public interface HeaderPredicate {
        /**
         * @param position 行位置
         * @return true 表示该行是分组标题
         */
        boolean isHeader(int position);
    }

    @Px
    private final float outerRadius;
    @Px
    private final float innerRadius;
    /** 按分组标题判断边界；为 null 时改用下方显式声明的区间。 */
    @Nullable
    private final HeaderPredicate headerPredicate;
    /** 显式声明的分组区间，[start, end)，end 为开区间。 */
    @Nullable
    private final int[] groupStarts;
    @Nullable
    private final int[] groupEnds;

    /**
     * 按「相邻行是不是分组标题」自动划定分组边界。
     *
     * <p>设置列表用这个：分组标题本身不是卡片，夹在两组之间，
     * 增减行都不需要重新计算位置。</p>
     *
     * @param outerRadius     分组外侧两角（首行上、末行下）的圆角
     * @param innerRadius     分组内部相邻两角的圆角，应明显小于 outerRadius
     * @param headerPredicate 分组标题判定
     */
    public CardGroupDecoration(@Px float outerRadius, @Px float innerRadius,
                               @NonNull HeaderPredicate headerPredicate) {
        this.outerRadius = outerRadius;
        this.innerRadius = innerRadius;
        this.headerPredicate = headerPredicate;
        this.groupStarts = null;
        this.groupEnds = null;
    }

    /**
     * 按显式声明的区间划定分组边界。
     *
     * <p>关于页、设置入口页这类整列自成一个分组、且没有标题行的列表用这个。</p>
     *
     * @param outerRadius 分组外侧两角的圆角
     * @param innerRadius 分组内部相邻两角的圆角
     * @param groupStarts 每个分组的起始位置（含）
     * @param groupEnds   每个分组的结束位置（不含），长度必须与 groupStarts 一致
     */
    public CardGroupDecoration(@Px float outerRadius, @Px float innerRadius,
                               @NonNull int[] groupStarts, @NonNull int[] groupEnds) {
        if (groupStarts.length != groupEnds.length) {
            throw new IllegalArgumentException("groupStarts / groupEnds length mismatch");
        }
        this.outerRadius = outerRadius;
        this.innerRadius = innerRadius;
        this.headerPredicate = null;
        this.groupStarts = groupStarts.clone();
        this.groupEnds = groupEnds.clone();
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                               @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        super.getItemOffsets(outRect, view, parent, state);

        if (!(view instanceof MaterialCardView))
            return;

        int position = parent.getChildAdapterPosition(view);
        if (position == RecyclerView.NO_POSITION)
            return;

        boolean isFirst;
        boolean isLast;
        if (headerPredicate != null) {
            if (headerPredicate.isHeader(position))
                return;
            isFirst = isFirstInGroup(position);
            isLast = isLastInGroup(parent, position);
        } else {
            int groupIndex = findGroup(position);
            if (groupIndex < 0)
                return;
            isFirst = position == groupStarts[groupIndex];
            isLast = position == groupEnds[groupIndex] - 1;
        }

        MaterialCardView card = (MaterialCardView) view;
        if (isFirst && isLast) {
            // 单行自成一个分组：四角都是大圆角
            setCardRadius(card, outerRadius, outerRadius);
        } else if (isFirst) {
            setCardRadius(card, outerRadius, innerRadius);
        } else if (isLast) {
            setCardRadius(card, innerRadius, outerRadius);
        } else {
            setCardRadius(card, innerRadius, innerRadius);
        }
    }

    /** 上一行是分组标题（或本行就是首行）时，本行是一个分组的开头。 */
    private boolean isFirstInGroup(int position) {
        return position == 0 || headerPredicate.isHeader(position - 1);
    }

    /** 下一行是分组标题（或本行就是末行）时，本行是一个分组的结尾。 */
    private boolean isLastInGroup(@NonNull RecyclerView parent, int position) {
        RecyclerView.Adapter<?> adapter = parent.getAdapter();
        if (adapter == null)
            return true;
        return position == adapter.getItemCount() - 1 || headerPredicate.isHeader(position + 1);
    }

    /** 按显式区间查找所属分组，找不到返回 -1。 */
    private int findGroup(int position) {
        for (int i = 0; i < groupStarts.length; i++) {
            if (position >= groupStarts[i] && position < groupEnds[i])
                return i;
        }
        return -1;
    }

    /**
     * 只改圆角，保留原有形状的其它属性。
     */
    private static void setCardRadius(@NonNull MaterialCardView cardView,
                                      @Px float topRadius, @Px float bottomRadius) {
        ShapeAppearanceModel.Builder builder = cardView.getShapeAppearanceModel().toBuilder()
                .setTopLeftCornerSize(new AbsoluteCornerSize(topRadius))
                .setTopRightCornerSize(new AbsoluteCornerSize(topRadius))
                .setBottomLeftCornerSize(new AbsoluteCornerSize(bottomRadius))
                .setBottomRightCornerSize(new AbsoluteCornerSize(bottomRadius));
        cardView.setShapeAppearanceModel(builder.build());
    }
}
