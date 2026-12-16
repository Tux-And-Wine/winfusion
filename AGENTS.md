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

`rootfs-extra.tzst`（关键字体与光标主题）属于 rootfs 的一部分，跟同一个版本标记走：`RootfsInstaller.install` 在 `rootfs.tzst` 之后解压它，条目多出来的一层 `rootfs/` 剥掉、落到 `<rootfs>/usr`。字体由 `WineConfigure#installFonts` 从 `<rootfs>/usr/share/fonts` 复制进容器前缀的 `windows/Fonts`，**不要再单独打 `fonts.tzst`**；光标主题直接落在 `<rootfs>/usr/share/icons`，合成器按 `XCURSOR_THEME` 找得到。新前缀 wineboot 完了还要删一次 `HKCU\Control Panel\Desktop\WindowMetrics`（`WineConfigure#deleteWindowMetrics`）：那套度量是 wineboot 按当时的字体算的，不删就不会按新字体重算，控件文字会一直发糊。只用 `wine reg delete`，别直接改 `user.reg`（wineserver 会回写覆盖）。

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

### 5.5 子进程输出（强制标准）

- 凡是经 `ShellExecutor` 拉起的子进程，输出只有两种合法处理：**读**，或**重定向到 `/dev/null`**
- 不需要输出时用 `.setDiscardOutput(true)`（内部是 `redirectErrorStream(true)` + `redirectOutput(/dev/null)`，等价 `>/dev/null 2>&1`），**不得**用「不挂 `onStdOut` / `onStdErr`」代替
- 原因：`Process` 的 stdout/stderr 是管道，默认 64KB。没人读时子进程写满缓冲就永久阻塞在 `write()` 上，表现为容器卡死、窗口不出。wineboot 配置前缀、wine 主进程都属于输出量足以写满的类型
- 只重定向 stdout 不管 stderr 等于没做：先 `redirectErrorStream(true)` 合并，再重定向

### 5.6 容器的暂停 / 恢复（强制标准）

- 暂停只对 **wineserver** 发 `SIGSTOP`，恢复发 `SIGCONT`（`WineSuspender`）。**不要**扩展成"停掉所有客户端进程"：客户端数量和身份都不固定（wine loader、游戏多开、box64 包的一层），漏一个就留下一个还在跑的进程；client 卡在 server 调用上本来就不耗 CPU
- 认 wineserver **只能看 `/proc/<pid>/cmdline` 里任一参数的 basename**，不能用 `/proc/<pid>/comm`：经 box64 起来的 wineserver，comm 是 `box64`
- 凡是收尾路径（`Launcher.terminator()`）与启动路径（`Launcher.launch()`）都必须先 `WineSuspender.resume()`：停着的 wineserver 不响应任何请求，`wineserver -k` 会一直等到超时；上一次被系统杀掉时留下的孤儿也可能还停着
- 暂停按钮必须等 `Callback.onContainerStarted` 再显示，不能在启动阶段就能点：那时 `wineboot` 正在配置前缀，停住它前缀就永远配不完

### 5.7 服务档位（强制标准）

- 容器设置里的「服务档位」只有三档（`SettingOptions.ServicesLevel`）：正常 / 基本 / 激进。落盘在 `ContainerServicesLevel`，真正改注册表的是 `WineRegistryConfigurator.applyServiceStartTypes()`。
- `System\CurrentControlSet` 是**符号链接**，目标写在它的命名值 `SymbolicLinkValue` 里（REG_LINK，UTF-16LE，形如 `\Registry\Machine\System\ControlSet001`），**不在键的默认值里**。必须顺着链接写到 `ControlSet00N\Services`；**不要**往链接键底下 `createItem` —— 那会把链接退化成普通键，整张服务表就废了（见 `Registry.RegistryNode#isLink` 的注释）。
- 服务清单与各自的默认 Start 取自 winlator 的实测结果：`SERVICES_CORE`（基本档就关，15 个）与 `SERVICES_EXTRA`（只有激进档关：nsiproxy / MSIServer / FontCache）。前缀里没有的那一项直接跳过，**不要新建键**。
- 只在值真的变了时回写；每次启动都调用（`WineConfigure#applyServicesLevel`），且必须排在 `WineServerUtils.stop()` 之后，否则 wineserver 会用内存里的注册表盖回去。
- 激进档另外让容器侧 helper 带 `/killservices`（`Launcher#startHelperAgent`）：注册表只保证下次不再起，已经跑着的 services.exe 由它收掉。

