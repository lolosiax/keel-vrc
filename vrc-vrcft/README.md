# vrc-vrcft

> keel-vrc 总仓中的 `vrc-vrcft/` 插件；系列说明见 [../README.md](../README.md)。

VRC Panel 的扩展插件（产品名 **VRC VRCFT**）：**内嵌官方 VRCFaceTracking 运行时**，启用时从插件包释放并启动内嵌 `VRCFaceTracking.exe`，自动分配本机 OSC 端口并把收到的表情参数经同仓 `vrc-panel-api`（`@PublicApi` 的 `:vrc-panel:vrc-panel-api` 工程）复用 VRC Panel 的 OSC 通道转发给 VRChat，同时展示当前 VRChat 模型与运行状态。无需用户另行安装 VRCFT，也不依赖系统里的 VRCFT。

## 功能

- 作为独立 Keel 插件 `vrc-vrcft` 加载，`requires = ["vrc-panel"]`。
- 启用时用 `ctx.materialize("vrcft")` 释放内嵌 VRCFaceTracking 5.1.1.0 并以子进程启动；停止或禁用时结束该进程。
- 自动分配两个本机空闲 UDP 端口：一个给插件监听（VRCFT 的 `OSCOutPort`），一个给 VRCFT 的 `OSCInPort`；启动前写入 `%APPDATA%\VRCFaceTracking\VRCFaceTracking\ApplicationData\LocalSettings.json`，停止后恢复原值。
- 轮询 VRC Panel 的当前模型 id，以 `/avatar/change` 转给内嵌 VRCFT，让其按模型参数表映射参数地址（8 秒无数据时发一次 `/vrcft/settings/forceRelevant` 兜底）。
- 接收内嵌 VRCFT 的 UDP OSC（单条或 `#bundle`），只保留 `/avatar/parameters/` 下的单值参数，约每 20ms 合并同地址最新值后经 `vrcPanelPlugin.sendOscMessages(...)` 批量转发给 VRChat（默认 `127.0.0.1:9000`）。
- 控制面板页「VRC VRCFT」：展示 VRC Panel 桥接状态、当前模型 id、内嵌 VRCFT 运行状态/PID、实际 OSC 端口、数据包与参数统计、最近参数；`vrc-panel` 缺席或未启用时降级显示。

## 架构

| 模块 | 作用 |
| --- | --- |
| `core` | 共享 DTO（`VrcftSettings`、`VrcftSnapshot`）、`VrcftPort`、`@UiApi("vrcft")` 契约 |
| `ui` | Compose Multiplatform 控制面板（wasmJs 产物 `vrcft.js`；浏览器直开用 Mock） |
| `keel-plugin-vrc-vrcft` | 唯一 `@KeelPluginMain` 入口（`VrcftPlugin`）、`plugin.json`、UI 与内嵌 VRCFT 资源打包 |

跨插件依赖：`api(project(":vrc-panel:vrc-panel-api"))`（同仓工程，源码在 `vrc-panel/keel-plugin-vrcpanel/api`）；外部独立插件可用发布坐标 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`。

## 环境要求

JDK 21、WebView2 Runtime、Node/pnpm（wasm 构建自动使用）；Keel 0.3.0-SNAPSHOT 已发布到本机 mavenLocal。内嵌的 VRCFaceTracking 5.1.1.0 是官方自包含 MSIX（自带 .NET 7 与 Windows App SDK 运行时），目标机无需另装 VRCFT 或 .NET 7。

## 构建与运行

从总仓根 `keel-vrc/` 执行：

```powershell
# 首次或缓存为空时会下载并校验 VRCFaceTracking 5.1.1.0 MSIX 到 .cache/thirdparty/vrcft/5.1.1.0/runtime（慢可设 HTTPS_PROXY）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

`keelRun` 会自动先打包并加载同仓 `vrc-panel` 的 `.keel`、`keel-plugin-webview` 与 `keel-plugin-console`。打包产物 `.keel` 约 74MB（含内嵌 VRCFT 运行时）。

## 使用

1. 把 `vrc-vrcft/keel-plugin-vrc-vrcft/build/keel/keel-plugin-vrc-vrcft-0.1.0.keel` 与 `vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel` 一起放进 Keel 的 `plugins/` 目录（或直接用 `keelRun` 联调）。
2. 在控制面板「VRC VRCFT」勾选「启用内嵌 VRCFT 与表情转发」并保存。插件会自动释放并启动内嵌 VRCFT，端口无需手工配置。
3. 追踪模块与设置沿用 `%APPDATA%\VRCFaceTracking`（例如 `CustomLibs` 里的 Pico4SAFT 模块与 `LocalSettings.json`）；内嵌 VRCFT 会显示它自己的窗口。面板出现数据包与最近参数即表示链路正常。

控制面板由通用 WebView 壳统一展示，页面标题为 **VRC VRCFT**。

## 已知限制

- 参数当前直通转发（不重映射）；VRCFT 依据 `/avatar/change` 的模型参数表决定地址，拿不到时兜底 `forceRelevant` 只发默认 `v2/...` 名。
- 已用真实内嵌 VRCFT 5.1.1.0 验证启动/转发/配置恢复；尚未在真机追踪模块（Pico4SAFT + Pico Connect）下验证实际表情变化。
- 当前不产出单 exe；作为扩展插件随 Keel 加载器部署。
- VRCFT 上游按总仓约定作为外部二进制/运行时依赖，不拷贝其 C# 源码入库（见 [../THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md)）。
