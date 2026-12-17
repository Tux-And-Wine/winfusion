package com.winfusion.core.box64;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

/**
 * box64rc 文件模型。
 *
 * <p>按出现顺序保存程序段与参数，不排序：box64rc 是用户可编辑的文本文件，导入后再导出
 * 不应改变原有顺序。段与参数的注释也会一并保留。</p>
 */
public class Box64RunControlFile {

    private final List<Box64RcSection> sections = new ArrayList<>();

    public void addSection(@NonNull Box64RcSection section) {
        sections.add(section);
    }

    /**
     * 按原顺序返回程序段列表的副本。
     *
     * @return 程序段列表
     */
    @NonNull
    public List<Box64RcSection> getSections() {
        return new ArrayList<>(sections);
    }
}