### 5.8 桌面壳 wfm 的安装与启动（强制标准）

- `wfm.exe` 装进前缀的 `drive_c/windows`（`Launcher#installWfm`）。这个目录本来就在 Windows 的 PATH 里，所以容器里按名字 `wfm.exe` 就能找到它 —— **不要**再往命令行里拼 `C:\winfusion\wfm.exe` 这类绝对路径，也**不要**放进 `system32`（那是系统组件的位置，桌面壳不是系统组件）。
- `drive_c/winfusion` 这个目录仍然要建：容器侧的 `helper.shm` / `net.shm` / `controller.shm` 都落在那里（`Launcher` 在 `installWfm` 之前 `createDirectories`）。各 shm 驱动各自也会建，但容器侧一上来就 `OpenFileMapping`，不能指望某个驱动先写过文件。
- 安卓侧 HUD 用独立的 `hud.shm`，不要塞进 `helper.shm`：写方是图形进程里的 MangoHud（`winfusion_hud.c`），不是 `winfusionhelper.exe`；两者的布局、生命周期与读写协议都无关。
- `helper.shm` / `net.shm` / `controller.shm` 放在 `drive_c/winfusion`（容器里的 `C:\winfusion`）是刻意约定，**不要**改成 `/tmp` 或 `rootfs/usr/tmp`：
  - `winfusionhelper`、`controller`、`wbemprox` 等消费方是纯 PE 模块，只能通过 `CreateFileW` 打开 Windows 路径，拿不到宿主传入的 POSIX 绝对路径；`C:` 是每个容器前缀自己保证存在的盘。
  - `rootfs/usr/tmp` 是应用私有存储上的普通目录，不是 tmpfs，而且被所有容器共用；放在那里会跨容器串文件，还要额外做按容器命名和残留清理。
  - `%TEMP%` 会随用户或进程环境变化，`Z:` 依赖 Wine 的盘符映射且可能被用户改掉；内部 IPC 需要固定、应用私有、按前缀隔离的入口。
  - 这些文件是宿主创建的命名文件映射，不是 POSIX `shm_open` / `/dev/shm`。unixlib 消费方（`nsiproxy` / MangoHud）另有 `WINFUSION_NET_SHM` / `WINFUSION_HUD_SHM` 绝对路径，PE 侧走 `C:\winfusion\...`，两条入口指向同一个文件。
- `hud.shm` 是例外：只有 MangoHud（unix 侧）读写，不要求 PE 通过 `C:\winfusion` 打开，所以放在 rootfs 的 `usr/tmp/hud.shm`（应用自己的 tmp，宿主通过 `WINFUSION_HUD_SHM` 下发绝对路径）。启动前和收尾时由 `Launcher` 清理，不要为了统一路径把它挪回前缀。
- 桌面壳由容器侧 `winfusionhelper.exe` 起：`/daemon [/killservices] /exec wfm.exe`。`explorer.exe /desktop=shell,...` 只负责建虚拟桌面，命令行上不带任何程序（`manage_desktop` 没有 cmdline 时照样跑消息循环，桌面照常在）。
- `/exec` 必须放在**最后一位**：helper 把后面剩下的一整段原样交给 `CreateProcessW`，写在它后面的开关都会被当成目标程序的参数。
- `/daemon` 把桌面拉住靠的是**四条**在册线程（主线程 + 三条 hold 线程），不是一条。wineserver 的判据是 `desktop->users == 桌面窗口属主的 running_threads`，而 explorer 自己的两条 Wayland 驱动线程留在 Default 上不计入 `users`；只挂一条时，wfm 退出过程中这条等式会成立，1 秒关桌面定时器随之启动。改动 helper 的桌面逻辑时不要把这几个 hold 线程删掉（wine 侧见 `hold_thread()` 的注释）。
- `installWfm` 每次启动都覆盖复制：wfm 是随应用更新的桌面壳，只在缺失时复制会让旧版本一直留在容器里，而且从外面看不出为什么换了没生效。
- 这两个开关都在 wine 侧 `winfusionhelper` 里（`wine-gura/patches/winfusion/winfusion-winfusionhelper.patch`），应用侧只负责传参。
- **helper 的 stdout/stderr 就是整个容器的输出**：wfm 由 helper 拉起，游戏又从 wfm 起，孙进程直接继承这条管道。往 `wineLog` 里写的时候不能只接主 shell（`startShell`）那条 —— 只接主 shell 的话日志里只有启动横幅和 wineboot，游戏跑起来之后一片空白，而同一批输出在 logcat 里是完整的。开关打开时才写，与主 shell 走 `/dev/null` 的语义对齐。

