package com.winfusion.feature.setting.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.function.Supplier;

/**
 * 组设置项模型类。
 */
public class GroupModel extends BaseModel {

    protected final String[] childrenKeys;
    private Supplier<String[]> childrenKeysProvider;

    protected GroupModel(@NonNull String labelKey, int iconId, int titleId, int descriptionId,
                         int flags, @NonNull String[] childKeys) {

        super(labelKey, iconId, titleId, descriptionId, flags);
        this.childrenKeys = childKeys;
    }

    /**
     * 获取所有子项的标签键。
     * <p>
     * 设置了动态提供者时以提供者的结果为准。同一页要按条件显示不同的行时
     * （图形页按驱动类型在「整包版本」与「Vulkan / OpenGL」之间切换），
     * 构造时定死的数组表达不了这种随状态变化的组合。
     * </p>
     *
     * @return 键数组
     */
    @NonNull
    public String[] getChildrenKeys() {
        if (childrenKeysProvider != null)
            return childrenKeysProvider.get();
        return childrenKeys;
    }

    /**
     * 设置动态子项提供者，每次组装页面时调用，可跟随当前配置状态。
     *
     * @param provider 提供者，传 null 表示回到静态数组
     */
    public void setChildrenKeysProvider(@Nullable Supplier<String[]> provider) {
        this.childrenKeysProvider = provider;
    }

    public static class Builder extends BaseModel.Builder<GroupModel, Builder> {

        private String[] childrenKeys = new String[0];

        public Builder(@NonNull String labelKey) {
            super(labelKey);
        }

        /**
         * 设置该项的子项标签键。
         *
         * @param childrenKeys 键数组
         * @return 构造器自身
         */
        @NonNull
        public Builder setChildrenKeys(@NonNull String... childrenKeys) {
            this.childrenKeys = childrenKeys;
            return self();
        }

        @NonNull
        @Override
        public GroupModel create() {
            return new GroupModel(labelKey, iconId, titleId, descriptionId, flags, childrenKeys);
        }

        @NonNull
        @Override
        protected Builder self() {
            return this;
        }
    }
}
