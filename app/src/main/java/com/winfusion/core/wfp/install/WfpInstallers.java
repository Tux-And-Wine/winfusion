package com.winfusion.core.wfp.install;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.Wfp;

/**
 * 安装器工厂。
 * <p>
 * 依据包是否定义了文件映射（{@link Wfp#hasFileMapping()}）选择安装策略：
 * 有映射 → {@link FileScatterInstaller}；否则 → {@link SelfContainedInstaller}。
 * </p>
 */
public final class WfpInstallers {

    private static final FileScatterInstaller FILE_SCATTER = new FileScatterInstaller();
    private static final SelfContainedInstaller SELF_CONTAINED = new SelfContainedInstaller();

    private WfpInstallers() {
    }

    @NonNull
    public static WfpInstaller forWfp(@NonNull Wfp wfp) {
        return wfp.hasFileMapping() ? FILE_SCATTER : SELF_CONTAINED;
    }
}
