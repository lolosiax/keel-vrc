# AGENTS.md —— vrc-vrcft 插件约定

> 位于 keel-vrc 总仓的 `vrc-vrcft/` 目录；系列级规范（单构建、版本、第三方依赖、发布规则等）见 [../AGENTS.md](../AGENTS.md)。
> 本文件是 vrc-vrcft 的规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC VRCFT**：VRC Panel 的扩展插件，通过**薄 C# 无头宿主**（`host-csharp/VrcftHost`）加载官方 `VRCFaceTracking.Core.dll`：启用时从资源释放并启动宿主，自动分配本机 OSC 端口并通过启动参数在宿主内存中覆盖（不改写 VRCFT 的 `LocalSettings.json`），再把收到的表情参数经 `vrc-panel-api` 复用 VRC Panel 的 OSC 通道转发给 VRChat。不加载官方 WinUI 应用、不弹原生窗口，控制面板统一在 Keel 控制台（仿 VRCFT WinUI 布局四页：主页 / 输出 / 官方模块库 / 追踪设置；支持官方模块库在线安装与拖入 .zip 安装）。
- 不依赖用户另行安装 VRCFT；追踪模块（如 Pico4SAFT）与设置仍沿用 `%APPDATA%\VRCFaceTracking`（`CustomLibs` / `LocalSettings.json`），宿主会读取该配置目录，属预期行为。
- .NET 运行时：宿主是 framework-dependent（需要 `Microsoft.NETCore.App` 10.x）。启用时先探测本机（插件 `dataDir/dotnet`、`DOTNET_ROOT`、`ProgramFiles`、`ProgramFiles(x86)`、`LOCALAPPDATA\Microsoft\dotnet` 下的 `dotnet.exe` + `shared/Microsoft.NETCore.App/10.*`）；缺失时自动下载固定版本 `10.0.16` 运行时 zip（SHA-512 校验）解压到 `dataDir/dotnet`，期间主页显示“正在等待运行时下载”与进度，完成后自动启动宿主。
- 插件 id `vrc-vrcft`、包根 `moe.lolosia.vrcft`、Gradle 路径前缀 `:vrc-vrcft:`（模块 `:vrc-vrcft:core`、`:vrc-vrcft:ui`、`:vrc-vrcft:keel-plugin-vrc-vrcft`）、版本 `0.1.0`；`@UiApi` id `vrcft`；配置 section `vrcft`。
- 形态：**纯桌面面板**的 Keel 插件：K/N 插件（`nativeMain` 使用 `platform.posix` 做 UDP socket、`platform.windows` 启动/结束子进程）+ Compose wasmJs 控制面板（由 `keel-plugin-webview` 通用 WebView2 壳托管）+ 薄 C# 无头宿主（`host-csharp/`），当前无 `native/` C++ 模块。
- 交付形态：`.keel` 插件包（`keelPackage` / `keelPackageRelease`，约 9MB，主要是 Compose wasm；宿主与 VRCFT Core 约 1.2MB），由 Keel 加载器与 `vrc-panel` 同进程加载；`plugin.json` 声明 `requires = ["vrc-panel"]`，依赖 vrc-panel 先启用。
- 跨插件契约：同仓工程依赖 `api(project(":vrc-panel:vrc-panel-api"))`（目录 `vrc-panel/keel-plugin-vrcpanel/api`，由 `vrc-panel` 经 `@PublicApi` 机制生成）；外部独立插件消费发布坐标 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`。通过生成的 `context.vrcPanelPlugin` / `context.vrcPanelPluginOrNull` 调用。
- 长驻边界：
  - `core/`：纯 KMP 共享 DTO、`VrcftPort`、`@UiApi` 契约，不引用平台 API / Compose / 文件系统。
  - `ui/`：Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock），只经 `VrcftPort` 取数据。
  - `keel-plugin-vrc-vrcft/`：唯一 `@KeelPluginMain` 入口 + `plugin.json` + 资源打包 + 运行时探测/下载安装；调用 vrc-panel 的 PublicApi 并做降级。
  - `host-csharp/`：我们自己的最小无头宿主（装配官方 Core 服务、加载模块、转发 OSC），不包含上游源码副本。

## 1. 目录与边界

```text
vrc-vrcft/                            （总仓 keel-vrc 下的插件组目录，Gradle 前缀 :vrc-vrcft:）
├── core/                             纯 KMP 共享模型 DTO、VrcftPort、@UiApi 契约（无平台 API、无 Compose）
├── ui/                               Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock）
├── keel-plugin-vrc-vrcft/            唯一 @KeelPluginMain 入口 + plugin.json + UI/宿主资源打包
│   └── src/nativeMain/kotlin/        VrcftPlugin、VrcftOscReceiver（UDP 收包）、OscPacket（OSC 解析）、VrcftOscPacket（参数+原始包）、
│                                     VrcftOscRelayFrame（高频原始包帧编码）、VrcftRuntime（宿主进程启动/控制/优雅停止）、
│                                     VrcftDotnet（.NET 运行时探测与安装约定）、VrcftDotnetInstaller（运行时安装脚本子进程）、
│                                     VrcftTextFile（文本/日志/原子写/文件大小）
├── host-csharp/                      薄 C# 无头宿主 VrcftHost（Program/HostLogger/HostLocalSettingsService/HostServices/HostStatus/RegistryBridge）
│   └── scripts/dotnet-runtime.ps1    下载、校验 SHA-512、解压 .NET 运行时（纯 ASCII）
├── AGENTS.md / README.md
└── doc/                              项目记忆

