# vrc-vrcft

> keel-vrc 总仓中的 `vrc-vrcft/` 插件；系列说明见 [../README.md](../README.md)。

VRC Panel 的扩展插件（产品名 **VRC VRCFT**）：通过**薄 C# 无头宿主**加载官方 `VRCFaceTracking.Core.dll` 提供表情追踪，不加载官方 WinUI 界面、也不弹出任何原生窗口；控制面板统一放在 Keel 控制台（按 VRCFT 结构分为主页 / 输出 / 官方模块库 / 追踪设置，支持官方模块库在线安装与把模块 `.zip` 拖入窗口安装）。启用时自动分配本机 OSC 端口，把收到的表情参数经同仓 `vrc-panel-api`（`@PublicApi` 的 `:vrc-panel:vrc-panel-api` 工程）复用 VRC Panel 的 OSC 通道转发给 VRChat。无需用户另行安装 VRCFT；目标机缺失 .NET 10 运行时时，插件会自动下载安装固定版本运行时后再启动宿主。

## 功能

- 作为独立 Keel 插件 `vrc-vrcft` 加载，`requires = ["vrc-panel"]`。
- 启用时检测本机 .NET 10 运行时：优先使用系统/环境变量中的安装，其次使用插件 `dataDir/dotnet` 下已安装的本地运行时；都没有时自动下载校验官方 `dotnet-runtime-10.0.16-win-x64.zip` 并解压到 `dataDir/dotnet`。下载/安装期间主页显示“正在等待运行时下载”与进度，完成后自动启动宿主并进入正常主界面。
- 用 `dotnet.exe VrcftHost.dll`（`CREATE_NO_WINDOW`，无窗口）启动薄宿主，宿主只加载 `VRCFaceTracking.Core.dll`：复用官方的追踪模块加载（`%APPDATA%\VRCFaceTracking\CustomLibs`，含 Pico4SAFT 等）、参数映射、OSC 收发与校准配置。
- 自动分配两个本机空闲 UDP 端口：一个给插件监听（VRCFT 的 `OSCOutPort`），一个给宿主的 `OSCInPort`；通过启动参数只在宿主进程内存覆盖，不读写 `LocalSettings.json`，默认客户端的 `9000` / `9001` / `127.0.0.1` 保持不变。
- 轮询 VRC Panel 的当前模型 id，以 `/avatar/change` 转给宿主，让其按模型参数表映射参数地址（8 秒未解析到表情参数时发一次 `/vrcft/settings/forceRelevant` 兜底）。
- 接收宿主的 UDP OSC（单条或 `#bundle`），保留 `/avatar/parameters/` 下的单值参数及其原始 OSC 包，约每 20ms 合并同地址最新包后经 Keel `Message` 原始字节通道（`channel="vrc-panel/osc-relay-v1"`，不走 CBOR）投给 vrc-panel，由其 OSC 路由转发给 VRChat（默认 `127.0.0.1:9000`）。
- 生命周期管理：插件停止或禁用时写 stop 文件让宿主优雅退出（结束追踪线程、清理模块与校准），超时才强杀；宿主同时监控父进程存活，Keel 宿主异常退出时自行结束避免残留；宿主启动后 10 秒内崩溃按 2s→4s→…→30s 指数退避重启，稳定运行 10 秒后清零计数。
- 结构化运行状态：宿主每秒原子写 `host-status.json`（已加载模块、眼追/面捕激活状态），面板模块卡片与能力文案直接读取；模块自带的界面图片随模块安装/重载持续刷新。
- 控制面板页「VRC VRCFT」：仿 VRCFT WinUI 布局（紧凑图标侧栏 + 页面大标题），分主页 / 输出 / 官方模块库 / 追踪设置；主页展示模块卡片（含模块图标）、OSC状态、模型状态，官方模块库支持浏览/安装/更新/卸载/评分，也可把模块 `.zip` 直接拖入窗口安装；`vrc-panel` 缺席或未启用时降级显示。

## 架构

