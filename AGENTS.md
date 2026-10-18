# WinFusion 开发规范

本文档用于指定 AI agent 开发时的标准。

## 1. 项目基本信息

- 原理：在安卓上通过 Bionic 环境运行通过 NDK 编译的二进制文件
- 项目类型：核心部分使用 Java，外观使用 MD3 设计
- 项目用途：通过 wine 与其他组件配合执行 windows 上可执行文件
- 核心约束：未经允许不得访问除了当前代码目录以及 CLI 允许的目录（如 /tmp/opencode）之外的目录

## 2. 构建与测试

- 前置：Android SDK（platforms;android-36、build-tools;36.0.0）、CMake 3.22.1、NDK 29.0.14206865；需要 JDK 17（用户环境已配置好 Java 时无需额外指定）
- 首次拉取或进入 cpp 目录构建前需初始化子模块：`git submodule update --init --recursive`
- 构建 debug APK：`./gradlew assembleDebug`（产物在 `app/build/outputs/apk/debug/`）
- Lint：`./gradlew lint`；单元测试：`./gradlew test`
- CI 参照 `.github/workflows/` 的 Build APK 流程

## 3. 工程结构

- 单模块项目：`app/`（`settings.gradle` 中 rootProject 为 winfusion）
- native 代码位于 `app/src/main/cpp/`：各第三方库（glib、cairo、wayland、weston 等）以 git submodule 形式放在各自 `repo/` 子目录，构建脚本在 `cpp/scripts/`
- SDK 版本：compileSdk 36 / minSdk 28 / targetSdk 28（targetSdk 保持 28 是刻意为之，勿随意升级）
- 仅支持 arm64-v8a；Java 17；ViewBinding 已启用
- `androidResources.noCompress` 包含 xz/wfp/tzst，`jniLibs.useLegacyPackaging = true`——涉及资源打包方式改动时注意保持这些配置

### 3.1 内置组件的安装判定（强制标准）

**禁止**将内置组件（rootfs、wine、box64、mesa、drivers 等）的「是否需要安装 / 重解压」建立**根据字节大小或哈希**的更新判断上（包大小、md5/sha、时间戳一律不行）。判据只能是**版本号**：

- rootfs：`Constants.BUILTIN_ROOTFS_VERSION` ↔ `KEY_BUILTIN_ROOTFS_VERSION`（`RootfsInstaller.needsInstall()`）
- wine：版本目录是否存在（`BuiltinManager.getWineVersionDir()`，即 `rootfs/opt/wine/<版本>`）
- box64 / mesa：`Constants.BUILTIN_BOX64_VERSION` / `BUILTIN_MESA_VERSION` ↔ 各自版本记录 key

**版本一致时不要动设备上已解压的产物**，哪怕 APK 里的 `.tzst` 重新打过包。需要让新产物生效时，**宁愿由用户在设置里手动触发重装**（当前是调试设置页的「重装 Rootfs」，会连带重解压 `rootfs/opt/wine`），不要替用户自动重装。

原因：
1. 自动重解压是不可逆的大动作 —— rootfs 里住着所有容器与 Wine prefix，误判一次就是长时间等待甚至数据损失；
2. 包大小/哈希会随重新打包（时间戳、压缩级别）天然抖动，作为判据不可靠，很容易退化成每次启动都重装；
3. 版本号是唯一由人明确控制的信号。`RootfsInstaller.needsInstall()` 的注释已把这条约定写死（「不做任何内容探测」），新增判定必须与它一致。

同理，**不要改动 `app/src/main/assets/builtin/**` 下的组件包本身**（`rootfs.tzst`、`wine/*.tzst`、`drivers/*.tzst` 等）；重新打包由用户自己完成。

## 4. 代码

- 遵守代码风格，尽可能保证代码的可读性
- 代码逻辑需要便于后续的开发和维护
- 仅对复杂逻辑加注释，注释需能看懂
- 必须要注意 *空指针、内存泄漏、并发安全、类加载冲突、精度丢失、事务失效。*
- 注意安卓 SDK 版本约束（minSdk 28），尽可能不要出现语法错误

## 5. 生命周期与后台任务（强制标准）

历史上有过全页面级别的 Activity 内存泄漏，根源是后台任务直接捕获 Activity/Fragment 并无条件回调 UI。以下为强制标准，新增或修改代码时必须遵守：

### 5.1 后台任务回调 UI

- **禁止**在后台线程/线程池/native 回调中直接调用 `Activity.runOnUiThread()` 后不做任何生命周期检查
- 后台任务回调 UI 必须统一使用 `LifecycleUi.post(LifecycleOwner, Runnable)`（`com.winfusion.utils.LifecycleUi`）：owner 销毁时自动丢弃任务，不得再手写 `isFinishing()/isDestroyed()` 守卫
- 回调内部访问 ViewBinding 前仍需判空（如 `binding != null`），因为视图可能在 owner 销毁前先一步释放

### 5.2 长时间后台任务的归属

- 耗时可能超过页面存续期的任务（下载、解压安装、首次环境配置等）：
  - 优先放入 Activity 作用域的 `ViewModel` 执行，进度经 `LiveData` 下发（参照 `EnvironmentInstallViewModel` / `MainActivity`），使页面旋转重建后状态可恢复
  - 页面内短任务可用统一的任务管理器模式：句柄登记到集合，`onDestroy` 时统一 `cancel(true)`（参照 `ContentManagerActivity.runTask()`）
