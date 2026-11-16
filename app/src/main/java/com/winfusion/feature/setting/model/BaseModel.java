package com.winfusion.feature.setting.model;

import static com.winfusion.feature.setting.model.Constants.INVALID_RES_ID;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

/**
 * 基本设置项模型类。
 */
public abstract class BaseModel {

    protected final String labelKey;
    private final int iconId;
    private final int titleId;
    private final int descriptionId;
    /**
     * 详细说明。
     *
     * <p>与 {@link #descriptionId} 分工：description 是列表上直接显示的一句提示，
     * detail 是注册表路径、取值编码这类只有排障时才需要看的长文本。
     * 非 0 时标题右侧出现一个详情入口，点开才显示全文，不把长文本一股脑铺在列表上。</p>
     */
    private int detailId = INVALID_RES_ID;
    private int flags;
    private boolean hide = false;
    private boolean disabled = false;
    private Runnable onClickInterceptor;

    protected BaseModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                        int flags) {

        this.labelKey = labelKey;
        this.iconId = iconId;
        this.titleId = titleId;
        this.descriptionId = descriptionId;
        this.flags = flags;
    }

    /**
     * 获取详细说明资源 id。
     *
     * @return 资源 id，未设置时为 {@link #INVALID_RES_ID}
     */
    public int getDetailId() {
        return detailId;
    }

    /** 设置详细说明。非 0 时行尾出现 ⓘ 入口。 */
    public void setDetailId(@StringRes int detailId) {
        this.detailId = detailId;
    }

    /**
     * 设置 flag。
     *
     * @param flags 值
     */
    public void setFlags(int flags) {
        this.flags = flags;
    }

    /**
     * 设置该项是否隐藏。
     *
     * @param hide 是否隐藏
     */
    public void setHide(boolean hide) {
        this.hide = hide;
    }

    /**
     * 设置该项的点击拦截器。设置后，点击该项时优先执行拦截器而非默认行为。
     *
     * @param onClickInterceptor 点击拦截器，传入 null 表示不拦截
     */
    public void setOnClickInterceptor(@Nullable Runnable onClickInterceptor) {
        this.onClickInterceptor = onClickInterceptor;
    }

    /**
     * 设置该项是否被禁用。
     * <p>
     * 禁用与隐藏是两件事：隐藏是不再出现在列表里（靠 {@link #setHide(boolean)} 与
     * {@code SettingAdapter} 组装页面时的过滤），禁用是仍然占着一行、但置灰且不可点击。
     * 用于「某个总开关关掉后，它下面那一组设置项还看得见、只是暂时改不了」。
     * </p>
     *
     * @param disabled 是否禁用
     */
    public void setDisabled(boolean disabled) {
        this.disabled = disabled;
    }

    /**
     * 判断该项是否被禁用。
     *
     * @return 禁用返回 true
     */
    public boolean isDisabled() {
        return disabled;
    }

    /**
     * 获取该项的点击拦截器。
     *
     * @return 点击拦截器，如果未设置则返回 null
     */
    @Nullable
    public Runnable getOnClickInterceptor() {
        return onClickInterceptor;
    }

    /**
     * 获取设置项的标签键。
     * 标签键用于表示唯一的模型对象。
     *
     * @return 标签键
     */
    @NonNull
    public String getLabelKey() {
        return labelKey;
    }

    /**
     * 获取设置项的图标资源 id。
     * 一定是 drawable 资源。
     *
     * @return 资源 id
     */
    @DrawableRes
    public int getIconId() {
        return iconId;
    }

    private int iconTintAttr;

    /**
     * 获取图标主题色属性（如 {@code R.attr.colorOnSurfaceVariant}）。
     * 为 0 表示不染色。
     *
     * @return 主题属性资源 id
     */
    public int getIconTintAttr() {
        return iconTintAttr;
    }

    /**
     * 设定图标主题色属性。设置后图标在显示时用主题色重新染色。
     *
     * @param iconTintAttr 主题属性资源 id，0 表示不染色
     */
    public void setIconTintAttr(int iconTintAttr) {
        this.iconTintAttr = iconTintAttr;
    }

    /**
     * 获取设置项标题的资源 id。
     * 一定是 string 资源。
     *
     * @return 资源 id
     */
    @StringRes
    public int getTitleId() {
        return titleId;
    }

    /**
     * 获取设置项的描述的资源 id。
     * 一定是 string 资源。
     *
     * @return 资源 id
     */
    @StringRes
    public int getDescriptionId() {
        return descriptionId;
    }

    /**
     * 获取 flag。
     *
     * @return 值
     */
    public int getFlags() {
        return flags;
    }

    /**
     * 判断设置项是否隐藏。
     *
     * @return 如果隐藏则返回 true，否则返回 false
     */
    public boolean isHide() {
        return hide;
    }

    /**
     * 判断设置项是否包含该 flag。
     *
     * @param mask 位掩码
     * @return 如果包含则返回 true，否则返回 false
     */
    public boolean hasFlag(int mask) {
        return (flags & mask) != 0;
    }

    /**
     * 基本模型的构造器类。
     *
     * @param <T> 模型类
     * @param <V> 构造器类
     */
    protected abstract static class Builder<T extends BaseModel, V extends Builder<T, V>> {

        protected final String labelKey;
        protected int iconId = INVALID_RES_ID;
        protected int titleId = INVALID_RES_ID;
        protected int descriptionId = INVALID_RES_ID;
        protected int flags = INVALID_RES_ID;

        /**
         * 构造函数
         *
         * @param labelKey 标签键
         */
        public Builder(@NonNull String labelKey) {
            this.labelKey = labelKey;
        }

        /**
         * 设置该项的图标资源 id。
         * 必须是 drawable 资源。
         *
         * @param iconId 资源 id
         * @return 构造器自身
         */
        @NonNull
        public V setIcon(@DrawableRes int iconId) {
            this.iconId = iconId;
            return self();
        }

        /**
         * 设置该项的标题资源 id。
         * 必须是 string 资源。
         *
         * @param titleId 资源 id
         * @return 构造器自身
         */
        @NonNull
        public V setTitle(@StringRes int titleId) {
            this.titleId = titleId;
            return self();
        }

        /**
         * 设置该项的描述资源 id。
         * 必须是 string 资源。
         *
         * @param descriptionId 资源 id
         * @return 构造器自身
         */
        @NonNull
        public V setDescription(@StringRes int descriptionId) {
            this.descriptionId = descriptionId;
            return self();
        }

        /**
         * 设置该项的 flag。
         *
         * @param flags 值
         * @return 构造器自身
         */
        public V setFlags(int flags) {
            this.flags = flags;
            return self();
        }

        /**
         * 创建模型对象。
         *
         * @return 模型对象
         */
        @NonNull
        public abstract T create();

        /**
         * 获取自身的引用。
         * 为自引用泛型提供类型明确的自身对象。
         *
         * @return 自身的对象
         */
        @NonNull
        protected abstract V self();
    }
}
