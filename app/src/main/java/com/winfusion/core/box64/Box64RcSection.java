package com.winfusion.core.box64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * box64rc 中的一个程序段。
 *
 * <p>段名是 Box64 匹配程序用的名字：程序可执行文件名、{@code *}、{@code *关键字*}，
 * 或以 {@code /} 开头的文件名。段内按顺序保存 {@code KEY=VALUE} 参数。</p>
 */
public class Box64RcSection {

    private final String name;
    private String comment = "";
    private final List<EnvItem> items = new ArrayList<>();

    /**
     * @param name 段名
     */
    public Box64RcSection(@NonNull String name) {
        this.name = name;
    }

    @NonNull
    public String getName() {
        return name;
    }

    public void setComment(@Nullable String comment) {
        this.comment = comment == null ? "" : comment;
    }

    @NonNull
    public String getComment() {
        return comment;
    }

    public void addItem(@NonNull EnvItem item) {
        items.add(item);
    }

    /**
     * 按原顺序返回参数列表的副本。
     *
     * @return 参数列表
     */
    @NonNull
    public List<EnvItem> getItems() {
        return new ArrayList<>(items);
    }
}