### 5.9 进程内合成器的跨轮状态（强制标准）

合成器跑在 app 进程里，每个容器一份：`Launcher#startWeston()` 里 `new Weston()`，容器退出时 `weston_compositor_destroy()` + `wl_display_destroy()`。libweston 里的文件级 static（`cursor-shape.c` 的 `default_restore_timer`、`current_cursor`、`seat_created_listener` 与各 device 的动画定时器）**不会随 compositor 自动失效**，下一轮启动时仍指向上一轮已释放的 event loop 与 pointer。

- 凡是 libweston 里持有 `wl_event_source` / `wl_signal` 监听、或缓存了 **pointer / view / surface 指针**的 static 状态，都必须在 compositor 的 destroy listener 里清掉。
- 定时器用 `wl_event_source_remove()` 摘掉再置 NULL。这个时机是安全的：`weston_compositor_destroy()` 在 `wl_display_destroy()` 之前（见 `winfusion/src/wayland/weston.c`），loop 还活着。**不要**只在 `wl_resource` 的 destroy 里清 —— 那是客户端断开时，可能晚于 compositor。
- 链表容器在下一轮 enable 时用 `wl_list_init()` 重建，缓存指针置 NULL（`current_cursor.valid = false`）。
- 漏一条的表现：第一次启动正常，第二次启动容器后一销毁窗口就 SIGSEGV，而崩溃栈落在看着毫不相干的 focus 逻辑里（`weston_surface_unmap` → `weston_pointer_clear_focus` → `weston_pointer_set_focus` → `focus_signal` → 定时器）。

## 7. UI

