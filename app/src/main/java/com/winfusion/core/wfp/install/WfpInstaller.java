package com.winfusion.core.wfp.install;

import androidx.annotation.NonNull;

import com.winfusion.core.wfp.Wfp;

/**
 * WFP 类型安装器。
 * <p>
 * 每种包类型通过实现该接口定义自己的安装语义：
 * 自包含类型（wine / box64）只校验安装完整性；
 * 散布类型（dxvk / vkd3d / mesa 驱动等）按 {@link Wfp#getFiles()} 将文件
 * 放置到目标位置，并可配合注册表 / 环境变量完成应用。
 * </p>
 */
public interface WfpInstaller {

    /**
     * 应用一个已安装的 WFP 包。
     *
     * @param wfp     包对象
     * @param context 安装上下文
     * @throws Exception 应用失败时抛出
     */
    void apply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) throws Exception;

    /**
     * 撤销应用，移除该包散布到目标位置的文件。
     *
     * @param wfp     包对象
     * @param context 安装上下文
     * @throws Exception 撤销失败时抛出
     */
    void unapply(@NonNull Wfp wfp, @NonNull WfpInstallContext context) throws Exception;
}
