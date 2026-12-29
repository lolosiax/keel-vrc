<div align="center">

<img src="assets/icons/keel-vrc.svg" width="112" alt="keel-vrc" />

# keel-vrc

**面向 VRChat / SteamVR 的 Keel 插件套件**

把悬浮面板、实时翻译、表情追踪与 VRCLS 字幕翻译做成独立的 `.keel` 插件：共享同一套 Gradle 构建、版本目录与发行流程，由 [Keel](https://gitee.com/lolosia/keel) 宿主动态加载，在 VR 中统一使用 [keel-xr](https://gitee.com/lolosia/keel-xr) 的声明式窗口、系统轮盘与输入法键盘。

中文 · [English](README.md)

[插件](#插件) · [截图](#截图) · [特性](#核心特性) · [环境要求](#环境要求) · [构建与运行](#构建与运行) · [第三方与安全](#第三方与安全) · [文档](#文档)

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Kotlin/Native](https://img.shields.io/badge/Kotlin%2FNative-mingwX64-7F52FF)](https://kotlinlang.org/docs/native-overview.html)
[![Keel](https://img.shields.io/badge/Keel-0.3.0--SNAPSHOT-4E7FEA)](https://gitee.com/lolosia/keel)
[![keel-xr](https://img.shields.io/badge/keel--xr-0.3.0--SNAPSHOT-6FA8FF)](https://gitee.com/lolosia/keel-xr)
[![License](https://img.shields.io/badge/License-MIT-3DA639)](LICENSE)

</div>

## 截图

> 真机 Pico VR 截屏：`vrc-vrcls` 悬浮窗配合 `keel-xr-ui` 虚拟键盘与系统输入法，以及 `vrc-translate` 与 `vrc-vrcft` 悬浮窗并排显示。

| VRCLS 与虚拟键盘 IME | OVR Translate + VRCFaceTracking 悬浮窗 |
| --- | --- |
| ![VRCLS 与虚拟键盘 IME](assets/screenshots/vrcls-keyboard-ime.jpg) | ![OVR Translate + VRCFaceTracking 悬浮窗](assets/screenshots/vr-multi-window.jpg) |
| `vrc-vrcls` 主窗口与虚拟键盘、中文输入法候选 | `vrc-translate` 与 `vrc-vrcft` 悬浮窗在 VR 中同时显示 |

## 插件

| 图标 | 目录 | 插件 id | 说明 |
| --- | --- | --- | --- |
| <img src="assets/icons/vrc-panel.svg" width="28" alt="vrc-panel" /> | `vrc-panel/` | `vrc-panel` | SteamVR 悬浮面板与通用悬浮 UI 宿主：VRChat 好友位置、OSC 换装预设、系统轮盘槽位、OSC 路由表、OpenVR overlay surface；通过 `@PublicApi` 发布契约工件 `vrc-panel-api` |
| <img src="assets/icons/vrc-vrcft.svg" width="28" alt="vrc-vrcft" /> | `vrc-vrcft/` | `vrc-vrcft` | `vrc-panel` 扩展插件：薄 C# 无头宿主加载官方 [VRCFaceTracking](https://github.com/benaclejames/VRCFaceTracking) Core，做表情追踪与 OSC 转发（自动下载 .NET 10 运行时、分配端口、崩溃退避），面板提供官方模块库与模块图片 |
| <img src="assets/icons/vrc-translate.svg" width="28" alt="vrc-translate" /> | `vrc-translate/` | `vrc-translate` | 强依赖 `vrc-panel` 的实时翻译：系统音频 / 麦克风 ASR + DeepSeek 翻译，字幕经 keel-xr-ui 悬浮窗展示，聊天框经 vrc-panel OSC 通道输出 |
| <img src="assets/icons/vrc-vrcls.svg" width="28" alt="vrc-vrcls" /> | `vrc-vrcls/` | `vrc-vrcls` | [VoiceLinkVR（VRCLS）](https://github.com/VoiceLinkVR/VRCLS) 迁移插件：文本翻译（最多 3 个目标语言）、账号 / 访客试用、额度与用量明细、翻译记录、VRChat 聊天框输出；强依赖 `vrc-panel` |

> 开发调试用 `ovr-mock-plugin`、声明式 UI 宿主 `keel-plugin-xr-ui` 与桌面主面板宿主 `keel-plugin-xr-desktop` 位于 sibling 仓库 [keel-xr](../keel-xr)，不进入本仓的插件包内容。

## 核心特性

- **统一构建与版本**：单 Gradle 构建、唯一版本目录 `gradle/libs.versions.toml`，所有插件共享 Kotlin `2.4.20`、Compose `1.11.1`、Keel / keel-xr `0.3.0-SNAPSHOT`。
- **独立交付**：每个插件产出自己的 `.keel` 包；`vrc-panel` 可另出单 exe `VrcPanel.exe`，`vrc-translate` 可另出单 exe `OvrTranslate.exe`；多个插件可同进程加载到 Keel 宿主。
- **统一的 VR / 桌面 UI**：全面迁移到 `keel-xr-ui` 声明式 UI（云母样式、主题配色预设、窗口控件、DPI 与缩放持久化）；`vrc-panel` / `vrc-translate` / `vrc-vrcft` / `vrc-vrcls` 均注册为独立 VR 悬浮窗口，并接入 keel-xr 系统轮盘与桌面主面板页面。
- **VR 悬浮键盘与系统输入法**：`keel-xr-ui` 宿主提供传统五排 / Android 风格 3D 键盘弹窗，接入 Windows IMM32 隐藏宿主完成中文组合、候选、选词与提交；键盘窗口控件模式支持拖动位置、缩放、DPI 与主题调节，且透视/位置随用户设置持久化。
- **VRCLS 字幕翻译**：主界面实时字幕流、翻译设置（源语言 / 三目标语言 / 过滤 / Chatbox 模板）、用户中心（登录 / 访客试用、每日额度、加油包、区间用量表格）；文本协议对齐 VoiceLinkVR V2 HTTP 指南。
- **安全与隐私**：VRChat 会话 cookie 与 VRCLS 令牌均使用 Windows DPAPI 加密后存放在插件数据目录；日志与仓库不记录 cookie / token / 密码 / 真实 API key；默认配置不含任何真实凭据。

## 环境要求

- **JDK 21**。
- **Visual Studio（C++ 桌面负载）+ CMake**：用于 `vrc-panel`、`vrc-translate` 原生引擎以及 keel-xr 的 OpenVR / IME 原生宿主。
- **.NET SDK 10**：仅构建 `vrc-vrcft` 的薄 C# 宿主与拉取 VRCFT 依赖时需要；目标机缺失 .NET 10 运行时时插件会自动下载固定版本。
- **Keel 工件**：先在 sibling 仓库 `../keel` 执行 `publishAllToMavenLocal`，确保 `moe.lolosia.keel:*:0.3.0-SNAPSHOT` 存在于本机 mavenLocal。
- **keel-xr 工件**：在 sibling 仓库 `../keel-xr` 发布 `keel-xr-api`、`keel-xr-ui`、`keel-plugin-xr-ui-api`、`keel-plugin-xr-desktop-api` 以及宿主插件 `keel-plugin-xr-ui` / `keel-plugin-xr-desktop`（均为 `0.3.0-SNAPSHOT`）。
- **SteamVR**：真机运行需要；无头调试可使用 `ovr-mock-plugin`。

## 构建与运行

所有命令从仓库根执行（Windows）：

```powershell
# 快速编译各插件 Kotlin 模块
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-translate:core:compileKotlinMetadata :vrc-translate:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcls:core:compileKotlinMetadata :vrc-vrcls:keel-plugin-vrc-vrcls:compileKotlinMingwX64

# 原生库（vrc-panel / vrc-translate）
.\gradlew.bat :vrc-panel:native:nativeBuild
.\gradlew.bat :vrc-translate:native:nativeBuild

# 打包插件（产物在各自 build/keel/*.keel）
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelPackage
.\gradlew.bat :vrc-vrcls:keel-plugin-vrc-vrcls:keelPackage

# 对外 @PublicApi 契约工件（发布到本机 mavenLocal）
.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal

# 开发启动：加载完整套件（keel-xr-ui + 桌面宿主 + ovr-mock + 全部业务插件）
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.xrUi=true"
.\gradlew.bat :vrc-vrcls:keel-plugin-vrc-vrcls:keelRun "-Pkeel.run.xrUi=true"
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

- `keelPrepareRun` 会自动构建 sibling `../keel-xr` 的 `ovr-mock-plugin`（可用 `-Pkeel.xr.dir=<path>` 覆盖）以及本仓 `vrc-panel` / `vrc-translate` / `vrc-vrcft` / `vrc-vrcls` 的 `.keel`。
- 联调声明式窗口 / 系统轮盘 / 键盘与 IME：追加 `-Pkeel.run.xrUi=true` 从 mavenLocal 加载 `keel-plugin-xr-ui`（默认 `keelRun` 也会加载 `keel-plugin-xr-desktop` 承载桌面主面板页面）。
- 真机 SteamVR 与 mock 模式开发说明、键鼠虚拟手柄操作见 [doc/项目记忆.md](doc/项目记忆.md) 与 [vrc-panel/README.md](vrc-panel/README.md)。

## 使用

- **单 exe**：`vrc-panel` 产出 `VrcPanel.exe`、`vrc-translate` 产出 `OvrTranslate.exe`，数据根默认为 `%LOCALAPPDATA%\Keel`。
- **加载器目录模式**：把需要的 `.keel` 放入 `plugins/`（`keel-plugin-webview` / `keel-plugin-console` 为通用依赖），用 `Keel.exe --plugins plugins` 启动；`vrc-vrcft`、`vrc-translate`、`vrc-vrcls` 均强依赖 `vrc-panel`。
- **无 VR 调试**：把 `vrc-panel` 运行模式设为「桌面调试模式（ovr-mock）」，预览窗口按住 `R` / `Alt` 展开轮盘、鼠标模拟手柄位移、松开确认，`Esc` / 右键取消；发行产物不包含 mock 插件。

## 第三方与安全

- 仓库不提交第三方源码、单头文件或预编译二进制。构建期依赖（RmlUi 6.3、FreeType 2.15.0、nlohmann/json 3.11.3、OpenVR 2.18.4 头文件、whisper.cpp b5907 Windows 运行时等）统一由 [tools/thirdparty/manifest.json](tools/thirdparty/manifest.json) + `tools/thirdparty/fetch.ps1` 按固定 URL 与 SHA-256 拉取到 `.cache/thirdparty/`（已 gitignore），许可证文本在 `tools/thirdparty/licenses/`。
- VRCFT 作为外部二进制依赖，仅通过固定版本校验脚本拉取官方 MSIX 并抽取 Core；上游源码不进入仓库。完整清单见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
- **安全红线**：不读写 VRChat 进程内存、不注入游戏进程；不读取 / 解密 VRCX 凭据；日志与仓库不出现 cookie / token / 密码 / 真实 API key / 内网地址；示例使用占位符。
- 提交前可执行 `powershell -NoProfile -ExecutionPolicy Bypass -File tools/check-thirdparty.ps1` 做第三方合规防回归检查。

## 文档

- 系列规范与开发约束：[AGENTS.md](AGENTS.md)
- 项目记忆与踩坑：[doc/项目记忆.md](doc/项目记忆.md)
- UI 迁移待办：[doc/UI迁移到keel-xr-ui待办.md](doc/UI迁移到keel-xr-ui待办.md)
- VRCLS 迁移调研：[doc/VRCLS调研与vrc-translate接入方案.md](doc/VRCLS调研与vrc-translate接入方案.md)
- 插件说明：
  - [vrc-panel/README.md](vrc-panel/README.md)
  - [vrc-vrcft/README.md](vrc-vrcft/README.md)
  - [vrc-translate/README.md](vrc-translate/README.md)
  - [vrc-vrcls/README.md](vrc-vrcls/README.md)
- 上游 [keel-xr](../keel-xr)：声明式 UI、OpenVR 运行时、窗口/轮盘与虚拟键盘 IME。

## License

[MIT](LICENSE) © 2026 洛洛希雅Lolosia