- UI需要遵守MD3设计
- 大部分情况都要考虑w600dp布局，尽可能在layout的xml中实现
- 不要过度依赖```?attr```主题色导致UI颜色混乱
- 需要考虑横竖屏的切换逻辑
- 页面切换有基础的平移动画（动画速度为300ms）
- **对话框内的操作菜单不要用 `PopupMenu` 的二级子菜单**（`menu.addSubMenu`）：子菜单是叠在主弹出菜单之上的另一个 panel 窗口，在 `DialogFragment` 这种独立窗口里展开时会被对话框自己压住，点了看不到选项。多选项一律改成 `MaterialAlertDialogBuilder.setSingleChoiceItems` / `setItems` 的独立面板，和 `showAffinityDialog` 同款。
- **列表型 / 内容型对话框不要用 `setPositiveButton` / `setNegativeButton`**：MD3 的按钮栏左右各留一大块 padding、按钮还有最小宽度，为「新任务」「取消」两个词要占掉五十多 dp，等于白扔掉一行列表；而且它和内容区同在一个垂直 `LinearLayout` 里，内容区一旦撑满高度就会把它挤成 0 高。做法照 `dialog_task_manager.xml`：`setView()` 只挂视图，操作按钮自己在根布局底部放一排（`MaterialButton` + `Widget.Material3.Button.TextButton`，44dp 高、`insetTop/Bottom=0dp`、`minWidth=52dp`、15sp，`gravity=end`）。只有「是/否」确认框这类纯提示才用标准按钮栏。
- **对话框标题用 `textAppearanceTitleSmall` + 22dp 图标**（同 `dialog_task_manager.xml`），不要用 `HeadlineSmall`；一行能放下的次要信息（计数、状态）并到标题行右侧，不要为它单开一行；操作按钮也放标题行右侧。对话框纵向空间极其有限，省下的每一行都是白给的列表行。
- **底部悬浮工具条盖在列表上时，列表必须留出可滚动的底部空白**：`android:clipToPadding="false"` + `android:paddingBottom="@dimen/floating_toolbar_clearance"`（数值 = 工具条自身高度 + 16dp 呼吸，见 `fragment_container_properties.xml`）。只加 padding 不关 `clipToPadding` 会被裁掉，最后一行照样被工具条压住、点不到。
- **随滚隐藏不要用 `HideViewOnScrollBehavior`**：它只在列表滚到边缘、产生「消费不掉」的滚动量时才触发 —— 正常滑到底时工具条还压着最后一项，得再滑一下才收；页面切走再回来之后彻底不触发。按滚动方向自己用 `translationY` 滑出 / 滑回（`ContainerPropertiesFragment.setupFloatingToolbarAutoHide()`），并在视图重建时把状态标记与位移归零（Fragment 实例会被复用，留着上次的 `true` 会把第一次下滑吃掉）。

### 7.1 对话框尺寸适配（强制标准）

对话框的尺寸只有一条正确路径：**窗口定死尺寸 + 内容填满窗口**。只改布局没有用 —— `setView()` 的自定义视图被 AlertController 塞进几层 `wrap_content` 的 `FrameLayout`，而窗口本身是 `WRAP_CONTENT`，整条链只拿到 `AT_MOST`，`0dp + weight` 会被量成 0 高、`match_parent` 会退化成内容高度，结果就是一个小对话框浮在屏幕中间，上下各一大片空白。

**强制要求：**

- 用 `setView()` 的对话框，必须在 `onStart()` 里调用
  `DialogSizeUtils.fitToScreen(dialog, binding.getRoot())`。它做三件事：把窗口设成屏宽的 94% × 屏高的 92%；把自定义视图到 `android.R.id.content` 之间的每一层高度改成 `MATCH_PARENT`；布局完成后按实测可用高度给自定义视图定高（`customPanel` 套在 `ScrollView` 里，只靠 `match_parent` / `weight` 一定撑不满，必须补这一步）。
- 宽度按内容类型选，用三参数重载传比例：以文本为主的（日志）用默认 0.94；列表型每行只有「图标 + 名字 + 一行详情」，撑满后右侧一大片空白，用 0.84 左右（`TaskManagerDialogFragment.WIDTH_RATIO`）。高度一律 0.92。
- 内容根布局写 `layout_height="match_parent"`，唯一可伸缩的区域（列表容器、日志 ScrollView）写 `layout_height="0dp"` + `layout_weight="1"`。**不要**在各对话框里自己按屏幕比例算像素高度再 `setLayoutParams` —— 算出来的值总是比真实可用高度小一截，剩下的就是白边；要定高就交给工具类用实测值。
- 用过 `DialogSizeUtils.fitToScreen()` 的对话框**禁止**再调用 `setPositiveButton` / `setNegativeButton`，否则按钮栏被挤成 0 高。
- 不撑满窗口的对话框（`LaunchProgressDialogFragment` 宽度 45%、`EnvironmentProgressDialogFragment` 宽度 85%、各种输入框、`SettingDetailDialogFragment` 这类短文本弹窗）保持各自原有的尺寸策略，不要套用上面这套。
- 布局里禁止硬编码大块高度（`layout_height="360dp"` 这类），确需上限用 `android:maxHeight`。
- **一行文本要按最坏情况估算宽度**：`fitToScreen()` 之后的内容宽 = 屏宽 × 0.94 − 左右 padding，360dp 屏上通常只有 260dp 上下。多词条拼一行的状态条（`· ` 分隔的那种）必须先估最坏文案（中文 + 满配数值），放不下就**按语义固定分行**，不要靠 `ellipsize` 让它自己去截 —— 截掉的往往是排在最后的那个最有用的数字。
- 图标部分必要情况下考虑深色/浅色主题适配

