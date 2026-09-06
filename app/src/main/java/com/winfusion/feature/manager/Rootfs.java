package com.winfusion.feature.manager;

import android.util.Log;

import androidx.annotation.NonNull;

import com.winfusion.application.WinfusionApplication;
import com.winfusion.utils.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * 根文件系统类，表示一个根文件系统。
 */
public class Rootfs {

    private static final String TAG = "Rootfs";
    public static final Rootfs INSTANCE = new Rootfs(WinfusionApplication.getInstance().getFilesDir().toPath());

    private static final String USER_HOME_NAME = "tux";
    private static final String CONTAINERS_DIR_NAME = "containers";

    private final Path filesDir;

    public Rootfs(@NonNull Path filesDir) {
        this.filesDir = filesDir;
    }

    /**
     * 获取 App 的 files 目录。
     *
     * @return files 目录路径
     */
    public Path getFilesDir() {
        return filesDir;
    }

    /**
     * 获取 rootfs 目录。
     *
     * @return rootfs 目录路径
     */
    public Path getRootfsDir() {
        return filesDir.resolve("rootfs");
    }

    /**
     * 获取 tmp 目录。
     *
     * @return tmp 目录路径
     */
    public Path getTmpDir() {
        return filesDir.resolve("rootfs/usr/tmp");
    }

    /**
     * 获取 xkb 配置目录。
     *
     * @return xkb 目录路径
     */
    public Path getXkbDir() {
        return getRootfsDir().resolve("usr/share/xkeyboard-config-2");
    }

    /**
     * 获取用户名。
     *
     * @return 用户名
     */
    public String getUserName() {
        return USER_HOME_NAME;
    }

    /**
     * 获取用户主目录（symlink 路径）。
     * <p>
     * {@code rootfs/home/tux} 是一个符号链接，启动容器时指向当前容器的
     * {@code rootfs/home/containers/container<N>/home} 目录。
     * </p>
     *
     * @return 用户主目录路径
     */
    @NonNull
    public Path getUserHomeDir() {
        return getRootfsDir().resolve("home").resolve(USER_HOME_NAME);
    }

    /**
     * 获取容器数据根目录。
     * <p>
     * 所有容器的数据目录位于 {@code rootfs/home/containers/} 下，
     * 每个容器对应一个 {@code container<N>/home} 子目录。
     * </p>
     *
     * @return 容器数据根目录路径
     */
    @NonNull
    public Path getContainersDir() {
        return getRootfsDir().resolve("home").resolve(CONTAINERS_DIR_NAME);
    }

    /**
     * 创建用户主目录的符号链接，指向指定容器的 home 目录。
     * <p>
     * 如果符号链接已存在但指向不同目标，则先删除再重新创建。
     * 如果同名普通目录存在，则删除后替换为符号链接。
     * </p>
     *
     * @param containerHome 目标容器的 home 目录（绝对路径）
     * @throws IOException 如果创建符号链接失败
     */
    public void createUserHomeSymlink(@NonNull Path containerHome) throws IOException {
        Path userHome = getUserHomeDir();
        Path homeDir = userHome.getParent();
        Files.createDirectories(homeDir);

        if (Files.exists(userHome, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(userHome)) {
                Path existingTarget = Files.readSymbolicLink(userHome);
                Path expectedTarget = homeDir.relativize(containerHome);
                if (existingTarget.equals(expectedTarget))
                    return;
                Files.delete(userHome);
            } else {
                FileUtils.deleteDirectories(userHome);
            }
        }

        Path target = homeDir.relativize(containerHome);
        Files.createSymbolicLink(userHome, target);
        Log.i(TAG, "Created user home symlink: " + userHome + " -> " + target);
    }

    /**
     * 删除用户主目录的符号链接（如果存在且是符号链接）。
     *
     * @throws IOException 如果删除失败
     */
    public void deleteUserHomeSymlink() throws IOException {
        Path userHome = getUserHomeDir();
        if (Files.exists(userHome, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(userHome))
            Files.delete(userHome);
    }
}
