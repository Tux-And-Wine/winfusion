# WFP 组件包格式

本文根据当前应用源码整理，说明 WFP 包的归档结构、`info.json` 字段、各类型载荷布局，以及安装、解压、切换和删除时应用的实际行为。

对应的主要源码：

- `app/src/main/java/com/winfusion/core/wfp/WfpParser.java`：`info.json` 解析与校验
- `app/src/main/java/com/winfusion/core/wfp/WfpType.java`：类型定义
- `app/src/main/java/com/winfusion/feature/manager/ContentManager.java`：导入、存储、解压、清理、卸载
- `app/src/main/java/com/winfusion/core/compression/TarCompressor.java`：归档解压规则
- `app/src/main/java/com/winfusion/feature/launcher/` 下的各 `Configure` 与 `WineBinaryUtils`：各类型产物的实际读取方式

## 1. 什么是 WFP

WFP 是用户自行导入的组件包，用于替换或补充随 APK 打包的内置组件。一个 WFP 包对应一个组件版本，可承载以下类型：

| 类型 | 用途 |
| --- | --- |
| `wine` | Wine 本体（x86_64 或 ARM64EC） |
| `box64` | x86_64 Wine 的指令翻译层 |
| `wowbox64` | ARM64EC 下的 32 位（wow64）后端增量包 |
| `box64ec` | ARM64EC 下的 64 位（x86-64）后端增量包 |
| `fex` | ARM64EC 下的 FEX 转译器 |
| `dxvk` | DirectX 8-11 封装 |
| `vkd3d` | DirectX 12 封装 |
| `mesa` | Mesa 图形驱动包（turnip + zink 等） |

WFP 不是一种新的压缩格式：包本身是一个 tar 归档（可再压缩），只是文件扩展名约定为 `.wfp`，并在归档根目录放一个 `info.json` 描述元数据。

## 2. 归档格式

应用按文件内容判断归档类型（`ArchiveTypeDetector`），支持：

| 归档 | 说明 |
| --- | --- |
| tar | 未压缩 tar，按头部 `ustar` 魔数识别 |
| tar.xz | xz 压缩的 tar |
| tar.zst | zstd 压缩的 tar |
| tar.gz | gzip 压缩的 tar |

注意：

- 扩展名不参与格式判断。入库时应用会把归档统一改名为 `package.wfp`，因此源文件怎么命名都不影响后续解压；压缩方式可以任选上面四种。
- 导入入口按后缀放行 `.wfp`、`.tar.xz`、`.tar.zst`、`.tar.gz`；未压缩的 tar 不在放行列表里，但它同样可以命名为 `.wfp` 后导入。建议始终使用 `.wfp` 后缀。
- ZIP 不是 WFP 支持的格式。导入入口里出现的 `.zip` 是给 adrenotools 驱动包用的，不是 WFP。
- `info.json` 必须位于归档根目录。放在一层顶层目录里（如 `mypkg/info.json`）会导致导入失败。
- 载荷路径同样相对归档根目录，不要额外套一层目录。

### 2.1 解压时的路径处理

`TarCompressor.extract()` 对所有包统一做以下处理：

- 去掉条目名开头的 `./`。
- 如果条目以 `data/data/<包名>/files/rootfs/` 开头，会剥掉这一段前缀。这是为导入 rootfs 包准备的兼容逻辑，WFP 载荷应直接使用普通相对路径，避免命中它。
- 越过目标目录的路径（`../` 等）会被跳过，不会写到目标目录之外。
- 目录条目一律不落地，空目录不会创建。需要目录存在时，请在包内放一个文件，让它随文件被自动创建。
- 普通文件解压后权限统一设为 `0755`，与 tar 内记录的权限无关。
- 符号链接会按链接目标原样创建，支持相对链接。

## 3. info.json

### 3.1 字段