**工具类位置：** `com.winfusion.utils.DialogSizeUtils`

### 7.2 设置页（SettingAdapter 体系）

- **分节**：一个页面超过一屏就该分节。分组标题用 `LabelModel`（每页一组：`LabelDebugLogging` / `LabelDebugTools` / `LabelDebugMaintenance` 这类），标题文字用 `textAppearanceLabelLarge` + `?attr/colorOnSurfaceVariant`。标题行**本身不是卡片**，夹在两块卡片之间，靠卡片圆角收口分组 —— **不要**给它加分割线（做法与理由见 §7.3）。
- **分组标题与条目顺序无关**：页面里有哪些行由 `GroupModel.getChildrenKeys()` 决定，标题只是其中一个占位项，必须也出现在 `childrenKeys` 里。动态页（图形页那种按驱动类型重建的）由 `childrenKeysProvider` 返回，标题键要一起算进数组长度。
- **总开关与置灰**：一组设置由某个开关统管时，用 `BaseModel.setDisabled(boolean)` 而不是隐藏 —— 隐藏会让人以为设置被清掉，置灰保留值。开关一侧用 `SwitchModel.setAfterValueChange(Runnable)` 在同一帧里重算（`setValue` 与 `resetToDefault` 都会触发）；列表一侧靠 `SettingAdapter` 在开关点击后 `notifyAllItemsChanged()` 重绑。禁用态渲染在 `CommonViewHolder.bind()`：`alpha=0.38` 加在卡内的内容容器 `layout_content` 上，**不要加在卡片根视图上**（卡片底色跟着淡就分不清「被禁用」还是「卡片画错了」，而且重绑的变更动画结束时会把根视图 alpha 设回 1，禁用态会时有时无）；同时摘掉点击/长按、`switchWidget.setEnabled(false)`。子控件（chip、清空按钮、行尾按钮）各自也要断掉交互，`super.bind()` 管不到它们。
- **重绑要走带 payload 的 notify**：`notifyAllItemsChanged()` 用 `notifyItemRangeChanged(0, count, PAYLOAD_REBIND)`。不带 payload 时 RecyclerView 会给每行跑变更动画（整屏闪一下），动画结束还会把行上的 alpha 重置成 1。带非空 payload 时 `canReuseUpdatedViewHolder` 返回 true，视图原地重绑、不跑动画。
- **多选项的就地删除**：`MultiSelectModel` 选中具体值时，`CommonSavableViewHolder` 把每一项渲染成一枚可关闭 chip（`list_item_setting_chip.xml`，`Widget.Material3.Chip.Input` + `closeIconVisible`）。样式必须写在布局的 `style` 上，**不能**用 `ContextThemeWrapper(ctx, styleRes)`：Chip 是按主题属性 `chipStyle` 取默认样式的，把 style 当主题传进去那个属性并不存在，最后会落到 Assist。删到空要写回 `MultiSelectModel.VALUE_DEFAULT`（`-all`），与对话框里点 `-all` 同状态。
- **chip 关闭图标的无障碍文案走代码**：material 1.14.0 只有 `Chip.setCloseIconContentDescription(CharSequence)`，**没有** `closeIconContentDescription` 这个 XML 属性；写成 `app:closeIconContentDescription` 会让 `processDebugResources` 报 `attribute ... not found`。默认文案来自 `string mtrl_chip_close_icon_content_description`。
- **chip 必须显式 `android:checkable="false"`**：`Widget.Material3.Chip.Input` 的 style 第一条就是 `<item name="android:checkable">true</item>`（MD3 的 input chip 定义上可选中）。不关掉的话点 chip 主体会切到选中态、右侧冒出 `ic_m3_chip_checked_circle` 圆形勾，看着像第二套多选，实际没有任何后续操作。这类「展示已选值」的 chip 只该有叉是热区；主体点击要么不响应，要么转成 `viewHolderCallback.onItemClick(position)`（等同点整行打开多选对话框），别让它自己切状态。
- **`+all` / `-all` 不做 chip**：它们是单个占位值，逐项删掉没有语义，继续走一行文字。
- **容器属性页（`ContainerPropertiesFragment` 的根列表）按类型分流点击**：`GroupModel` → 进该组的设置页；`ActionModel` → 就地执行；直接改一项设置的行（`SingleChoiceModel` / `TextModel`）→ 就地弹它的编辑框（`showModelDialog`）。**不要**把这些行退回「进入设置根页」：那样点一次只是换到另一个界面里的同一条目，得再点一次才改得动 —— 同一件事挂两套界面，白多一跳（「服务档位」就是这么被报上来的）。
- **改完值必须重绑列表，不能只落盘**：根级改值行的当前值画在详情位上，而详情是 `ContainerPropertyViewHolder.bind()` 里向模型现场求值的。`onModelChanged()` 里只 `saveConfig()` + 刷 chip，界面还停在旧值上，得退出页面再进来（视图重建）才刷新 —— 「服务档位」切完档位名不变就是这个原因。统一收口在 `ContainerPropertiesFragment#onModelChanged()` 末尾的 `adapter.notifyAllItemsChanged()`（`BaseListAdapter` 提供，写法与 §7.2 那条 payload notify 相同）。**新增任何「原地改值」入口都接到 `onModelChanged()`**，不要各自去重跑 `setupModelList()` 重建整个列表：那会整屏重来一遍、丢掉滚动位置，原地重绑已经足够。

