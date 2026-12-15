# WinFusion

<p align="center">
  <img src="logo.png" alt="WinFusion logo" width="160" height="160">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/display-Wayland-blue.svg" alt="Display: Wayland">
  <img src="https://img.shields.io/badge/platform-Android-3DDC84.svg" alt="Platform: Android">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPLv3"></a>
</p>

一个用于运行 Windows 软件的 Android 应用
---

# 特性
- 内置 Weston 合成器作为 Wayland 显示后端
- 支持 AHardwareBuffer 直接呈现
- 支持 ARM64EC 与 x86_64 架构的 Wine
- 拥有完整 GStreamer 解码组件与生态
- 提供自定义组件导入接口，详情见 [WFP文档](docs/wfp-package.md)

# 安装

1. 从 [Releases](https://github.com/Tux-And-Wine/winfusion/releases) 下载最新版 APK 并安装
2. 首次启动时请授予存储权限，应用会自动配置环境
3. 配置好环境后，双击容器图标即可启动容器，长按容器图标则进入容器编辑界面

# 构建

需要 JDK 17 及以上、Android SDK（SDK Platform 37、Build-Tools 36.0.0）、CMake 3.22.1、NDK 29.0.14206865

```sh
git clone https://github.com/Tux-And-Wine/winfusion.git
cd winfusion
git submodule update --init --recursive
./gradlew syncPackages    # Windows: ./gradlew.bat syncPackages
./gradlew assembleDebug   # Windows: ./gradlew.bat assembleDebug
```

未执行 `syncPackages` 时 APK 将不包含内置的 Rootfs、Wine 等组件包



# 设备要求

- 系统：Android 9（API 28）及以上
- 架构：arm64-v8a（aarch64）
- 内存：8GB 及以上
- GPU：Adreno、Mali（如遇到驱动问题请反馈至 Issues）
- 存储：需要 2GB 及以上可用空间

# 许可证

本项目基于 [GNU General Public License v3.0](LICENSE) 发布

# 鸣谢

第三方与社区项目及许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