keel-vrc/
└── tools/thirdparty/                 vrcft.json（版本/URL/SHA-256/抽取文件清单）、fetch-vrcft.ps1（下载、校验、只抽 Core 与 fti_osc.dll 到 .cache/.../core）
```

硬性边界：

- `core` 不引用平台 API / Compose / 文件系统。
- `ui` 只通过 `VrcftPort` 端口取数据，不直接写业务状态机；不写自研 WebView bridge / `bridge.js`。
- `keel-plugin-vrc-vrcft` 只依赖 `keel-api` / `keel-ui` / `core` 与 `*-api` 契约库，禁止反向依赖 `keel-host`。
- 配置面板统一由 `keel-plugin-webview` 托管，不打包私有 `*_webview.dll` / `WebView2Loader.dll`。
- 不认知 vrc-panel 的内部实现与 C++ 原生层；跨插件只走 `vrc-panel-api` 暴露的 `@PublicApi` 方法。
- 上游 VRCFT 只作为二进制依赖：`fetch-vrcft.ps1` 从官方 MSIX 只抽取 `VRCFaceTracking.Core.dll`、`Newtonsoft.Json.dll`、`Microsoft.Extensions.Logging.Abstractions.dll` 与 `fti_osc.dll`；不打包官方 `VRCFaceTracking.exe` / WinUI / WindowsAppSDK / 完整 .NET 运行时，不拷贝上游源码。
- **安全红线**：日志与仓库不出现 cookie / token / 密码 / 真实凭据。

## 2. 版本与依赖

- 版本唯一来源总仓 `gradle/libs.versions.toml`：Kotlin `2.4.20`、KSP `2.3.12`、Compose `1.11.1`、kotlinx-serialization `1.11.0`、coroutines `1.11.0`、keel `0.3.0-SNAPSHOT`。不要在 `vrc-vrcft/` 内再建 catalog / wrapper / settings。
- keel 工件从本机 mavenLocal 解析，先确保 `E:\Dev\Kotlin\keel` 执行过 `publishAllToMavenLocal`。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件版本 0.1.0）。
- 改了 `vrc-panel` 的 `@PublicApi` 声明 / DTO 后，同仓 `:vrc-vrcft:*` 下一次构建直接生效；要给外部插件用时再执行 `.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal`。
- 新增依赖先改总仓 catalog，不在子模块写死版本。
- 构建期依赖 .NET SDK 10（`dotnet` 在 PATH）；运行期依赖 .NET 10 运行时（缺失时插件自动下载 `10.0.16` 到 `dataDir/dotnet`，URL/SHA-512/大小常量在 `VrcftDotnet.kt`）。

## 3. 插件与 keel 约定

- `plugin.json`：`id = "vrc-vrcft"`、`abiVersion = 1`、`entry = "keel_plugin_worker_main"`、`lib.mingwX64 = "lib/mingwX64/keel_plugin_vrc_vrcft.dll"`、`resources = "resources/"`、`requires = ["vrc-panel"]`。
- UI：`@UiApi("vrcft")` 的 suspend service；`onLoad` 里 `context.ui.register(UiPage(id="main", title="VRC VRCFT", order=40, entry="index.html"))` + `context.ui.provide(VrcftUiDispatcher(service))`；`onDisable` 反向 `unprovide("vrcft")` + `unregister("main")`。
- `@UiApi` 方法必须 `suspend`、0 或 1 个参数、不能 nullable / 泛型 / 直接集合；返回 `String` 时空串表示成功、非空为可展示错误。
- 配置：section `vrcft`，仅字段 `enabled`（默认 `false`），经 `context.config.read/write` + `save()` 持久化到 `config/plugins/vrc-vrcft.yaml`；不要自建用户目录。端口不暴露给用户，全部由插件自动分配。
- 内嵌 VRCFT 运行时（薄 C# 宿主 + 官方 Core）：
  - 资源与构建：`fetchVrcft` 按 `tools/thirdparty/vrcft.json` 固定版本 5.1.1.0 下载官方 MSIX、校验 SHA-256，`fetch-vrcft.ps1` 只抽取 `VRCFaceTracking.Core.dll`、`Newtonsoft.Json.dll`、`Microsoft.Extensions.Logging.Abstractions.dll`、`fti_osc.dll` 到 `.cache/thirdparty/vrcft/5.1.1.0/core`；`buildHost` 用 `dotnet build` 构建 `host-csharp/VrcftHost.csproj`（framework-dependent net10.0，引用 cache 里的 Core 与依赖）；`copyVrcft` 把宿主输出（exe/dll/json + 依赖）与 `scripts/dotnet-runtime.ps1` 复制到 `build/generated/pluginResources/vrcft/` 并打包进 `.keel`。运行时用 `ctx.onWorker { ctx.materialize("vrcft") }` 释放到 Keel 缓存目录。
  - 宿主：`host-csharp` 手工装配官方 Core 服务（`HostLocalSettingsService` 读写同一份 `LocalSettings.json`、`HostDispatcherService`、`HostAvatarInfo`、`ParamSupervisor`、`ConfigParser`、`OscMain`、`ModuleDataService`、`UnifiedLibManager`、`UnifiedTrackingMutator`、`MainStandalone`），随后 `OscMain.InitializeAsync()` → `MainStandalone.InitializeAsync()` → `UnifiedLibManager.Initialize()`；`AssemblyLoadContext.Default.Resolving` 把任意 5.x 版本的 `VRCFaceTracking.Core`/`VRCFaceTracking` 绑定到本进程已加载的 Core（兼容按 5.1.1.1 编译的 Pico4SAFT）；不加载 WinUI、不创建窗口。日志写入宿主目录 `vrcft-host.log`（`--log-file`）。主线程 200ms 轮询 `--stop-file` 与 `--parent-pid`，退出时统一 `main.Teardown()` + `osc.Teardown()` 并记录退出原因（`stop-file` / `parent-exited`）。`HostStatusWriter` 周期原子写 `host-status.json`（模块列表与 `eyeStatus`/`expressionStatus`/`trackingActive`）；`ExportModuleImages` 持续重扫模块 `StaticImages`，内容摘要变化时原子重写 `module-images/module-images.txt`。`HostLocalSettingsService.SaveSettingAsync` 只更新内存、不落盘，保证 `LocalSettings.json` 始终不被改写。
  - .NET 运行时：`VrcftDotnet.findInstalled(dataDir)` 依次检查 `dataDir\dotnet`、`DOTNET_ROOT`、`%ProgramFiles%\dotnet`、`%ProgramFiles(x86)%\dotnet`、`%LOCALAPPDATA%\Microsoft\dotnet` 的 `dotnet.exe` + `shared\Microsoft.NETCore.App\10.*`。缺失时 `startProvisioning` 用 `VrcftDotnetInstaller` 启动 `powershell.exe -File dotnet-runtime.ps1`（完整路径，`CREATE_NO_WINDOW`）下载固定 `10.0.16` zip 到 `dataDir\dotnet-runtime.zip.part`，校验 SHA-512 后解压到 `dataDir\dotnet`；轮询部分文件大小回填 `provisioningProgress`；失败后 15 秒内不重试；禁用/停止时取消协程并终止 PowerShell。
  - 端口：每次启用先以 `port = 0` 启动 `VrcftOscReceiver`（系统分配本机 UDP 端口，`boundPort` 为实际端口），再用 `VrcftOscReceiver.allocateLoopbackPort()` 分配 VRCFT 的 `OSCInPort`；不占用 VRChat 的 9000/9001，也无需用户配置。
  - 端口覆盖：不读写 VRCFT 的 `LocalSettings.json`。`VrcftRuntime` 用 `--out-port` / `--in-port` / `--address 127.0.0.1` 传参，宿主 `HostLocalSettingsService` 只对 `OSCOutPort` / `OSCInPort` / `OSCAddress` 三个键做内存读写覆盖（保存直接忽略），文件始终保持默认 `9000` / `9001` / `127.0.0.1`。
  - 子进程：`CreateProcessW` 以 `dotnet.exe "<释放目录>\VrcftHost.dll" --log-file ... --image-dir ... --registry-dir ... --out-port ... --in-port ... --address 127.0.0.1 --stop-file ... --status-file ... --parent-pid <Keel 宿主 pid>` 启动（`CREATE_NO_WINDOW`，工作目录为释放目录）；`GetExitCodeProcess == STILL_ACTIVE` 判断存活；停止时先写 `vrcft-host.stop` 等宿主优雅退出（最多 2.5 秒），超时再 `TerminateProcess` + 等 1 秒 + `CloseHandle`。宿主异常退出时由轮询发现；存活不足 10 秒视为崩溃，按 2s→4s→…→30s 指数退避重启，存活满 10 秒后清零计数。
  - 控制消息：轮询期间把 vrc-panel 的 `currentAvatar().id`（优先 OSC `/avatar/change`，缺失时回退 `/auth/user` 的 `currentAvatar`）以 `/avatar/change`（String）发给宿主的 `OSCInPort`，让 Core 按其模型参数表映射参数地址；若启动 8 秒后仍未解析到任何 `/avatar/parameters/` 表情参数（注意宿主启动阶段会先发两条会被过滤的 `/tracking/...` 原生参数，不能按原始 UDP 包数判断），则发一次 `/vrcft/settings/forceRelevant`（`T`）兜底。
- 转发：`VrcftOscReceiver` 收 UDP 单条或 `#bundle`（含嵌套），`OscPacket` 只解析 `/avatar/parameters/` 下的单值 `f`/`i`/`T`/`F`/`s` 消息并保留原始 OSC 数据包（`VrcftOscPacket.raw`），多值结构消息与其它地址忽略；约每 20ms 合并同地址最新原始包，由 `VrcftOscRelayFrame` 打包成 `[4 字节小端长度][原始包]` 帧，经 Keel `Message(target="vrc-panel", channel="vrc-panel/osc-relay-v1")` 的 `BinaryFrame` 原始字节段投给 vrc-panel（**不走 @PublicApi / CBOR**）。vrc-panel 在 `onMessage` 收帧后异步调用 `OscService.sendRawPackets` 沿其 OSC 路由发往 VRChat。未启用或未连接 vrc-panel 时不启动宿主与监听。
- 控制面板：仿 VRCFT WinUI 的紧凑图标侧栏（主页 / 输出 / 官方模块库 / 追踪设置）与大标题内容区；`snapshot.provisioning` 为 true 时主页切换为“正在等待运行时下载”进度页。主页对应官方 `MainPage.xaml`（模块卡片取自 `snapshot.modules` 与 `moduleImages`、OSC状态、模型状态）；输出与设置对应官方 `OutputPage.xaml` / `SettingsPage.xaml`。追踪能力（眼追/面捕）由宿主结构化状态的 `eyeTrackingActive` / `faceTrackingActive` 决定，不从日志文本或参数名前缀猜测；`logs` 合并插件事件与宿主日志尾部（`VrcftTextFile.readTail`），仅供输出页查看。
- 官方模块库：`RegistryBridge` 复用官方 Core 的 `ModuleDataService` / `ModuleInstaller`，写 `registry/registry.json`，消费 `registry/commands/*.txt`（插件按递增序号命名并先写 `.tmp` 再 `rename`；宿主启动时清理残留命令并按文件名顺序读取删除）；面板通过 `moduleAction(command)` 发送 `refresh` / `install|<id>` / `uninstall|<id>` / `rate|<id>|<1-5>`。拖入 `.zip` 时 wasm `ZipDrop.kt` 读文件转 base64，`moduleAction("uploadzip|name|base64")` 由插件落盘后通知宿主 `installzip|<zip 路径>`，宿主调用 `ModuleInstaller.InstallLocalModule` 安装并重载模块。
- 插件源码位于 `src/nativeMain/kotlin/`（因使用平台 API）；`commonMain` 只留 `plugin.json` 资源。`kotlin.sourceSets.all` 开启 `ExperimentalForeignApi` opt-in。
- PublicApi 使用：
  - `context.vrcPanelPluginOrNull` / `context.vrcPanelPlugin` 等目录查找**只能在插件 Worker 线程**调用（`onEnable` 或 `ctx.onWorker { }`）；在 IO 协程里直接调用会触发 `HostLink` 非 Worker 线程告警并走阻塞兜底。
  - 取到代理后，`currentAvatar()` 等控制面 `suspend` 方法走异步桥，可在 IO 协程中轮询；`sendOscMessages(...)` 仅保留兼容/低频，高频大量参数不要走它（CBOR 在 K/N 上对 ~30KB 载荷单次调用可达百毫秒级），改用 `ctx.server.messenger.post(Message(...))` 的原始字节通道。
  - 轮盘扩展项：`onEnable` 在 Worker 线程查找 `keelXrUiPluginOrNull`。检测到 `keel-xr-ui` 宿主时，`updateWheelEntry()` 经 `KeelXrUiPlugin.updateWheelDeclaration` 声明 `WheelDeclaration(pluginId="vrc-vrcft", slots=[vrc-vrcft.open(面捕：开/关, action=toggle)])`，`onMessage` 处理 `keel-xr/wheel-event` 的 `WheelEvent.SlotSelected`（`pluginId == "vrc-vrcft"`）并取反 `VrcftSettings.enabled`、持久化并 `refreshPanelState()`；`onDisable` 用独立协程 `removeWheelDeclaration("vrc-vrcft")`。宿主缺席时回退旧链路：`refreshPanelState()` 调用 `vrc-panel.registerWheelEntry(VrcPanelWheelEntry(key="vrc-vrcft.toggle", ...))`，`onMessage` 处理 `vrc-panel/wheel-event` 的 JSON `VrcPanelWheelEvent`，停用调用 `unregisterWheelEntry`。
  - `vrc-panel` 未加载时返回 null（降级为“不可用”状态），不要抛异常打断插件启用。