### 7.3 设置列表的卡片与分组（强制标准）

设置页、设置入口页、关于页共用一套「每行一张卡片」的画法，分组靠卡片圆角收口而不是分割线（MD3 expressive 的 segmented list 就是这个形状：条目是分段容器，段与段之间由 subheader 分开，不画线）。

- **行的根节点必须是 `MaterialCardView`**（`list_item_settings_common.xml` / `item_about_row.xml`），套 `@style/WinfusionTheme.CardView.ListItem`：`colorSurfaceContainerLow` 底色、0 阴影、左右 8dp 外边距、上下 1dp 细缝。行与行靠底色与细缝区分，**不要**再加分隔线。
- **圆角只在 `CardGroupDecoration` 里算**：外侧两角 `R.dimen.radius_card_outer`（24dp）、组内相邻两角 `R.dimen.radius_card_inner`（4dp），逐行写 `ShapeAppearanceModel`。`SettingsFragment` 传的是「相邻行是不是分组标题」的判定（`adapter.getItemViewType(position) == SettingAdapter.VIEW_TYPE_LABEL`），入口页 / 关于页整列一组时用显式区间构造器。
- **禁止在卡片上用 `cardCornerRadius`**：`MaterialCardViewHelper.setCornerRadius()` 会把四角统一覆盖并改写 `ShapeAppearanceModel`，装饰器算出来的逐角圆角全失效。样式里的 `shapeAppearance` 只是兜底值。
- **分组标题行不是卡片**：`list_item_settings_label.xml` 是单个 `MaterialTextView`，左右内边距 24dp（= 卡片 8dp 外边距 + 行 16dp 内边距，文字与卡内标题对齐）、上 20dp、下 8dp；`LabelLarge` + `onSurfaceVariant`，单行截断，不开 marquee。每一块（**含第一块**）都带标题：标题只负责说明这一块是什么，不需要线也不需要卡底色。整列一组、又没有分节的页面（设置入口页、关于页）不放标题。
- **分组顺序按「动到文件系统的放最下面」**：调试页是 日志 → 工具 → 维护，维护那组全是重装 / 导入这类动作，放底部防误触。
- **长说明进详情，列表只留一句**：`BaseModel.setDetailId(int)` 非 0 时标题右侧出现详情入口（`layout_detail`，32dp 触控区包 18dp 图标），点开由 `SettingDetailDialogFragment` 显示全文；`setDescription(int)` 只写「用户需要知道的后果」，注册表路径、取值编码这类实现细节进 detail。description 为空串时该行隐藏描述行（`CommonViewHolder` 已按长度判断）。
- **默认值不要替用户做干预**：伪装类（`ContainerGraphicsGpuSpoof` / `ContainerGraphicsDxvkGpuSpoof`）这类「改变程序看到的环境」的开关默认关闭，由用户显式打开；新增同类开关照此办理。已保存的值不受默认值改动影响。
- **从行里找 Activity 不要直接强转**：行的 `Context` 可能是 `ContextThemeWrapper`，用 `UiUtils.findActivity()` 沿 Context 链找宿主，再判断 `instanceof FragmentActivity`。

