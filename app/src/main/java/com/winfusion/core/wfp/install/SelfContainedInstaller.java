package com.winfusion.core.wfp.install;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.Wfp;

/**
 * 自包含安装器。
 * <p>
 * 适用于 wine / box64 等自包含包：包内目录完整，安装后按路径引用，
 * 无需向目标位置散布文件。apply / unapply 均为空操作。
 * 安装完整性校验由包的实际消费方负责。
 * </p>
 */
public final class SelfContainedInstaller implements WfpInstaller {

    @Override
    public void apply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) {
        // 自包含包按路径引用，无需散布。
    }

    @Override
    public void unapply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) {
        // 没有散布文件需要移除。
    }
}