- 打开终端：`Message(target = "console", channel = "console", payload = "open".encodeToByteArray())`，不自带终端窗口。
- 退出：不调用 `ExitProcess`；`onDisable` 取消轮询协程、写 stop 文件让宿主优雅退出（最多等 2.5 秒，超时强杀）并释放 OSC 接收 socket。
- 资源同步任务 `copyUi` 必须同时挂在 `keelPackage` / `keelPackageRelease` / `keelPrepareRun`。
- Kotlin 注释里不要出现 `/*`（K/N 块注释可嵌套，打包可能吞掉后续代码）。

## 4. 数据契约

- Kotlin 模型唯一真源：`core/src/commonMain/kotlin/moe/lolosia/vrcft/model/`（`VrcftSettings`、`VrcftSnapshot`、`VrcftParameterValue`）；端口 `port/VrcftPort.kt`；UI 契约 `api/VrcftUiApi.kt`（`@UiApi("vrcft")`）。
  - `VrcftSettings`：`enabled`。
  - `VrcftSnapshot`：`enabled`、`panelAvailable`、`avatarId`、`status`、`lastError`、`provisioning`、`provisioningMessage`、`provisioningProgress`（-1 未知，0..100）、`dotnetRuntime`（运行时描述）、`runtimeRunning`、`runtimePid`、`listening`、`listenPort`（实际分配端口）、`packetsReceived`、`lastPacketAgeMs`（-1 表示从未收到）、`parameterCount`、`parametersReceived`、`parametersForwarded`、`recentParameters`（最近 12 条 `名称=值` 摘要）、`parameters`（`List<VrcftParameterValue>`，按名称排序的全部参数当前值）、`logs`（插件事件 + 宿主日志尾部）、`modules`（`List<VrcftModuleStatus>`，来自 `host-status.json`）、`hostStatusReady`、`trackingActive`、`eyeTrackingActive`、`faceTrackingActive`、`moduleImages`（模块名 → base64 PNG，来自宿主导出的 `StaticImages`，按文件大小变化或每 30 秒重新读取）、`registry`（`VrcftRegistryState`，官方模块库列表/加载/错误/消息）。
  - 宿主结构化状态模型：`VrcftHostStatus`（pid、updatedAt、eyeStatus/expressionStatus、eyeTrackingActive/faceTrackingActive/trackingActive、modules）与 `VrcftModuleStatus`（name、active、usingEye、usingExpression）。