### 7.4 容器界面的悬浮球

- 布局是 `activity_wine.xml` 里的 `layout_ball`：竖排「键盘 / 暂停 / 主球」，容器用 `layout_constraintBottom_toBottomOf` **贴底锚定**而不是上下居中 —— 展开时容器向上长，主球位置才不动，收起时也不会整颗球往下跳
- 拖动与点击在 `BallDragListener` 里按 `TouchSlop` 区分：位移超过阈值算拖动（拖动前先 `collapseBall()`，否则可拖范围随高度变化），否则抬起时算点击去展开/收起
- 开关与位置存在 `launcher_state`（`floating_ball_enabled` / `floating_ball_translation_x|y`），位置只在球**第一次真正可见、布局完成之后**恢复：`GONE` 的视图宽高为 0，那时算出来的可拖范围会把负偏移截成 0
- 显示条件是「开关打开 且 容器已启动」（`updateBallVisibility`），与暂停入口同一个理由：启动阶段暴露它会把 `wineboot` 停住
- 拖动范围要在顶部留出展开高度（两个按钮 + 间距，`BALL_EXPAND_HEIGHT_DP`），否则球拖到最上面时展开的两个按钮会顶出画面点不到
- 屏幕尺寸变化（`onConfigurationChanged`）后要重新夹一次位置，否则原来那只球可能落在画面外

### 7.5 高频日志 / 长文本渲染（强制标准）

容器日志、解码自检输出这类「每秒可能上万行」的实时文本，渲染成本必须**只跟可见行成正比，跟总量无关**。历史上两次卡死闪退都是同一个反模式：把成百上千行塞进**单个 TextView**，每次 `append()` / `setText()` 都对整串文本重新测量布局（`textIsSelectable` 还会让它用更重的 Editable），行数越多每次刷新越慢，高峰时主线程被渲染占满，触摸事件排不上 → 卡死 → ANR → 闪退回主界面。

- **禁止**用单个 TextView 累积渲染长日志 / 高频文本。一律用 **RecyclerView 虚拟化**：只绑定可见的几十行，追加走 `notifyItemRangeInserted`、裁头走 `notifyItemRangeRemoved`，批次再大成本也恒定。
- 日志行渲染复用 `com.winfusion.feature.launcher.log.LogLineAdapter`（monospace 单行 + 按类别底色 + 有界缓冲裁头保尾）。容器日志弹窗 `LogDialogFragment` 与解码自检弹窗 `GstLiveOutputDialogFragment` 都用它；新增同类弹窗照抄，不要各自再拼 TextView。
- **后台→主线程要成批节流**：逐行回调先把行入队（`pendingLines` + `pendingLock`），每个主线程消息周期只刷一批（`flushPosted` 保证同一时刻最多一个刷新任务），一次 `notifyItemRangeInserted` 上屏。**不要每行 post 一个 Runnable** —— 上万条消息会把主线程队列堆爆。参照 `LogDialogFragment.flushPendingLines()`。
- **轮询式刷新**（`GstLiveOutputDialogFragment` 按固定间隔比对行数）也不能 `setText` 全量重建，换成 `adapter.replaceAll(tail)`；「是否跟随底部」用 `LinearLayoutManager.findLastVisibleItemPosition()` 判断，别再去量 ScrollView 的 `content.getHeight()`。
- 高频插入的列表设 `setItemAnimator(null)`（逐项动画在高峰会堆积）与 `setHasFixedSize(true)`（列表区域尺寸不随内容增减变化）。
- 判据：任何「行数越多、每次刷新越慢」的实现都是错的。空状态提示用叠在列表上的独立 TextView（`text_empty_hint`），不要往日志文本里掺说明行。
- 取舍：按行渲染后不再支持整段 `textIsSelectable` 的跨行选择，复制全文走「导出」按钮 / 剪贴板（`TextUtils.copyTextToClipboard`）。需要单行复制再单独加，不要为了选择回退到单 TextView。

