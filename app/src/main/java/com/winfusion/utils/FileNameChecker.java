package com.winfusion.utils;

import androidx.annotation.NonNull;

import com.winfusion.R;

/**
 * 文件名合法性检查。
 * <p>
 * 非空且不包含路径分隔符与 Windows 保留字符。用于新建文件夹、重命名
 * 与快捷方式命名等场景。
 * </p>
 */
public class FileNameChecker implements TextChecker {

    @Override
    public boolean check(@NonNull String textStr) {
        if (textStr.isEmpty())
            return false;
        return !textStr.contains("/") && !textStr.contains("\\") &&
                !textStr.contains(":") && !textStr.contains("*") &&
                !textStr.contains("?") && !textStr.contains("\"") &&
                !textStr.contains("<") && !textStr.contains(">") &&
                !textStr.contains("|") && !textStr.contains("\n") &&
                !textStr.contains("\r");
    }

    @Override
    public int getTipsId() {
        return R.string.name_invalid_description;
    }
}
