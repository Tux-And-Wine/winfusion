package com.winfusion.core.env;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.feature.manager.Container;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 容器盘符路径工具。
 * <p>
 * WinFusion 的 Wine 前缀由 {@code wineboot} 现场初始化，再由启动时的
 * {@code DriveConfigure} 在 {@code dosdevices/} 下重建盘符软链。因此实际可用的
 * 盘符必须以 {@code dosdevices/} 目录中的软链为准，不能只按容器配置推断。
 * 本类提供基于软链的盘符枚举，以及盘符与容器内 unix 路径的互转。
 * </p>
 */
public final class DrivePaths {

    private DrivePaths() {
    }

    /**
     * 一个真实的挂载盘。
     *
     * @param letter 盘符字母（大写，如 {@code C}）
     * @param target 链接指向的 unix 路径
     */
    public record Drive(@NonNull String letter, @NonNull Path target) {

        /**
         * @return 形如 {@code C:} 的盘符名
         */
        @NonNull
        public String name() {
            return letter + ":";
        }
    }

    /**
     * 列举前缀 {@code dosdevices/} 下真实存在的盘符。
     * <p>
     * 仅返回长度 2 且形如 {@code <字母>:} 的条目，解析软链目标时
     * 以 {@code dosdevices} 目录为基准（wine 软链是相对路径）。
     * 排除 wineboot 自动创建并映射 unix 根的 {@code Z:}（系统管理盘，不属于容器内容）。
     * 目录不存在或前缀未初始化时返回空列表。
     * </p>
     *
     * @param container 容器对象
     * @return 按盘符排序的盘列表
     */
    @NonNull
    public static List<Drive> listDrives(@NonNull Container container) {
        ArrayList<Drive> drives = new ArrayList<>();
        Path dosdevices = container.getWinePrefixDir().resolve("dosdevices");
        if (!Files.isDirectory(dosdevices))
            return drives;

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dosdevices)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (name.length() != 2 || name.charAt(1) != ':')
                    continue;
                char letter = Character.toUpperCase(name.charAt(0));
                if (letter < 'A' || letter > 'Z' || letter == 'Z')
                    continue;

                Path target = resolveTarget(dosdevices, entry);
                if (target == null)
                    continue;
                drives.add(new Drive(String.valueOf(letter), target));
            }
        } catch (IOException ignored) {
        }

        drives.sort(Comparator.comparing(Drive::letter));
        return drives;
    }

    /**
     * 解析 {@code dosdevices/} 下条目的真实目标路径。
     * <p>
     * wine 的软链通常写成相对 {@code dosdevices} 的路径（如 {@code ../drive_c}），
     * 需要先对链接本身取绝对路径再规范化。目标不存在时返回 null。
     * </p>
     */
    @Nullable
    private static Path resolveTarget(@NonNull Path dosdevices, @NonNull Path entry) {
        try {
            Path link = Files.readSymbolicLink(entry);
            Path target = link.isAbsolute() ? link : dosdevices.resolve(link);
            return Files.exists(target) ? target.toAbsolutePath().normalize() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 把容器内的 unix 路径转换为 Windows(DOS) 路径。
     * <p>
     * 在实际存在的盘符中找最长的匹配前缀，避免 C: 之外的盘互相包含时匹配错盘。
     * </p>
     *
     * @param container 容器对象
     * @param unixPath  unix 路径
     * @return DOS 路径；无法匹配任何盘符时返回 null
     */
    @Nullable
    public static String toDosPath(@NonNull Container container, @NonNull Path unixPath) {
        Path path = unixPath.toAbsolutePath().normalize();

        Drive best = null;
        for (Drive drive : listDrives(container)) {
            if (!path.startsWith(drive.target()))
                continue;
            if (best == null || drive.target().getNameCount() > best.target().getNameCount())
                best = drive;
        }
        if (best == null)
            return null;

        String relative = best.target().relativize(path).toString().replace('/', '\\');
        return relative.isEmpty() ? best.letter() + ":\\" : best.letter() + ":\\" + relative;
    }

    /**
     * 把 DOS 路径转换为容器内的 unix 路径。
     * <p>
     * 盘符必须在前缀 {@code dosdevices/} 中真实存在。
     * </p>
     *
     * @param container 容器对象
     * @param dosPath   DOS 路径，例如 {@code C:\windows\notepad.exe}
     * @return unix 路径；盘符不存在或无法转换时返回 null
     */
    @Nullable
    public static Path toUnixPath(@NonNull Container container, @NonNull String dosPath) {
        String value = dosPath.trim();
        if (value.length() < 2 || value.charAt(1) != ':')
            return null;

        String letter = value.substring(0, 1).toUpperCase(Locale.ENGLISH);
        Drive matched = null;
        for (Drive drive : listDrives(container)) {
            if (drive.letter().equals(letter)) {
                matched = drive;
                break;
            }
        }
        if (matched == null)
            return null;

        String rest = value.substring(2).replace('/', '\\');
        while (rest.startsWith("\\"))
            rest = rest.substring(1);
        if (rest.isEmpty())
            return matched.target();
        return matched.target().resolve(rest.replace('\\', '/'));
    }
}