### 7.6 界面文案（强制标准）

界面文案是给用户看的说明，不是开发笔记、提交信息或代码注释。标题、描述、详情、选项、按钮、确认框、Toast、错误原因、空状态都按本节执行，包括直接展示给用户的异常文案。

- **三层分工**：
  - 标题：简洁的名词或动词短语，不加句末标点；同一动作全项目使用同一种叫法。
  - 描述：用一句话说明用途或结果，通常不超过 40 个汉字。不写实现细节、内部路径、配置项、开发过程或历史兼容说明，也不得重复标题。
  - 详情：说明选项差异、适用场景、生效时机、副作用与恢复方式，可按条目分段；技术信息只在用户理解或排查确实需要时保留。
- **口吻**：使用中性、直接的用户语言，不使用口语、吐槽、拟人化表达或开发笔记式叙述；描述必须有信息量，不能只复述标题。
- **用词**：同一概念全项目只使用一种叫法，不得混用同义词；修改术语时，资源、选项、Toast 和报错在同一处改完。
- **选项和按钮**：直接说明用户选择后的结果，不得把原始值、环境变量名或实现机制当作选项名。
- **确认、错误与状态**：确认框用「是否……」并写清后果；面向用户的操作错误统一以「无法」引出；进度、完成和空状态使用固定句式，不重复陈述失败原因。
- **排版**：中文与英文、数字之间留一个空格；中文文案使用全角标点和中文引号，不得出现 ASCII 括号或引号；标识符、路径、命令行参数保持原样。
- **术语大小写**：同一术语全项目保持相同大小写；仅作为命令、路径或上游模块名引用时，按原始写法保留。
- **资源和同步**：用户可见文案放 `values/strings.xml` 与 `values-zh/strings.xml`，两份同步修改，不因改文案改键名；新增文案不得写死在 Java 或布局里。`<string>` 正文写成单行，换行用 `\n` 转义。
- **长度和换行**：按 360dp 窄屏的最坏情况估算，卡片描述优先一行说清；长说明放入详情，不依赖 ellipsis 截断关键信息，也避免换行后只剩孤立词语造成误读。
- **提交前自查**：中英文资源是否成对、间距与标点是否统一、标题与描述是否重复、错误句式是否一致、是否新增了写死的中文。旧问题另行报告。

## 6. Git 管理

- 提交描述按照历史提交规律进行：格式为 `模块: 概要`，如 `ui: xxx`、`log: xxx`、`env: xxx`、`debug: xxx`
- 内置组件更新按以下顺序进行：先将压缩包上传至 wfp 仓库，再更新本仓库的内置清单（`gradle/bundles.json`），之后方可提交内置组件更新。
- 内置组件（`content:`）更新提交的信息格式：
  - 标题：`content: 内置组件更新 <组件名>`（例如 `content: 内置组件更新 rootfs`、`content: 内置组件更新 wine`）；更新组件超过三个时，标题统一为 `content: 更新内置组件`。
  - 正文第一行：`替换的压缩包：` 后按文件名逐项列出本次替换的压缩包，以 `、` 分隔。
  - 正文第二行：`更新内容`。
  - 正文其余部分：仅列出更新内容，每条一行，以 `- ` 开头。
  - 提交信息不包含上述内容之外的文字，不写其他说明或验证记录。
- 未经允许不要篡改分支历史
- 未经允许不要提交
