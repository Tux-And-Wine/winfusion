package com.winfusion.utils;

import android.app.Dialog;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.NonNull;

/**
 * 把 {@code MaterialAlertDialogBuilder.setView()} 挂上去的自定义视图撑到接近满屏。
 *
 * <p>光改布局没有用。{@code setView()} 的视图会被 AlertController 塞进这条链：
 * <pre>
 * 我们的视图 → custom → customPanel → scrollViewContent → ScrollView
 *            → contentPanel → parentPanel → android.R.id.content
 * </pre>
 * 链上每一层都是 {@code wrap_content}，窗口自己也是 {@code wrap_content}，所以整条链
 * 只拿到 {@code AT_MOST}：{@code 0dp + weight} 被量成 0 高、{@code match_parent} 退化成
 * 内容高度，最后是一个小对话框浮在屏幕中间，上下各一大片空白。
 *
 * <p>更麻烦的是中间那个 {@code ScrollView}：它给子视图的测量规格永远是
 * {@code UNSPECIFIED}，所以哪怕把外面几层都改成 {@code MATCH_PARENT}，里面的
 * {@code weight} 依然不生效。因此这里分两步走：
 * <ol>
 *   <li>{@link Window#setLayout} 把窗口定成固定尺寸，再逐层把高度改成
 *       {@code MATCH_PARENT}（碰到 {@code DecorView} 停下）；</li>
 *   <li>等第一次布局完成，量出「窗口内容区高度 − 上方偏移 − 下方 padding」，
 *       把自定义视图的高度设成这个实测值。这样即使 {@code ScrollView} 把
 *       {@code weight} 吃掉了，视图自身也是窗口那么高，内部 {@code weight} 就能正常分配
 *       剩余空间。</li>
 * </ol>
 *
 * <p><b>前提</b>：调用方必须没有用 {@code setPositiveButton} / {@code setNegativeButton}。
 * 按钮栏和内容区同在一个垂直 {@code LinearLayout} 里，内容区一旦撑满就会把按钮栏挤成 0 高。
 * 需要按钮就自己在布局里放一行。
 */
public final class DialogSizeUtils {

    /** 默认宽度占屏幕的比例。日志这类以文本为主的弹窗要宽。 */
    private static final float WIDTH_RATIO = 0.94f;
    /** 高度占屏幕的比例。多出来的部分留给系统栏和对话框的上下边距。 */
    private static final float HEIGHT_RATIO = 0.92f;

    private DialogSizeUtils() {
    }

    /**
     * 撑满窗口，并把剩余高度交给内部带 {@code weight} 的区域。宽度用默认的 0.94。
     *
     * @param dialog  已经 show 出来的对话框（在 {@code onStart()} 里调）
     * @param content {@code setView()} 挂进去的那个根视图
     */
    public static void fitToScreen(@NonNull Dialog dialog, @NonNull View content) {
        fitToScreen(dialog, content, WIDTH_RATIO);
    }

    /**
     * 同 {@link #fitToScreen(Dialog, View)}，但宽度按调用方给的比例。
     *
     * <p>列表型弹窗的内容是「图标 + 一行名字 + 一行详情」，撑到 0.94 屏宽后右侧会空出
     * 一大片，看着像内容没填满；给个窄一点的比例更紧凑。
     *
     * @param widthRatio 宽度占屏幕的比例，须在 (0, 1] 之间
     */
    public static void fitToScreen(@NonNull Dialog dialog, @NonNull View content,
                                   float widthRatio) {
        Window window = dialog.getWindow();
        if (window == null)
            return;

        float ratio = widthRatio > 0f && widthRatio <= 1f ? widthRatio : WIDTH_RATIO;
        DisplayMetrics metrics = content.getResources().getDisplayMetrics();
        window.setLayout(Math.round(metrics.widthPixels * ratio),
                Math.round(metrics.heightPixels * HEIGHT_RATIO));
        stretchToContentRoot(window, content);
        fitMeasuredHeight(window, content);
    }

    /** 从自定义视图往上，把每一层的高度都改成 {@code MATCH_PARENT}，到窗口内容根为止。 */
    private static void stretchToContentRoot(@NonNull Window window, @NonNull View content) {
        View contentRoot = window.getDecorView().findViewById(android.R.id.content);
        if (contentRoot == null)
            return;

        View current = content;
        while (current != null) {
            ViewGroup.LayoutParams params = current.getLayoutParams();
            /* 遇到 WindowManager.LayoutParams 说明已经到了 DecorView：它的尺寸就是
             * window.setLayout() 设的那个，改它等于把窗口尺寸覆盖回整屏。 */
            if (params instanceof WindowManager.LayoutParams)
                break;
            if (params == null) {
                current.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            } else if (params.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                params.height = ViewGroup.LayoutParams.MATCH_PARENT;
                current.setLayoutParams(params);
            }
            if (current == contentRoot)
                break;
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
    }

    /**
     * 布局完成后按实测可用高度给自定义视图定高。
     *
     * <p>高度的来源必须是实测值，不能按屏幕比例估：估出来的数总是和真实可用高度差一截，
     * 差的那截就是留白。这里挂一个 layout 监听，等 {@code android.R.id.content} 真正布局
     * 出高度再算；同时在 {@code post} 里也算一次，防止监听器这一次没被触发（窗口已经
     * 布局完、setLayout 没引起重新布局时会这样）。
     *
     * <p>重复调用是安全的：算出来的高度和当前一样就直接返回，所以不会出现「改高度 →
     * 触发 layout → 再改」的抖动。
     */
    private static void fitMeasuredHeight(@NonNull Window window, @NonNull View content) {
        View contentRoot = window.getDecorView().findViewById(android.R.id.content);
        if (contentRoot == null)
            return;

        contentRoot.addOnLayoutChangeListener((view, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom - top > 0)
                applyMeasuredHeight(view, content);
        });
        contentRoot.post(() -> applyMeasuredHeight(contentRoot, content));
    }

    private static void applyMeasuredHeight(@NonNull View contentRoot, @NonNull View content) {
        int wanted = availableHeight(contentRoot, content);
        if (wanted <= 0)
            return;
        ViewGroup.LayoutParams params = content.getLayoutParams();
        if (params == null || params.height == wanted)
            return;
        params.height = wanted;
        content.setLayoutParams(params);
    }

    /**
     * 自定义视图能用的高度：内容区高度减去它在内容区里的上边距，再减去各层祖先的底部
     * padding（AlertController 给内容区留的 {@code dialogPreferredPadding}）。
     *
     * <p>不能用「内容区高度 − 视图当前高度」之类的算法反推：视图当前高度本来就偏小，
     * 减出来只会更小。
     */
    private static int availableHeight(@NonNull View contentRoot, @NonNull View content) {
        int[] rootPos = new int[2];
        int[] contentPos = new int[2];
        contentRoot.getLocationInWindow(rootPos);
        content.getLocationInWindow(contentPos);
        int topOffset = contentPos[1] - rootPos[1];

        int bottomPadding = 0;
        ViewParent parent = content.getParent();
        while (parent instanceof View) {
            View view = (View) parent;
            bottomPadding += view.getPaddingBottom();
            if (view == contentRoot)
                break;
            parent = view.getParent();
        }
        return contentRoot.getHeight() - topOffset - bottomPadding;
    }
}
