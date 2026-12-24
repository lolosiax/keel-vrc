# vrc-vrcft

> keel-vrc 总仓中的 `vrc-vrcft/` 插件；系列说明见 [../README.md](../README.md)。

VRC Panel 的扩展插件（产品名 **VRC VRCFT**）：通过同仓 `vrc-panel-api`（`@PublicApi` 的 `:vrc-panel:vrc-panel-api` 工程）复用 VRC Panel 的 OSC 通道与当前 VRChat 模型状态，后续接入 VRCFT 表情追踪。

## 功能（当前骨架）

- 作为独立 Keel 插件 `vrc-vrcft` 加载，`requires = ["vrc-panel"]`。
- 控制面板页「VRC VRCFT」：展示 VRC Panel 桥接状态、当前模型 id、基础开关与打开终端。
- 定时经 `vrcPanelPlugin.avatarId()` 读取当前模型；`vrc-panel` 缺席时降级显示不可用。

## 架构

| 模块 | 作用 |
| --- | --- |
| `core` | 共享 DTO（`VrcftSettings`、`VrcftSnapshot`）、`VrcftPort`、`@UiApi("vrcft")` 契约 |
| `ui` | Compose Multiplatform 控制面板（wasmJs 产物 `vrcft.js`；浏览器直开用 Mock） |
| `keel-plugin-vrc-vrcft` | 唯一 `@KeelPluginMain` 入口（`VrcftPlugin`）、`plugin.json`、UI 资源打包 |

跨插件依赖：`api(project(":vrc-panel:vrc-panel-api"))`（同仓工程，源码在 `vrc-panel/keel-plugin-vrcpanel/api`）；外部独立插件可用发布坐标 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`。

## 环境要求

JDK 21、WebView2 Runtime、Node/pnpm（wasm 构建自动使用）；Keel 0.3.0-SNAPSHOT 已发布到本机 mavenLocal。当前插件本身无原生/C# 依赖。

## 构建与运行

从总仓根 `keel-vrc/` 执行：

```powershell
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

`keelRun` 会自动先打包并加载同仓 `vrc-panel` 的 `.keel`、`keel-plugin-webview` 与 `keel-plugin-console`。

## 使用

把 `vrc-vrcft/keel-plugin-vrc-vrcft/build/keel/keel-plugin-vrc-vrcft-0.1.0.keel` 与 `vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel` 一起放进 Keel 的 `plugins/` 目录（或直接用 `keelRun` 联调）。控制面板由通用 WebView 壳统一展示，页面标题为 **VRC VRCFT**。

## 已知限制

- 尚未实现 VRCFT 表情数据接收与映射，仅完成扩展工程骨架与 PublicApi 桥接验证。
- 当前不产出单 exe；作为扩展插件随 Keel 加载器部署。
- VRCFT 上游按总仓约定作为外部二进制/运行时依赖，不拷贝其 C# 源码入库（见 [../THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md)）。