| 模块 | 作用 |
| --- | --- |
| `core` | 共享 DTO（`VrcftSettings`、`VrcftSnapshot`、`VrcftParameterValue`、`VrcftHostStatus`、`VrcftModuleStatus`、`VrcftRegistryState`）、`VrcftPort`、`@UiApi("vrcft")` 契约 |
| `ui` | Compose Multiplatform 控制面板（wasmJs 产物 `vrcft.js`；浏览器直开用 Mock） |
| `keel-plugin-vrc-vrcft` | 唯一 `@KeelPluginMain` 入口（`VrcftPlugin`）、`plugin.json`、UI 与宿主资源打包、运行时探测/下载安装 |
| `host-csharp` | 薄 C# 无头宿主（`VrcftHost`）：只做依赖装配与服务启动，加载官方 `VRCFaceTracking.Core.dll`，不含上游源码副本 |

跨插件依赖：`api(project(":vrc-panel:vrc-panel-api"))`（同仓工程，源码在 `vrc-panel/keel-plugin-vrcpanel/api`）；外部独立插件可用发布坐标 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`。

## 环境要求

JDK 21、WebView2 Runtime、Node/pnpm（wasm 构建自动使用）；构建薄宿主需要 .NET SDK 10（`dotnet` 在 PATH 中）；Keel 0.3.0-SNAPSHOT 已发布到本机 mavenLocal。运行期目标机需要 .NET 10 运行时，缺失时由插件自动下载安装到插件 `dataDir/dotnet`，无需手工安装 VRCFT。

## 构建与运行

从总仓根 `keel-vrc/` 执行：

```powershell
# 首次或缓存为空时会下载并校验 VRCFaceTracking 5.1.1.0 MSIX，只抽取 Core 与 OSC 原生库到 .cache/thirdparty/vrcft/5.1.1.0/core（慢可设 HTTPS_PROXY）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

`keelRun` 会自动先打包并加载同仓 `vrc-panel` 的 `.keel`、sibling `../keel-xr` 的 `ovr-mock-plugin`、`keel-plugin-webview` 与 `keel-plugin-console`。打包产物 `.keel` 约 9MB（主要是 Compose wasm；宿主与 VRCFT Core 约 1.2MB），不再打包官方 WinUI 与完整 .NET 运行时。

## 使用

1. 把 `vrc-vrcft/keel-plugin-vrc-vrcft/build/keel/keel-plugin-vrc-vrcft-0.1.0.keel` 与 `vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel` 一起放进 Keel 的 `plugins/` 目录（或直接用 `keelRun` 联调）。
2. 在控制面板「VRC VRCFT -> 设置」勾选「启用内嵌 VRCFT 与表情转发」并保存。若缺少 .NET 10 运行时，主页会显示“正在等待运行时下载”及进度，安装完成后自动启动宿主；端口无需手工配置。
3. 追踪模块与设置沿用 `%APPDATA%\VRCFaceTracking`（例如 `CustomLibs` 里的 Pico4SAFT 模块与 `LocalSettings.json`）；不会再弹出 VRCFT 原生窗口。面板出现数据包与参数即表示链路正常。

控制面板由通用 WebView 壳统一展示，页面标题为 **VRC VRCFT**。

## 已知限制

- 参数当前直通转发（不重映射）；VRCFT 依据 `/avatar/change` 的模型参数表决定地址，拿不到时兜底 `forceRelevant` 只发默认 `v2/...` 名（例如 VRChat 先于插件启动、之后未再发送 `/avatar/change` 时）。
- 薄宿主不带官方 WinUI 的校准调节/参数逐项开关界面（校准文件只读不写），面板提供模块与参数只读展示、官方模块库安装/更新/卸载/评分与拖入 `.zip` 安装；追踪模块与校准仍沿用 `%APPDATA%\VRCFaceTracking`。
- 已用真实官方 Core 5.1.1.0 + Pico4SAFT 模块验证系统 .NET 与自动下载 .NET 10.0.16 两条启动路径、参数转发、优雅退出与崩溃退避；运行期间不改写 `LocalSettings.json`；真机面捕下 `Message` 原始字节通道转发约 6274 条/秒（flush 约 31Hz、vrc-panel 发送约 6ms/帧），游戏内响应恢复正常。
- 当前不产出单 exe；作为扩展插件随 Keel 加载器部署。
- VRCFT 上游按总仓约定作为外部二进制/运行时依赖，不拷贝其 C# 源码入库（见 [../THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md)）。
