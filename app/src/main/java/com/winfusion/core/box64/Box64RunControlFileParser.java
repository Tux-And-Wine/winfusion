package com.winfusion.core.box64;

import androidx.annotation.NonNull;

import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * box64rc 的读写。
 *
 * <p>解析规则与 Box64 的 {@code src/tools/env.c} 保持一致：每行先去掉 {@code #} 及其后的
 * 注释并去掉首尾空白；空行跳过；{@code [段名]} 开启一个程序段；{@code KEY=VALUE} 是该段下的
 * 参数，按第一个 {@code =} 切分，值可以包含空格与等号。不同之处是遇到无法识别的行会直接报错，
 * 便于在导入时告诉用户文件有问题，而不是悄悄忽略。</p>
 *
 * <p>注释会保存在模型里，格式化为文本时按原位置写回；段的顺序与段内参数的顺序都不做排序。</p>
 */
public final class Box64RunControlFileParser {

    private Box64RunControlFileParser() {
    }

    @NonNull
    public static Box64RunControlFile parse(@NonNull InputStream inputStream)
            throws IOException, Box64ProfileBadFormatException {

        return parse(new String(FileUtils.readAllBytes(inputStream), StandardCharsets.UTF_8));
    }

    /**
     * 解析 box64rc 文本。
     *
     * @param content 文件内容
     * @return 解析结果
     * @throws Box64ProfileBadFormatException 文件格式无法识别，异常信息带行号
     */
    @NonNull
    public static Box64RunControlFile parse(@NonNull String content)
            throws Box64ProfileBadFormatException {

        Box64RunControlFile rcfile = new Box64RunControlFile();
        String normalized = stripBom(content);
        String[] lines = normalized.split("\\r\\n|\\r|\\n", -1);

        Box64RcSection currentSection = null;
        for (int i = 0; i < lines.length; i++) {
            int lineNumber = i + 1;
            String raw = lines[i];

            String comment = "";
            int commentIndex = raw.indexOf('#');
            if (commentIndex >= 0) {
                comment = raw.substring(commentIndex + 1).trim();
                raw = raw.substring(0, commentIndex);
            }

            String line = raw.trim();
            if (line.isEmpty())
                continue;

            if (line.charAt(0) == '[') {
                int end = line.indexOf(']');
                if (end < 0)
                    throw new Box64ProfileBadFormatException(
                            "Line " + lineNumber + ": missing closing ]");
                String name = line.substring(1, end).trim();
                if (name.isEmpty())
                    throw new Box64ProfileBadFormatException(
                            "Line " + lineNumber + ": empty section name");
                currentSection = new Box64RcSection(name);
                currentSection.setComment(comment);
                rcfile.addSection(currentSection);
                continue;
            }

            int equalsIndex = line.indexOf('=');
            if (equalsIndex < 0)
                throw new Box64ProfileBadFormatException(
                        "Line " + lineNumber + ": expected [section] or KEY=VALUE");

            String key = line.substring(0, equalsIndex).trim();
            String value = line.substring(equalsIndex + 1).trim();
            if (key.isEmpty())
                throw new Box64ProfileBadFormatException(
                        "Line " + lineNumber + ": empty option name");
            if (currentSection == null)
                throw new Box64ProfileBadFormatException(
                        "Line " + lineNumber + ": option appears before any section");

            EnvItem item = new EnvItem(key, value);
            item.setComment(comment);
            currentSection.addItem(item);
        }

        return rcfile;
    }

    /**
     * 把模型写成 box64rc 文本。
     *
     * @param rcfile 模型
     * @return 文本内容
     */
    @NonNull
    public static String format(@NonNull Box64RunControlFile rcfile) {
        StringBuilder builder = new StringBuilder();
        java.util.List<Box64RcSection> sections = rcfile.getSections();
        for (int i = 0; i < sections.size(); i++) {
            Box64RcSection section = sections.get(i);
            if (i > 0)
                builder.append('\n');
            builder.append('[').append(section.getName()).append(']');
            if (!section.getComment().isEmpty())
                builder.append(" # ").append(section.getComment());
            builder.append('\n');
            for (EnvItem item : section.getItems()) {
                builder.append(item.getKey()).append('=').append(item.getValue());
                if (!item.getComment().isEmpty())
                    builder.append(" # ").append(item.getComment());
                builder.append('\n');
            }
        }
        return builder.toString();
    }

    @NonNull
    private static String stripBom(@NonNull String content) {
        return !content.isEmpty() && content.charAt(0) == '\uFEFF'
                ? content.substring(1) : content;
    }
}
