# VRC Panel

SteamVR 悬浮面板 + 桌面配置面板：在 VR 内批量查看 VRChat 好友位置与房间、一键加入/邀请，并通过 OSC 管理模型与服装预设，补足 VRChat 自带好友面板与 Action Menu 的低效体验。

> 当前状态：**仅创建项目骨架**，功能尚未实现。需求与方案见 [doc/需求文档.md](doc/需求文档.md)，当前进度见 [doc/项目记忆.md](doc/项目记忆.md)。

## 功能（规划）

- **好友位置面板**：按实例聚合在线好友，显示世界缩略图、实例类型/地区/人数，支持筛选、搜索、展开房内好友。
- **完整 VR 入口**：SteamVR Dashboard（Add-ons）、HMD 悬浮、手腕悬浮、全局手柄快捷键，共用同一面板与状态机。
- **加入与邀请**：公开房走 `vrchat://launch` 深链直连；无权限时自动降级为 self-invite / 请求邀请 / 发送邀请。
- **模型与换装预设**：枚举自己的与收藏的模型，读取模型 OSC 参数配置，管理“参数 → 值”预设并一键下发；切换模型后自动重放预设。
- **桌面配置面板**：VRChat 账号登录与两步验证、好友筛选、模型与预设标注、悬浮窗布局、OSC 与运行状态。
- **数据来源**：插件自建 VRChat API 登录 + Pipeline WebSocket 实时事件 + 日志监听 + OSC / OSCQuery；VRCX 的 SQLite 缓存仅作可选只读增强，VRCX 不存在也能正常运行。

## 架构

| 模块 | 作用 |
| --- | --- |
| `core` | 共享模型 DTO、`VrcPanelPort` 端口、`@UiApi("vrcpanel")` 契约（纯 KMP） |
| `ui` | Compose wasmJs 控制面板（经通用 WebView2 壳加载） |
| `native` | `vrcp_engine.dll`：OpenVR 悬浮窗管理、RmlUi(D3D11 离屏) 渲染、VR 指针/手柄输入（C ABI） |
| `keel-plugin-vrcpanel` | 唯一插件入口：VRChat API / Pipeline / 日志 / OSC / 预设与缓存存储 / 资源打包 |
| `doc` | 需求文档、项目记忆 |

## 环境要求

- Windows + JDK 21
- Visual Studio（C++ 桌面工作负载，含 CMake）与 WebView2 Runtime
- SteamVR（Overlay 与真实功能验证）
- keel 工件已发布到本机 mavenLocal（`F:\Develop\Kotlin\keel` 执行过 `publishAllToMavenLocal`）

## 构建与运行

```powershell
# 快速编译
.\gradlew.bat :core:compileKotlinMetadata :ui:compileKotlinWasmJs

# 原生 DLL
.\gradlew.bat :native:nativeBuild

# 打包插件 / 开发启动 / 单 exe
.\gradlew.bat :keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=8000" "-Pkeel.run.port=off"
.\gradlew.bat :keel-plugin-vrcpanel:keelExecutableMingwX64
```

- 插件包产物：`keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel`
- 单 exe 产物：`keel-plugin-vrcpanel/build/keel/mingwX64/VrcPanel.exe`
- 本机 `cmake` 不在 PATH 时，`native/build.gradle.kts` 会自动回退到 Visual Studio 自带 CMake，也可用 `-Pnative.cmake=...` 指定。

## 使用

骨架阶段：双击 `VrcPanel.exe` 后，控制面板显示「VRC Panel」页面骨架与「打开终端」按钮；数据根为 `%LOCALAPPDATA%\Keel`。

功能落地后使用前需在 VRChat 内开启 OSC（Action Menu → Options → OSC → Enabled，或启动参数 `--osc=9000:9001`）。

## 已知限制

- 目前只有骨架：原生引擎为占位实现（`vrcp_engine_start` 返回未实现），面板只显示状态占位，无登录/好友/换装功能。
- 不修改 VRChat 游戏进程，不使用游戏内存；仅使用官方 API、OSC、日志与 OpenVR。
- 仅支持 Windows + SteamVR。

## 参考

- [VRChat API OpenAPI 规范](https://github.com/vrchatapi/specification)
- [VRChat OSC 模型参数文档](https://docs.vrczh.org/docs.vrchat.com/docs/osc-avatar-parameters)
- [VRCX](https://github.com/vrcx-team/VRCX)
