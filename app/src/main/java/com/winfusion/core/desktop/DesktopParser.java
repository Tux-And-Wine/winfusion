package com.winfusion.core.desktop;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.desktop.exception.BadDesktopFormatException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Objects;

/**
 * Linux 的 .desktop 文件的解析类。
 */
public final class DesktopParser {

    private static final String SECTION_DESKTOP = "Desktop Entry";
    private static final String KEY_NAME = "Name";
    private static final String KEY_EXEC = "Exec";
    private static final String KEY_ICON = "Icon";

    private DesktopParser() {

    }

    /**
     * 解析 .desktop 文件并生成 {@link Desktop} 对象。
     *
     * @param filePath 要解析的文件的路径
     * @return Desktop 对象
     * @throws IOException               如果遇到读写错误
     * @throws BadDesktopFormatException 如果要解析的文件格式错误。
     */
    @NonNull
    public static Desktop parse(@NonNull Path filePath) throws IOException, BadDesktopFormatException {
        List<String> lines = Files.readAllLines(Paths.get(filePath.toAbsolutePath().toString()));

        String name = null;
        String exec = null;
        String iconName = null;
        String section = null;

        for (String line : lines) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                // skip empty lines and comments
                continue;
            } else if (line.startsWith("[") && line.endsWith("]")) {
                // read section
                section = line.substring(1, line.length() - 1);
            } else {
                if (section == null)
                    throw new BadDesktopFormatException("Get key without section: " + line);
                if (!Objects.equals(section, SECTION_DESKTOP))
                    continue;

                int index = line.indexOf("=");
                if (index == -1)
                    throw new BadDesktopFormatException("Bad format: " + line);
                else if (line.length() <= index + 1)
                    continue;

                String key = line.substring(0, index);
                String value = line.substring(index + 1);

                switch (key) {
                    case KEY_NAME -> {
                        if (name != null) {
                            throw new BadDesktopFormatException(
                                    "Get Name twice, last is:" + name + " , current is:" + value);
                        }
                        name = value;
                    }
                    case KEY_EXEC -> {
                        if (exec != null) {
                            throw new BadDesktopFormatException(
                                    "Get Exec twice, last is:" + exec + " , current is:" + value);
                        }
                        exec = value;
                    }
                    case KEY_ICON -> {
                        if (iconName != null) {
                            throw new BadDesktopFormatException(
                                    "Get Icon twice, last is:" + iconName + " , current is:" + value);
                        }
                        iconName = value;
                    }
                }
            }
        }

        if (name == null || exec == null) {
            throw new BadDesktopFormatException(".desktop file must contains Name and Exec sections: " +
                    filePath);
        }

        return new Desktop(name, exec, iconName);
    }

    /**
     * 从执行命令中获取 Wine 的执行目标。
     * <p>
     * 兼容两种来源：Wine 的 winemenubuilder 写出的
     * {@code Exec=env "WINEPREFIX=/path" wine "C:\\...\\test.exe"}，以及不存在
     * {@code WINEPREFIX} 时的 {@code Exec=wine "C:\\...\\test.exe"}——后者的
     * {@code wine} 位于命令开头，因此不能依赖前导空格来定位。
     * </p>
     * <p>
     * 目标取引号内的完整路径（引号保证路径中的空格不被截断），未加引号时
     * 取到第一个空白为止。转义按 {@code .desktop} 的约定还原，即 4 个反斜杠
     * 表示路径中的一个反斜杠。
     * </p>
     *
     * @param exec 执行命令
     * @return 去除引号并还原转义后的执行目标；无法解析时返回 null
     */
    @Nullable
    public static String getWineTargetFromExec(@NonNull String exec) {
        int start = findWineTargetStart(exec);
        if (start < 0)
            return null;

        String rest = exec.substring(start).trim();
        if (rest.isEmpty())
            return null;

        String target;
        if (rest.charAt(0) == '"') {
            int end = rest.indexOf('"', 1);
            if (end < 0)
                return null;
            target = rest.substring(1, end);
        } else {
            int end = rest.indexOf(' ');
            target = end < 0 ? rest : rest.substring(0, end);
        }

        target = unescapeExecPath(target).trim();
        return target.isEmpty() ? null : target;
    }

    /**
     * 定位执行命令中 {@code wine} 之后的执行目标起始位置。
     * <p>
     * 只在 {@code wine} 作为独立单词出现时匹配（两侧为空白或命令首尾），
     * 避免把 {@code WINEPREFIX=/opt/wine/prefix} 这类路径里的 {@code wine} 当成命令。
     * </p>
     *
     * @return 目标子串的起始下标；未找到时返回 -1
     */
    private static int findWineTargetStart(@NonNull String exec) {
        String token = "wine";
        int from = 0;

        while (true) {
            int index = exec.indexOf(token, from);
            if (index < 0)
                return -1;

            int after = index + token.length();
            boolean leftOk = index == 0 || Character.isWhitespace(exec.charAt(index - 1));
            boolean rightOk = after >= exec.length() || Character.isWhitespace(exec.charAt(after));

            if (leftOk && rightOk)
                return after;

            from = index + 1;
        }
    }

    /**
     * 还原 {@code .desktop} 中对 Exec 参数的转义。
     * <p>
     * 转义规则与 winemenubuilder 的 {@code escape()} 对应：反斜杠写成 4 个，
     * 双引号、美元符与反引号各写成 2 个。两步剥离后即可还原原始路径。
     * </p>
     */
    @NonNull
    private static String unescapeExecPath(@NonNull String value) {
        return value
                .replaceAll("\\\\([^\\\\]+)", "$1")
                .replaceAll("\\\\([^\\\\]+)", "$1")
                .replaceAll("\\\\\\\\", "\\\\");
    }
}
