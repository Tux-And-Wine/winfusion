package com.winfusion.feature.filemanager;

import androidx.annotation.NonNull;

import com.winfusion.core.env.DrivePaths;
import com.winfusion.feature.manager.Container;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 容器文件管理器的数据模型。
 * <p>
 * 描述一个盘符 / 文件夹 / 文件，并提供目录列举。
 * 盘符与 DOS 路径的互转见 {@link com.winfusion.core.env.DrivePaths}。
 * </p>
 */
public class FileInfoModel implements Comparable<FileInfoModel> {

    /**
     * 条目类型。
     */
    public enum Type {
        FILE,
        DIRECTORY,
        DRIVE
    }

    private final String name;
    private final Path path;
    private final Type type;

    public FileInfoModel(@NonNull String name, @NonNull Path path, @NonNull Type type) {
        this.name = name;
        this.path = path;
        this.type = type;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public Path getPath() {
        return path;
    }

    @NonNull
    public Type getType() {
        return type;
    }

    /**
     * 获取文件大小（字节）。仅对文件有效，目录和盘符返回 0。
     */
    public long getSize() {
        if (type != Type.FILE)
            return 0;
        try {
            return Files.size(path);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /**
     * 列举文件管理器的根条目：前缀 {@code dosdevices/} 下真实存在的全部盘符。
     * <p>
     * 盘符以 {@code DrivePaths.listDrives()} 的实际软链为准。容器创建后若从未启动，
     * 前缀尚未由 wineboot 初始化，此时返回空列表。
     * </p>
     *
     * @param container 容器对象
     * @return 根条目列表
     */
    @NonNull
    public static List<FileInfoModel> listRoot(@NonNull Container container) {
        ArrayList<FileInfoModel> list = new ArrayList<>();
        for (DrivePaths.Drive drive : DrivePaths.listDrives(container)) {
            list.add(new FileInfoModel(drive.name(), drive.target(), Type.DRIVE));
        }
        return list;
    }

    /**
     * 列举目录下的全部条目。
     *
     * @param directory 目录路径
     * @return 条目列表（已排序）
     * @throws IOException 如果读取目录失败
     */
    @NonNull
    public static List<FileInfoModel> listChildren(@NonNull Path directory) throws IOException {
        ArrayList<FileInfoModel> list = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path path : stream) {
                Path name = path.getFileName();
                if (name == null)
                    continue;
                boolean isDirectory = Files.isDirectory(path);
                list.add(new FileInfoModel(name.toString(), path,
                        isDirectory ? Type.DIRECTORY : Type.FILE));
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        list.sort(Comparator.naturalOrder());
        return list;
    }

    @Override
    public int compareTo(@NonNull FileInfoModel other) {
        int value = Integer.compare(other.type.ordinal(), type.ordinal());
        if (value != 0)
            return value;

        value = name.compareToIgnoreCase(other.name);
        if (value != 0)
            return value;
        return name.compareTo(other.name);
    }
}
