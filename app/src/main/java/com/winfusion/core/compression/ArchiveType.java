package com.winfusion.core.compression;

public enum ArchiveType {

    /** 未压缩的 tar。构建系统产出的 {@code pkgs/<包名>-<版本>-<架构>.tar} 就是这种。 */
    TAR,
    TAR_XZ,
    TAR_ZST,
    TAR_GZ
}
