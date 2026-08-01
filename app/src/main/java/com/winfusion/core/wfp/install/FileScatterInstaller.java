package com.winfusion.core.wfp.install;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.Wfp.WfpFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;

/**
 * 散布型安装器。
 * <p>
 * 将包内文件按 {@link Wfp#getFiles()} 的文件映射放置到目标位置
 * （如 DXVK 的 dll 到 wine 前缀的 system32 / syswow64）。
 * 支持普通复制与符号链接两种模式。
 * </p>
 */
public final class FileScatterInstaller implements WfpInstaller {

    @Override
    public void apply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) throws IOException {
        if (!wfp.hasFileMapping())
            return;

        Path wfpHome = Paths.get(Objects.requireNonNull(wfp.getWfpHome()));
        for (WfpFile file : wfp.getFiles()) {
            Path source = wfpHome.resolve(file.getSource());
            Path target = context.resolve(file.getTarget());
            place(source, target, file.getMode());
        }
    }

    @Override
    public void unapply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) throws IOException {
        if (!wfp.hasFileMapping())
            return;

        for (WfpFile file : wfp.getFiles()) {
            Path target = context.resolve(file.getTarget());
            Files.deleteIfExists(target);
        }
    }

    private static void place(@NonNull Path source, @NonNull Path target,
                              @NonNull WfpFile.Mode mode) throws IOException {

        Path parent = target.getParent();
        if (parent != null)
            Files.createDirectories(parent);

        if (Files.isSymbolicLink(source)) {
            String linkTarget = Files.readSymbolicLink(source).toString();
            Files.deleteIfExists(target);
            Files.createSymbolicLink(target, Paths.get(linkTarget));
        } else if (Files.isDirectory(source)) {
            if (!Files.exists(target))
                Files.createDirectories(target);
        } else {
            Files.deleteIfExists(target);
            Files.copy(source, target);
        }
    }
}
