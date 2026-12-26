# VRC Panel

> keel-vrc 总仓中的 `vrc-panel/` 插件；系列说明见 [../README.md](../README.md)。

SteamVR 悬浮面板 + 桌面配置面板：在 VR 内批量查看 VRChat 好友位置与房间、一键加入/邀请，并通过 OSC 管理模型与服装预设，补足 VRChat 自带好友面板与 Action Menu 的低效体验。

> 当前状态：M0–M3 已实现（登录/2FA、Pipeline 实时事件、好友位置、OSC 预设）；OpenVR 悬浮窗（SteamVR Dashboard 世界内主菜单 + 默认镜像 Keel WebView）与注册表轮盘已实现并完成渲染验证，实机交互与手腕悬浮/全局快捷键仍待完善；VR 锁定会话/桌面锁屏/布局 Provider 规划见根 doc `VR面板锁定模式与轮盘改造方案.md`。需求与方案见 [doc/需求文档.md](doc/需求文档.md)，当前进度与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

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
- keel 工件已发布到本机 mavenLocal（`E:\Dev\Kotlin\keel` 执行过 `publishAllToMavenLocal`）

## 构建与运行

从总仓根 `keel-vrc/` 执行：

```powershell
# 快速编译
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs

# 原生 DLL
.\gradlew.bat :vrc-panel:native:nativeBuild

# 打包插件 / 开发启动 / 单 exe
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=8000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelExecutableMingwX64
```

- 插件包产物：`vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel`
- 单 exe 产物：`vrc-panel/keel-plugin-vrcpanel/build/keel/mingwX64/VrcPanel.exe`
- 本机 `cmake` 不在 PATH 时，`native/build.gradle.kts` 会自动回退到 Visual Studio 自带 CMake，也可用 `-Pnative.cmake=...` 指定。

## 使用

- 启动后在桌面控制面板登录 VRChat（含两步验证），会话 Cookie 经 DPAPI 加密保存，下次启动自动恢复。
- 运行模式（控制面板「运行模式与悬浮窗设置」）：
  - **VR 模式（SteamVR）**：只保留 OpenVR 后端；主菜单是 SteamVR 世界内 active 窗口，可在轮盘选「主菜单」用 `ShowDashboard` 唤出，或从 SteamVR Dashboard → Add-ons → VRC Panel 进入；旧 HMD 跟随悬浮窗默认关闭（`overlayEnabled=false`，需要时可自行勾选并调偏移/距离/缩放/不透明度）；SteamVR 未启动或头显未连接时给出错误，不再回退桌面窗口。
  - **VR 悬浮窗画面**：默认 `Keel WebView 控制面板（推荐）`，把 Keel WebView 的实时画面（VRC Panel / VRCFT / Translate 等所有插件页面）画进 SteamVR 的 VRC Panel 面板，可用激光指针直接点开关与滑块；轮盘的路由项会通知 WebView 壳切到对应插件页面再打开面板；WebView 未启动或不可用时自动回退内置 RmlUi 面板。也可在设置里切换为 `内置 RmlUi 面板`。
  - **桌面调试模式（ovr-mock）**：无 VR 时由开发用 `ovr-mock-plugin` 提供 mock OpenVR 运行时与预览窗口（仅 `keelRun` 加载，发行 exe 不含）；运行后预览窗口显示当前悬浮窗/轮盘，按住 `R` 或 `Alt` 展开轮盘，鼠标相对移动模拟左手柄位移，松开确认选择，`Esc`/右键取消。
- 插件扩展：配置面板可编辑 **OSC 转发路由表**（`outbound` 复制到额外目标 / `inbound` 转发原始 UDP 包）；其它插件可通过 `vrc-panel-api` 的 `overlay*` 接口注册通用悬浮 surface，由 vrc-panel 统一渲染并在 `vrc-panel/overlay-event` 回传交互事件。
- 悬浮面板分「好友位置 / 换装预设 / 保存当前穿着」三页；点击「加入」走 `vrchat://launch` 深链，失败自动降级 self-invite；「求邀」调用 requestInvite。
- **左 X 注册表轮盘（OpenVR）**：默认绑定左 X，按住时在 HMD 前方 0.62m 显示薰衣草玻璃风 8 向轮盘；左手柄相对按下点移动选择扇区（中心 6cm 死区无动作），松开确认，空扇区留白不响应；每次高亮变化伴随手柄短震动。默认扇区：0 右=静音、1 右上=主菜单、2 上=社交、3 左上=实时翻译、4 左=面捕设置、5 左下=服装设置、6/7 留空；控制面板「轮盘扇区排布与图标」可勾选/排序/覆盖图标（下游插件注册项默认不显示，勾选后占用空位）。SteamVR 不支持 Overlay 拦截发给 VRChat 的按键：**需先在 SteamVR → 设置 → 控制器 → 管理控制器绑定 → VRChat 中解绑左 X 的静音**，否则按 X 会同时触发 VRChat 静音；或在控制面板关闭「启用左 X 径向轮盘」。
- 使用 OSC 功能（参数回显、保存当前穿着、自动重放）前需在 VRChat 内开启 OSC（Action Menu → Options → OSC → Enabled，或启动参数 `--osc=9000:9001`）；9001 端口若被其他 OSC 工具占用会提示绑定失败（发送 9000 不受影响）。

## 已知限制

- 主菜单由 SteamVR Dashboard 承载（激光指针可交互）；旧 HMD 跟随悬浮窗默认关闭且为只读展示；手腕悬浮与更多全局手柄快捷键尚未实现（目前仅左 X 径向轮盘）。VR 锁定会话与桌面锁屏、keel-webview 布局/主题 Provider、VR 镜像分辨率视频设置仍待实施（见根 doc 方案）。
- VR 内镜像 WebView 目前支持指针/点击/滚轮，尚未桥接 SteamVR 软键盘（登录、2FA、预设命名等文字输入仍需桌面面板）；镜像刷新约 12 fps。
- 换装预设只有「保存当前穿着 / 应用 / 删除」，参数语义标注、排序、重命名未做；OSCQuery 未实现。
- 不修改 VRChat 游戏进程，不使用游戏内存；仅使用官方 API、OSC、日志与 OpenVR。
- 仅支持 Windows + SteamVR。

## 参考

- [VRChat API OpenAPI 规范](https://github.com/vrchatapi/specification)
- [VRChat OSC 模型参数文档](https://docs.vrczh.org/docs.vrchat.com/docs/osc-avatar-parameters)
- [VRCX](https://github.com/vrcx-team/VRCX)