- 跨插件输入契约来自 `vrc-panel-api`：`VrcPanelOscKind`、`VrcPanelOscMessage`（`moe.lolosia.vrcpanel.api`）与镜像类型 `moe.lolosia.vrcpanel.plugin.VrcPanelPlugin`；不要在本插件重复定义，也不要在源码里复制其镜像。
- 高频 OSC 原始包协议：`Message.target = "vrc-panel"`、`channel = "vrc-panel/osc-relay-v1"`，载荷为连续 `[4 字节小端长度][原始 OSC 包]`；编码见 `VrcftOscRelayFrame`，接收解码与发送见 vrc-panel 的 `VrcPanelOscRelay` / `OscService.sendRawPackets`，两侧改动必须同步。
- 上游 VRCFT 输出的 `/avatar/parameters/` 地址按原样转发（直通）；参数重映射由 VRCFT 自身按其模型参数表完成，本插件不复制表达式映射表。
- 修改 `@UiApi` / DTO 时，同步更新 `ui/` 适配器、插件 service、本文档与 `doc/项目记忆.md`。

## 5. 构建与验证（从总仓根 `keel-vrc/` 执行）

```powershell
# 快速编译
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs

# 插件包
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackageRelease

# 开发启动（同进程加载 console、webview、ovr-mock 与同仓 vrc-panel 的 .keel）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

- 前置：`E:\Dev\Kotlin\keel` 已 `publishAllToMavenLocal`；同仓 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate` 由 `:vrc-panel:vrc-panel-api` 自动依赖；构建薄宿主需要 PATH 中有 .NET SDK 10（`dotnet`）。
- `runPluginFile` 同时指向同仓 `vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel` 与 sibling `../keel-xr/ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel`（可用 `-Pkeel.xr.dir=<path>` 覆盖；vrc-panel 的开发桌面模式需要 ovr-mock 物化 mock `openvr_api.dll`），`keelPrepareRun` 显式依赖 vrc-panel 打包与根任务 `keelXrOvrMockPackage`。
- 开发配置：`build/keel-run/config/plugins/<id>.yaml` 按 section 嵌套，例如 `vrcpanel:\n  runtimeMode: desktop`、`vrcft:\n  enabled: true`（section 与 `@UiApi`/配置 section 同名；flat 写法会被当成缺省）。
- 配置阶段 `keel-plugin-gradle-plugin` 可能提示 `plugin.json 的 requires 里有未登记的能力：vrc-panel`：这是其内置能力映射表不含第三方插件 id 所致；`runPluginFile` 已提供同仓 `.keel`，不影响运行。
- `keelRun` 不带 `-Pkeel.run.serveMs=...` 时保持运行；带 `9000` 会在 9 秒后自动退出。
- 内嵌运行时前置：`keelPackage` / `keelPrepareRun` 会先跑 `fetchVrcft`（抽取 Core 到 `.cache/thirdparty/vrcft/5.1.1.0/core`，已缓存时复用；下载慢可设 `HTTPS_PROXY`）、`buildHost`（`dotnet build` 到 `build/vrcft-host`）与 `copyVrcft`。`.keel` 约 9MB。
- 改代码至少跑对应 `keelRun` 冒烟，确认日志出现 `已连接 VRC Panel 插件`、`WebView 窗口已启动：pages=vrc-panel/main, vrc-vrcft/main`；启用后还应出现 `内嵌 VRCFT 已启动：PID=...，OSC 输出→127.0.0.1:<自动端口>`、`VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底`、`收到 VRCFT 首包` 与退出时的 `内嵌 VRCFT 已停止（PID=...）`；宿主日志应出现 `shutting down (stop-file)` / `stopped`，且退出后无 `VrcftHost` 残留、`LocalSettings.json` 内容哈希不变；释放目录应出现每秒更新的 `host-status.json` 与 `registry/registry.json`。
- 崩溃重启退避冒烟：宿主启动后 10 秒内强杀其 `dotnet.exe` 进程，日志应出现 `内嵌 VRCFT 异常退出（PID=...），2 秒后重试`，约 2 秒后新 PID 启动；再次立即强杀应变为 `4 秒后重试`。
- 若改过插件资源但版本仍为 `0.1.0`，`keelRun` 的 `.cache/vrc-vrcft/0.1.0/<gen>/vrcft` 可能残留旧释放文件；冒烟前删除 `build/keel-run/.cache/vrc-vrcft` 强制重新物化。
- 高频转发实测（PICO Connect 面捕运行、每批 ~280 个原始 OSC 包）：`Message` 原始字节通道 `post` 平均约 75µs、flush 约 31Hz、vrc-panel `sendRawPackets` 约 6ms/帧，转发约 6274 条/秒（≈ 接收速率，`forwardError=none`）；若改回 `@PublicApi sendOscMessages`，实测单次约 170ms、转发仅约 1313 条/秒并出现 ~500ms 卡顿。
- 运行时准备路径冒烟：删除 `build/keel-run/data/vrc-vrcft/dotnet` 并临时让 `VrcftDotnet.findInstalled` 只查本地目录（或换一台没有 .NET 10 的机器），应看到 `未检测到 .NET 10 运行时，开始自动下载 10.0.16` → `已安装 .NET 运行时 10.0.16（本地目录）` → 宿主启动并由 `dataDir/dotnet/dotnet.exe` 运行；测完恢复系统探测逻辑。
- 端到端冒烟：把 `config/plugins/vrc-panel.yaml` 的 `oscPort` 临时指向本机空闲端口（如 9005），向 vrc-panel 监听端口 9001 发送 `/avatar/change avtr_...`（模拟 VRChat），在 9005 监听确认宿主输出的 `/avatar/parameters/...` 已转发；运行与退出前后确认 `%APPDATA%\VRCFaceTracking\...\LocalSettings.json` 的 `OSCOutPort`/`OSCInPort`/`OSCAddress` 始终为默认 `9000` / `9001` / `127.0.0.1`（插件不得改写），且没有残留 `dotnet.exe`（宿主进程）/`powershell.exe`。测完把 `oscPort` 改回 9000。
- 提交前 `git status` 不带入 `build/`、`.gradle/`、`.kotlin/`、`local.properties`、`node_modules/`、`dist/`、`.cache/`、`vrc-vrcft/host-csharp/bin/`、`vrc-vrcft/host-csharp/obj/`。