- **禁止**用裸 `new Thread(...).start()` 执行无人管理的长任务

### 5.3 长期对象的 Context 持有

- 生命周期长于页面的对象（单例、native 封装、跨页面服务类等）**只能持有 application context**，构造时可对传入的 context 调用 `getApplicationContext()`
- 此类对象持有的 View、Callback、Listener 在销毁流程中必须显式置空释放（参照 `Launcher.clean()`）
- 单例中的观察者/监听者必须提供对应的移除方法，并在页面 `onDestroy`/`onStop` 中调用

### 5.4 Handler 与延时任务

- `Handler.postDelayed` 的延时任务必须在 `onDestroy`（或 `onStop`）中 `removeCallbacks`
- 需要延后执行的 UI 操作优先使用 `LifecycleUi.post` 而非裸 `Handler(Looper.getMainLooper()).post`

## 7. UI

- UI需要遵守MD3设计
- 大部分情况都要考虑w600dp布局，尽可能在layout的xml中实现
- 不要过度依赖```?attr```主题色导致UI颜色混乱
- 需要考虑横竖屏的切换逻辑
- 页面切换有基础的平移动画（动画速度为300ms）
- **对话框内的操作菜单不要用 `PopupMenu` 的二级子菜单**（`menu.addSubMenu`）：子菜单是叠在主弹出菜单之上的另一个 panel 窗口，在 `DialogFragment` 这种独立窗口里展开时会被对话框自己压住，点了看不到选项。多选项一律改成 `MaterialAlertDialogBuilder.setSingleChoiceItems` / `setItems` 的独立面板，和 `showAffinityDialog` 同款。
- **列表型 / 内容型对话框不要用 `setPositiveButton` / `setNegativeButton`**：MD3 的按钮栏左右各留一大块 padding、按钮还有最小宽度，为「新任务」「取消」两个词要占掉五十多 dp，等于白扔掉一行列表。做法照 `dialog_log.xml`：`setView()` 只挂视图，操作按钮自己在根布局底部放一排 `MaterialTextView`（`paddingHorizontal=12dp`、`paddingVertical=8dp`、`textAppearanceLabelLarge`、`textColor=?attr/colorPrimary`、`background=?attr/selectableItemBackground`，`gravity=end`）。只有「是/否」确认框这类纯提示才用标准按钮栏。
- **对话框标题用 `textAppearanceTitleMedium` + 20dp 图标**（同 `dialog_log.xml`），不要用 `HeadlineSmall`；一行能放下的次要信息（计数、状态）并到标题行右侧，不要为它单开一行；辅助提示语并到底部操作行的左侧。对话框纵向空间极其有限，省下的每一行都是白给的列表行。

### 7.1 对话框尺寸适配（强制标准）

所有 `DialogFragment` 子类必须在 `onStart()` 中调用 `DialogSizeUtils.fitToScreen(this)` 进行响应式尺寸适配，保证 360dp 小屏到 2k 大屏均有合理显示效果。

**强制要求：**
- 新增或修改 `DialogFragment` 子类时，必须在 `onStart()` 中添加 `DialogSizeUtils.fitToScreen(this)`
- `dialog_license.xml` 等布局中禁止硬编码高度（如 `layout_height="360dp"`），应使用 `wrap_content` + `maxHeight` 限制上限
- RecyclerView 类对话框（如 `dialog_acknowledgements.xml`）必须设置 `android:maxHeight` 防止内容撑爆屏幕
- **列表型对话框的列表高度必须由代码按屏幕可见区域算出来，不许在布局里写死、也不许夹上限**：布局中列表（连同空状态）放进一个容器，容器给个占位高度；`onStart()` 里量出「可见区域高度 − 列表以外各部分」赋给容器（做法见 `TaskManagerDialogFragment.applyListHeight()`）。布局里写 `layout_height="320dp"`、或代码里夹一个 96~320dp 的区间，结果都是「一屏四行、要不停往下翻」——320dp 除以 56dp 的行高只够四行多，而这个屏幕上本来放得下十二行。
- **列表型对话框不要用 `layout_weight` 撑高度**：`setView()` 的自定义视图挂在 AlertDialog 的 `customPanel` / `custom` 两层 `wrap_content` 的 FrameLayout 里（不在 ScrollView 里），整条链只从窗口拿到 `AT_MOST` 规格；`LinearLayout` 在 `AT_MOST` 下 `delta` 为 0，`0dp` + `weight="1"` 的子项会被量成 0 高，列表一行都看不见。

**已有特殊尺寸逻辑的例外（无需调用 DialogSizeUtils）：**
- `LogDialogFragment`：已有 `sizeToScreen()` 按屏幕自适应宽度（上限 560dp）+ 动态 ScrollView 高度
- `LaunchProgressDialogFragment`：宽度固定为屏幕 45%，无需额外适配
- `EnvironmentProgressDialogFragment`：宽度固定为屏幕 85%，无需额外适配

**工具类位置：** `com.winfusion.utils.DialogSizeUtils`

## 6. Git 管理

- 提交描述按照历史提交规律进行：格式为 `模块: 概要`，如 `ui: xxx`、`log: xxx`、`env: xxx`、`debug: xxx`
- 未经允许不要篡改分支历史
- 未经允许不要提交