| 字段 | 必填 | 类型 | 说明 |
| --- | --- | --- | --- |
| `type` | 是 | 字符串 | 组件类型，取值见上表；大小写敏感 |
| `name` | 是 | 字符串 | 包标识，同时作为安装目录名和写进容器配置的版本值 |
| `arch` | 否 | 字符串 | 仅 `wine` 类型有意义，取值 `arm64ec` 或 `x86_64` |
| `by` | 否 | 字符串 | 作者，详情弹窗展示 |
| `url` | 否 | 字符串 | 来源链接，详情弹窗展示 |
| `details` | 否 | 字符串 | 说明文字，详情弹窗展示 |

其他字段会被忽略。文件必须是 UTF-8 编码的 JSON 对象；可选字段如果出现，值也必须是字符串，否则解析失败。

示例：

```json
{
  "type": "wine",
  "name": "wine-10.10_arm64ec-custom",
  "arch": "arm64ec",
  "by": "someone",
  "url": "https://example.com/pkg",
  "details": "Custom Wine build."
}
```

### 3.2 name 的约束

`WfpParser` 会拒绝以下名称：

- 空字符串
- 含 `/` 或 `\`
- 含 `..`

名称会被直接当作目录名，并写进容器/快捷方式配置作为版本标识。因此：

- 建议只使用字母、数字、点、下划线和连字符，例如 `wine-10.10_arm64ec`、`mesa-26.2.0-custom`。
- 同一类型下名称不能重复（安装时检查包目录中是否已有 `info.json`）。
- `wine` 类型还会拒绝与内置 Wine 版本目录重名的包（内置版本位于 `rootfs/opt/wine/<版本>`）。
- 名称也是配置里保存的值，改动名称等于换了一个组件版本。
- 应用没有原地升级机制：同名包再次导入会报“已存在”。要更新，需要先卸载旧包，或使用新名称。

### 3.3 arch

仅 `wine` 类型读取。应用在启动时会优先读取 Wine 二进制的 ELF 头判断架构：

- ELF 为 `aarch64`：ARM64EC Wine，原生运行，不需要 box64。
- ELF 为 `x86_64`：交给 box64 运行。

`arch` 字段只在这份二进制还不存在或读不出架构时作为兜底。只有值为 `arm64ec` 时会被当作 ARM64EC，其他值（包括缺失）都按 x86_64 处理，因此 x86_64 的 Wine 包必须准备 box64。

## 4. 各类型载荷布局

归档根目录 = `info.json` + 下表中的载荷根目录内容。

| type | 载荷根目录内容 | 解压到 |
| --- | --- | --- |
| `wine` | Wine home 本体 | `rootfs/opt/wine/<name>` |
| `box64` | `box64` 可执行文件 | `contents/wfp/box64/<name>` |
| `wowbox64` | `system32/wowbox64.dll` | `contents/wfp/wowbox64/<name>` |
| `box64ec` | `system32/box64ec.dll` | `contents/wfp/box64ec/<name>` |
| `fex` | `system32/libarm64ecfex.dll`、`system32/libwow64fex.dll` | `contents/wfp/fex/<name>` |
| `dxvk` | `system32/*.dll`、`syswow64/*.dll` | `contents/wfp/dxvk/<name>`，之后覆盖前缀 |
| `vkd3d` | `system32/*.dll`、`syswow64/*.dll` | `contents/wfp/vkd3d/<name>`，之后覆盖前缀 |
| `mesa` | `mesa/` 目录树 | `contents/wfp/mesa/<name>/mesa` |

### 4.1 wine

载荷根目录就是 Wine home，应用会在其中按以下顺序查找可执行文件：

```text
bin/wine
lib/wine/aarch64-unix/wine
lib/wine/x86_64-unix/wine
```

推荐的目录结构：

```text
info.json
bin/wine
bin/wineserver
lib/wine/aarch64-unix/...      # ARM64EC 的 unix 侧
lib/wine/x86_64-unix/...       # x86_64 的 unix 侧
lib/wine/aarch64-windows/...   # ARM64EC 的 64 位 PE 模块
lib/wine/x86_64-windows/...    # x86_64 的 64 位 PE 模块
lib/wine/i386-windows/...      # 32 位 PE 模块
```

按包的实际架构提供对应的 `aarch64-unix` 或 `x86_64-unix`，以及对应的 `aarch64-windows` 或 `x86_64-windows`。

约束：

- `bin/wine` 是首选入口；只有 `lib/wine/<arch>-unix/wine` 的老式布局也能被找到。
- `bin/wineserver` 是首选；缺失时会尝试 Wine 二进制同目录下的 `wineserver`。
- 64 位 PE 模块目录必须与二进制真实架构匹配：ARM64EC 用 `aarch64-windows`，x86_64 用 `x86_64-windows`；32 位固定 `i386-windows`。选择 Wine 自带 DirectX 实现、注入 FEX/wowbox64 DLL 时都依赖这些目录。
- 解压时归档里的 `info.json` 也会被解到 Wine home；这是正常结果，不需要在包内额外处理。

### 4.2 box64

载荷根目录必须直接包含名为 `box64` 的可执行文件：

```text
info.json
box64
```

启动时 `Box64Configure` 取 `<包目录>/box64`，不存在会报 “Box64 binary is not found”。box64 只在 x86_64 Wine 下使用。

### 4.3 wowbox64

```text
info.json
system32/wowbox64.dll
```

只在容器选择 ARM64EC Wine 且 32 位后端（HODLL）选择 wowbox64 时使用。应用把该 DLL 复制到：

- Wine 本体：`lib/wine/aarch64-windows/` 与 `lib/wine/i386-windows/`
- Wine 前缀（已初始化时）：`drive_c/windows/system32/` 与 `syswow64/`

### 4.4 box64ec

```text
info.json
system32/box64ec.dll
```

只在容器 64 位后端（`HODLL64`）选择 box64ec 时使用。应用把该 DLL 复制到 Wine 本体的
`lib/wine/aarch64-windows/`，前缀已初始化时同时写入 `drive_c/windows/system32/`
（box64ec 是 64 位模块，32 位目录不需要）。FEX 是默认的 64 位后端，box64ec 是可选值；
选择 box64ec 后包缺失时启动直接报错，不会静默回落到 FEX。

### 4.5 fex

```text
info.json
system32/libarm64ecfex.dll
system32/libwow64fex.dll
```

只在 ARM64EC Wine 下使用。应用把 DLL 复制到 Wine 本体的 `lib/wine/aarch64-windows/` 与 `lib/wine/i386-windows/`，前缀已初始化时同时写入 `system32/` 与 `syswow64/`。

- `libarm64ecfex.dll` 是 ARM64EC 的 64 位转译器，恒定需要。
- `libwow64fex.dll` 用于 32 位程序；当 HODLL 选择 wowbox64 时不会复制它。

### 4.6 dxvk / vkd3d

载荷根目录是 `drive_c/windows` 的内容：

```text
info.json
system32/d3d11.dll
system32/dxgi.dll
...
syswow64/d3d11.dll
syswow64/dxgi.dll
...
```

应用在启动时把整包解压覆盖到容器的 `drive_c/windows`，解压后删除混入的 `info.json`。

应用管理的 DLL 列表来自 `app/src/main/assets/builtin/wineprefix/wine_dll_overrides.json`：

- DXVK：`d3d8`、`d3d9`、`d3d10`、`d3d10_1`、`d3d10core`、`d3d11`、`dxgi`
- VKD3D：`d3d12`、`d3d12core`

缺少某个 DLL 不会导致解压失败，但对应用会回落到 Wine 内置实现。

DXVK 不提供 `ddraw.dll`，DirectDraw 与 Direct3D 7 及更早版本由容器设置里的
「DirectDraw 封装」单独管理（`wined3d` / `cnc-ddraw` / `d7vk`），不随 DXVK 包切换。

### 4.7 mesa

载荷根目录必须包含一个名为 `mesa` 的目录：

```text
info.json
mesa/lib/...
mesa/lib/dri/...
mesa/share/vulkan/icd.d/freedreno_icd.aarch64.json
```

选用该包时，应用把 `rootfs/opt/mesa` 软链接到 `<包目录>/mesa`，启动时按以下路径取用：

- `mesa/lib`：`LD_LIBRARY_PATH`
- `mesa/lib/dri`：`LIBGL_DRIVERS_PATH`
- `mesa/share/vulkan/icd.d/freedreno_icd.aarch64.json`：`VK_ICD_FILENAMES`

`mesa/` 目录缺失会报 “Graphics driver has no mesa tree”。Mesa 包只在容器的驱动类型为 Mesa 时参与启动；驱动类型为 Wrapper 时使用 rootfs 自带的 Mesa。

## 5. 安装、存储与生命周期

### 5.1 导入

导入入口接受 `.wfp`、`.tar.xz`、`.tar.zst`、`.tar.gz` 后缀（`.zip` 走 adrenotools 驱动流程）。实际流程：

1. 按内容识别归档类型。
2. 从归档中只取出 `info.json` 并解析；缺失或格式错误时导入失败。
3. 检查同名包是否已存在。
4. 把整个归档复制到缓存目录。
5. 弹出确认框，确认后把归档（统一命名为 `package.wfp`）和 `info.json` 写入包目录；此时**不解压载荷**。

### 5.2 设备上的目录

```text
<filesDir>/
├── contents/
│   ├── wfp/
│   │   ├── <type>/
│   │   │   └── <name>/
│   │   │       ├── package.wfp
│   │   │       ├── info.json
│   │   │       └── <解压后的载荷>
│   ├── cache/                 # 导入/下载临时文件，成功或取消后清空
│   └── ...
└── rootfs/
    └── opt/wine/<name>/       # 仅 wine 类型，载荷解在这里
```

要点：

- 包目录（归档 + `info.json`）与载荷目录对大多数类型是同一个目录；只有 `wine` 的载荷落在 `rootfs/opt/wine/<name>`。
- 安装完成后，应用读元数据只读包目录里的 `info.json`，不再从归档里取。
- 已安装列表通过扫描 `contents/wfp/<type>/<name>/info.json` 生成。

### 5.3 何时解压

| 类型 | 触发时机 |
| --- | --- |
| `wine`、`box64`、`mesa` | 在组件页选中并确认时立即解压；切换会先清掉该类下不再使用的旧载荷 |
| `dxvk`、`vkd3d` | 选择时只写配置；容器启动时若当前生效版本与选择不一致，再解压到前缀 |
| `fex`、`wowbox64` | 选择时只写配置；ARM64EC 容器启动时按版本记录和 DLL 是否存在决定是否解压 |

解压前会清理该包目录中的旧载荷，只保留 `info.json` 和 `*.wfp`。

### 5.4 清理旧版本

在组件页切换版本时（走立即解压路径的类型），应用会清理同类型下不再被引用的包载荷：

- 当前选中的包：保留。
- 本次切换前的包：保留。
- 仍被其他容器/快捷方式引用的包：保留。
- 其余包：只删除解压产物，归档和 `info.json` 保留，之后仍可再次选中。

### 5.5 卸载

卸载只针对已安装的 WFP 包；内置组件不能卸载。卸载会删除包目录和它的载荷目录（Wine 包会一并删掉 `rootfs/opt/wine/<name>`）。

如果包标识正被任一容器或快捷方式引用，应用会拒绝卸载。检查的设置项包括：

- Wine 版本
- box64 版本
- FEX 版本
- wowbox64 版本
- DirectX 8-11 封装版本
- DirectX 12 封装版本
- Vulkan 驱动
- OpenGL 驱动

需要先把这些设置改走，才能卸载对应包。

## 6. 制作一个包

1. 准备载荷目录，把 `info.json` 放在根目录。
2. 从该目录打包，保证归档条目是相对路径：

```bash
cd payload-root
tar -cf ../demo.wfp info.json bin lib
# 或压缩
tar -cJf ../demo.wfp info.json bin lib      # xz
tar --zstd -cf ../demo.wfp info.json bin lib # zstd
tar -czf ../demo.wfp info.json bin lib       # gzip
```

3. 检查归档：

```bash
tar -tf demo.wfp
```

输出应是 `info.json`、`bin/...`、`lib/...` 这类相对路径，根目录直接看到 `info.json`。

4. 文件保留 `.wfp` 后缀再导入。

### 6.1 最小示例：box64

```text
demo-box64/
├── info.json
└── box64
```

```json
{
  "type": "box64",
  "name": "box64-0.4.3",
  "by": "someone"
}
```

```bash
cd demo-box64
tar -cf ../box64-0.4.3.wfp info.json box64
```

### 6.2 最小示例：mesa

```text
demo-mesa/
├── info.json
└── mesa/
    ├── lib/
    └── share/vulkan/icd.d/freedreno_icd.aarch64.json
```

```json
{
  "type": "mesa",
  "name": "mesa-26.2.0"
}
```

## 7. 远程组件目录

应用从固定地址拉取 JSON 清单（当前源码中是 `winfusion-packages` 仓库的 `contents.json`），格式为数组：

```json
[
  {
    "type": "wine",
    "name": "wine-10.10_arm64ec",
    "remoteUrl": "https://example.com/wine-10.10_arm64ec.wfp"
  }
]
```

字段：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `type` | 是 | 组件类型，用于列表筛选 |
| `name` | 是 | 列表显示名称 |
| `remoteUrl` | 是 | 归档下载地址 |

解析失败或字段缺失的条目会被跳过。`type` 无法识别时会落到 `Unknown`，仍可能出现在“全部”列表里，但安装时仍以包内 `info.json` 的 `type` 为准。清单里的 `name` 只用于列表显示，安装后的标识以包内 `info.json` 的 `name` 为准，两者不一致时列表标题会在安装后变化。建议清单里的 `type`、`name` 与包内 `info.json` 保持一致。

远程安装与本地导入走同一套校验和确认流程，只是归档来自下载。

## 8. 与内置组件的区别

内置组件随 APK 打包在 `app/src/main/assets/builtin/` 下，以 `.tzst` 形式存在，没有 `info.json`：

- `builtin/wine/<版本>.tzst`
- `builtin/box64/<版本>.tzst`
- `builtin/drivers/<版本>.tzst`（Mesa）
- `builtin/graphic/<版本>.tzst`（DXVK / VKD3D）
- `builtin/fex/<版本>.tzst`
- `builtin/wowbox64/<版本>.tzst`

内置版本列表在 `BuiltinManager#getCandidateVersions()` 中写死，不需要也不能通过 WFP 机制安装或卸载。内置条目和 WFP 包在设置页的同一张列表里出现，配置里保存的都是版本标识字符串；WFP 的版本标识就是 `info.json` 的 `name`。

## 9. 当前实现的约束与注意事项

以下行为来自当前源码，制作和分发包时应注意：

1. 归档在入库时统一改名为 `package.wfp`，源文件名只影响导入入口的后缀判断。旧版本按原文件名入库的包，会在下一次解压或清理前自动改名成 `package.wfp`。
2. 同名检查只按类型隔离；但卸载时的引用检查会拿包标识与所有设置项比较。跨类型重名可能导致两个包互相影响引用判断，建议所有 WFP 包使用全局唯一的名称。
3. 包内不要出现以 `.wfp` 结尾的载荷文件。`findWfpFile` 取包目录中第一个 `.wfp` 文件，载荷里的同名后缀文件可能被误认为归档。
4. 空目录会在解压时丢失，所有普通文件权限都是 `0755`；需要保留目录时请在包内放一个占位文件。
5. `wine`、`box64`、`mesa` 类型的包在选中时会立即解压；`dxvk`、`vkd3d`、`fex`、`wowbox64` 类型只在容器启动时按需解压。选中包后如果从未启动过容器，包目录里可能还没有载荷。