## 6. 代码风格

- Kotlin 官方风格，4 空格缩进；注释与用户文案用中文；不加 emoji。
- 不写多余 `public`；业务代码 import 可用通配，Compose 页面逐条 import。
- 注释只解释「为什么 / 约束 / 不变量」，不写改动历史；用 KDoc。
- 一个 `.kt` 一个顶层类型（class / object / interface / enum）；嵌套类随宿主；`private` 顶层辅助声明不受限。
- 展示文案只在一处维护，Kotlin 与 C++ 不重复写两份错误文案。
- C# 宿主（`host-csharp`）：只写我们自己的最小装配与 ILogger/设置等适配实现；不拷贝上游源码；脚本 `dotnet-runtime.ps1` 保持纯 ASCII（避免 Windows PowerShell 5.1 按 ANSI 解析 BOM-less 文件）。

## 7. 进一步阅读

- [doc/项目记忆.md](doc/项目记忆.md)
- 总仓规范：[../AGENTS.md](../AGENTS.md)
- 上游插件约定：[../vrc-panel/AGENTS.md](../vrc-panel/AGENTS.md)（提供 `vrc-panel-api` 与 OSC / 模型状态）
- 参考工程：`E:\Dev\Kotlin\keel\keel-template-ui`（最小 UI 模板）、`E:\Dev\Kotlin\keel\keel-example-dog`（消费 `@PublicApi` 的插件示例）
