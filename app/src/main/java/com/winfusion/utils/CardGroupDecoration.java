package com.winfusion.utils;

import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Px;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.shape.AbsoluteCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;

/**
 * 把列表里的独立卡片连成一个视觉分组：首行上圆角、末行下圆角、中间行接近方角。
 *
 * <p>这是参考项目（AppManager）{@code M3PreferenceGroupDecoration} 的同款做法 ——
 * 分组不是靠「外面套一个大卡片 + 里面画分隔线」，而是每行本身就是卡片，
 * 只是外侧两角用大圆角、相邻行之间用小圆角，拼起来像一整块。
 * 好处是行与行之间有 1dp 细缝，不会像分隔线那样把内容黏成一坨。</p>
 *
 * <p>本项目没有 Preference 框架，分组边界由调用方显式声明：构造时传入分组区间，
 * 每组内部再区分首/中/末。区间以外（例如标题行）不做处理。</p>
 */
public class CardGroupDecoration extends RecyclerView.ItemDecoration {

    @Px
    private final float outerRadius;
    @Px
    private final float innerRadius;
    /** 每组占用的位置区间，[start, end)，end 为开区间 */
    private final int[] groupStarts;
    private final int[] groupEnds;

    /**
     * @param outerRadius 分组外侧两角（首行上、末行下）的圆角
     * @param innerRadius 分组内部相邻两角的圆角，应明显小于 outerRadius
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

        int groupIndex = findGroup(position);
        if (groupIndex < 0)
            return;

        boolean isFirst = position == groupStarts[groupIndex];
        boolean isLast = position == groupEnds[groupIndex] - 1;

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
