# AGENTS.md —— vrc-panel 插件约定

> 位于 keel-vrc 总仓的 `vrc-panel/` 目录；系列级规范（单构建、版本、第三方依赖等）见 [../AGENTS.md](../AGENTS.md)。
> 本文件是 vrc-panel 的规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 需求与方案见 [doc/需求文档.md](doc/需求文档.md)；当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC Panel**：SteamVR 悬浮面板 + 桌面配置面板，提供 VRChat 好友位置浏览、一键加入/邀请、模型与 OSC 换装预设。
- 插件 id `vrc-panel`、包根 `moe.lolosia.vrcpanel`、Gradle 工程名 `vrc-panel`、版本 `0.1.0`；`@UiApi` id `vrcpanel`；配置 section `vrcpanel`。
- 对外扩展契约：`vrc-panel/keel-plugin-vrcpanel/api/`（Gradle 工程 `:vrc-panel:vrc-panel-api`）由 `@PublicApi` 机制经 `keelApiGenerate` + `keel.plugin.api` 生成并发布为 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`；同仓扩展插件 `vrc-vrcft/`（`:vrc-vrcft:*`，id `vrc-vrcft`）直接依赖该工程，消费 `VrcPanelPlugin.avatarId()` / `sendOscMessages(...)`；外部独立插件经 `publishToMavenLocal` 的 Maven 坐标消费。`vrc-panel` 不反向依赖扩展插件内部实现。
- 形态：**C/C++ 混合 + OpenVR** 的 Keel 工程：K/N 插件 + Compose wasmJs 控制面板 + `keel-plugin-webview` 通用 WebView2 壳 + 原生 DLL `vrcp_engine.dll`（OpenVR 悬浮窗 / RmlUi 离屏渲染 / VR 输入）。
  - `vrcp_engine.dll` 支持两种显示模式（设置 `displayMode`）：
    - `openvr`：创建 SteamVR Dashboard 悬浮窗（Add-ons 入口，激光指针可交互）与 HMD 跟随悬浮窗（只读展示），RmlUi 渲染到 D3D11 离屏纹理后以 `TextureType_DirectX` 提交 `IVROverlay`。
    - `window`：用同一套 RmlUi 数据模型与动作协议打开 **Win32 + D3D11 桌面预览窗口**；无 VR 时使用，也是 OpenVR 启动失败（SteamVR 未启动 / 头显未连接 / 初始化失败）时插件的自动回退。
    - 两者都不是 Keel 控制面板（控制面板仍是 Compose wasmJs，负责登录、2FA、设置与状态）。
- 交付形态：单 exe `VrcPanel.exe`（`appId = "Keel"`、`dataMode = USERDATA`，数据根 `%LOCALAPPDATA%\Keel`）；另支持 `Keel.exe --plugins plugins` 目录模式。
- 长驻边界：
  - `native/`：OpenVR Overlay（Dashboard / HMD / 手腕 / 全局快捷键 action manifest）、RmlUi(D3D11 离屏) 渲染、VR 指针/手柄输入；不认知 VRChat API。
  - `keel-plugin-vrcpanel/`：VRChat API / Pipeline WS / 日志监听 / OSC 收发 / OSCQuery / 预设与缓存存储 / 深链与邀请；不直接触碰 OpenVR。
  - 跨层唯一真源：`native/include/vrcp_engine.h` 的 C ABI。

## 1. 目录与边界

```text
vrc-panel/                            （总仓 keel-vrc 下的插件组目录，Gradle 路径前缀 :vrc-panel:）
├── core/                             纯 KMP 共享模型 DTO、VrcPanelPort、@UiApi 契约（无平台 API、无 Compose）
├── ui/                               Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock）
├── native/                           C++ 引擎：CMake 独立构建，只暴露 vrcp_engine.h 的 C ABI，含 openvr.h
├── keel-plugin-vrcpanel/             唯一 @KeelPluginMain 入口 + plugin.json + cinterop + 资源打包
│   └── api/                          :vrc-panel:vrc-panel-api 子工程：@PublicApi 镜像/代理/Key/访问器（生成物，自写 build.gradle.kts）
├── AGENTS.md / README.md
└── doc/                              需求文档.md、项目记忆.md
```

硬性边界：

- `core` 不引用平台 API / Compose / 文件系统。
- `ui` 只通过 `VrcPanelPort` 端口取数据，不直接写业务状态机；不写自研 WebView bridge / `bridge.js` / 全局变量桥。
- `native` 不认知 Kotlin；`core` 不认知 C++；跨层只走 `native/include/vrcp_engine.h`。
- `keel-plugin-vrcpanel` 只依赖 `keel-api` / `keel-ui` / `core` 与 `*-api` 契约库，禁止反向依赖 `keel-host`。
- **悬浮窗 UI 用 RmlUi + RML/RCSS**（在 `native/` 内），不用 WebView/CEF 渲染 VR 悬浮窗；**桌面配置面板用 Compose wasmJs**（由 `keel-plugin-webview` 托管），不打包私有 `*_webview.dll` / `WebView2Loader.dll`。
- **安全红线**：不读写 VRChat 进程内存、不注入游戏进程；不读取/解密 VRCX 的 `cookies` / `savedcredentials`；不抓取第三方凭据；凭据只存 DPAPI 加密结果，日志与仓库不出现 cookie/token/密码。
- VRCX 仅作为**可选的只读缓存增强**：`%APPDATA%\VRCX\VRCX.sqlite3` 不存在、被锁或表结构变化时必须静默跳过，不得影响主流程。
- `lolosia-backend` 不是 Keel 工程，只作代码规则与 RmlUi 实现参考，不引入其模块或构建系统；第三方解码库（freetype/png/jpeg/webp/zlib）如需要再按需引入并记录来源。

## 2. 版本与依赖

- 版本唯一来源 `gradle/libs.versions.toml`：Kotlin `2.4.20`、KSP `2.3.12`、Compose `1.11.1`、kotlinx-serialization `1.11.0`、coroutines `1.11.0`、keel `0.3.0-SNAPSHOT`。
- keel 工件从本机 mavenLocal 解析，先确保 `E:\Dev\Kotlin\keel` 执行过 `publishAllToMavenLocal`。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件 0.1.0）。
- 总仓根 `build.gradle.kts` 的 `allprojects { version = keelVersion }` 只为 `keel.plugin.api` 发布 `vrc-panel-api` 时与 `keel-api` 同版本；插件模块自身仍显式 `version = "0.1.0"`。
- `:vrc-panel:vrc-panel-api` 的 `build.gradle.kts` 显式让编译任务依赖 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate`：多模块下 `keel.plugin.api` 只按 `rootProject` 查找该任务。
- 新增依赖先改 catalog，不在子模块写死版本；Kotlin 侧不引 Ktor/libcurl 等，外发 HTTP 优先用 `keel-api` 提供的 `ctx.http` / `WebClient`（若能力不足需在记忆文档记录原因）。
  - 现状偏差：VRChat API 与 Pipeline 由插件自带的 WinHTTP 传输（`WinHttpTransport` / `PipelineClient`）直连，原因与已验证结果见 `doc/项目记忆.md`：Host 的 Ktor WinHttp 引擎不能指定程序内代理，且在 IPv6 被黑洞的双栈网络会卡住；Keel WebSocket 的信封格式还会丢掉 VRChat Pipeline 原始帧。后续若 `ctx.http` 支持代理/原始帧再切回。
- C++ 依赖只走 CMake 链接系统库或随包第三方源码；`openvr.h` 唯一来源 `native/include/openvr/openvr.h`（来自 `ovr-translate` 拷贝）。

## 3. 插件与 keel 约定

- `plugin.json`：`id = "vrc-panel"`、`abiVersion = 1`、`entry = "keel_plugin_worker_main"`、`lib.mingwX64 = "lib/mingwX64/keel_plugin_vrcpanel.dll"`、`resources = "resources/"`。
- `@UiApi("vrcpanel")` 方法必须 `suspend`、0 或 1 个参数、不能 nullable / 泛型 / 直接集合；返回 `String` 时空串表示成功、非空为可展示错误。
- `onLoad`：`context.ui.register(UiPage(...))` + `context.ui.provide(VrcPanelUiDispatcher(service))`；`onDisable`：`unprovide("vrcpanel")` + `unregister("main")`，并停止后台任务/原生引擎。
- 配置：section `vrcpanel`，经 `context.config.read/write` + `save()` 持久化到 `config/plugins/vrc-panel.yaml`；不要自建用户目录。
- 资源：`context.materialize("native")`、`context.dataDir`；不硬编码 `%APPDATA%` / 程序目录；原生 DLL 不要在后台线程仍可能回调时卸载。
- 打开终端：`Message(target = "console", channel = "console", payload = "open".encodeToByteArray())`，不自带终端窗口。
- 线程：`onLoad/onEnable/onDisable/onMessage` 在 Worker 线程；IO / 网络用 `ctx.dispatchers.io`，大批同步读用 `ctx.onWorker`；UI RPC 的 `suspend` 方法不要长时间阻塞线程。
- 退出：不调用 `ExitProcess`；由通用壳/宿主优雅停机；`onDisable` 有界退出。
- 资源同步任务 `copyNative` / `copyUi` 必须同时挂在 `keelPackage` / `keelPackageRelease` / `keelPrepareRun`。
- Kotlin 注释里不要出现 `/*`（K/N 块注释可嵌套，打包可能吞掉后续代码）。

## 4. 数据契约

- Kotlin 模型唯一真源：`core/src/commonMain/kotlin/moe/lolosia/vrcpanel/model/`（`VrcPanelSettings`、`VrcPanelSnapshot`、`OutfitStateDto`、`OscParamView`、`OscPresetView`、`PresetRef`、`SavePresetRequest`），端口 `port/VrcPanelPort.kt`，UI 契约 `api/VrcPanelUiApi.kt`。
- C ABI 唯一来源：`native/include/vrcp_engine.h`（`vrcp_config`、`vrcp_engine_start/stop/is_running/last_error`、`vrcp_ui_*`）；改字段先改头文件，再同步 `native/src/vrcp_engine.cpp`、`native/src/vrcp_internal.h` 与插件侧封装。宽字段靠前，总大小保持 8 字节倍数，字符串定长 UTF-8，错误统一“返回码 + `vrcp_engine_last_error()`”。
- RmlUi 面板公共代码在 `native/src/vrcp_panel.{h,cpp}`（字体、模型绑定、文档装载、动作回调），桌面窗口 `native/src/vrcp_ui.cpp` 与 OpenVR 悬浮窗 `native/src/vrcp_openvr.cpp` 共用；改面板/模型只改公共代码与 `native/ui/`。
- RmlUi 数据模型 / action 命名（`native/ui/panel.rml` 与 `native/src/vrcp_panel.cpp`、`keel-plugin-vrcpanel/.../EngineApi.kt` 必须同步维护）：
  - 模型 `main` 标量：`account`、`status`、`summary`、`notice`、`footer`、`emptyTitle`、`emptyDesc`；布尔：`loading`、`hasNotice`、`hasRows`、`empty`；数组：`instances`。
  - 行结构 `vrcp_instance_row`：`key`（主动作参数）、`title`、`meta`、`friends`、`primary_action`/`primary_label`、`secondary_action`/`secondary_label`/`secondary_arg`。按钮文案与动作由行自带，RML 只绑定字段，方便好友页/换装页/后续页面复用同一列表。
  - 动作（`data-event-click="action('name', arg)"` → `vrcp_ui_action_callback`）：`refresh`、`join`（arg=location）、`request-invite`（arg=userId）、`show-friends`、`show-outfits`、`save-preset`、`apply-preset`（arg=presetId）、`delete-preset`（arg=presetId）、`toggle-mute`、`apply-preset-index`（arg=0/1/2，取当前模型按保存顺序的预设）。
  - 径向轮盘（`native/ui/wheel.rml` / `wheel.rcss`，上下文与数据模型均名 `wheel`，512×512 透明纹理）：字段 `label0`~`label7`、`active0`~`active7`、`centerLabel`；扇区编号 0=右、逆时针每 45° 一个（1=右上、2=上、3=左上、4=左、5=左下、6=下、7=右下）。扇区文案/动作/参数只在 `vrcp_panel.cpp` 的 `kWheelSectors` 维护，默认：右=静音（`toggle-mute`）、右上/左上/左下=预设 1/2/3（`apply-preset-index`）、上=保存穿着、左=刷新好友、下=换装页、右下=好友页；中心死区松手取消，`centerLabel` 仅在高亮时显示扇区名（无高亮时为空，中心容器用 flex 居中）。光标元素 `#cursor` 由 `PanelSession::SetWheelCursor(nx, ny)` 按归一化位移改 `left/top`（最大半径 120px，停在扇区按钮内侧不挡文字）。RCSS 的 `rgba()` 第 4 个参数是 0~255 整数（写小数会导致透明/不渲染）。
  - 所有文本按 UTF-8 字节截断后再写入 C ABI（避免截断半个中文字符）；RmlUi 只在窗口线程访问，跨线程模型更新经 `TouchModel()` + `WM_APP` 唤醒合并。
- OpenVR 悬浮窗约定（`native/src/vrcp_openvr.cpp`）：
  - `openvr_api.dll` 运行时从设置 `openvr_dll` 或注册表 / SteamVR 安装目录动态加载，不硬链接；`VR_InitInternal2` 使用 `VRApplication_Overlay`，初始化前先检查 `VR_IsRuntimeInstalled`/`VR_IsHmdPresent`。
  - Dashboard 悬浮窗 key `moe.lolosia.vrcpanel.main`（`CreateDashboardOverlay`，输入方式 Mouse + `SendVRDiscreteScrollEvents`，鼠标坐标左下原点转 RmlUi 左上原点，Dashboard 宽度为 HMD 基准宽度 × 2）；HMD 悬浮窗 key `moe.lolosia.vrcpanel.hmd`（仅 `overlay_enabled` 非 0 时创建，相对 HMD，位移 `overlay_offset_x/y`、距离 `overlay_distance`、宽度 `1.25m * overlay_scale`、透明度 `overlay_opacity`）；轮盘悬浮窗 key `moe.lolosia.vrcpanel.wheel`（`wheel_enabled` 非 0 时创建，透明预乘 alpha 纹理，`VROverlayFlags_IsPremultiplied`，按住动作时用 `SetOverlayTransformAbsolute` 放到 HMD 前方 0.62m）。不自动调用 `ShowDashboard`，入口常驻 SteamVR Dashboard → Add-ons → VRC Panel。
  - 左 X 轮盘输入走 OpenVR Input：启动时把动作清单写到 `dataDir/openvr/vrcp_actions.json` 与 `vrcp_bindings_oculus_touch.json`（默认绑定 `/user/hand/left/input/x/click` → `/actions/vrcp/in/OpenWheel`），调用 `IVRInput::SetActionManifestPath` 并在每帧 `UpdateActionState/GetDigitalActionData`。**SteamVR 不支持 Overlay 拦截发给 VRChat 的按键**，用户必须先在 VRChat 的控制器绑定中解绑左 X 静音；轮盘选择在松手时经 `vrcp_ui_action_callback` 派发。手柄位移用按下时的左手柄位置作原点、HMD **Yaw 平面**（世界竖直向上 + 水平右向）投影，不跟随视线俯仰/横滚；轮盘位置/朝向只在按下第一帧按当时 HMD 视线设置一次（之后固定在世界空间，按住期间不再跟随头部）：`HorizonLockedBasis` 地平线锁定公告板（朝向 `forward = HMD 前向全量`，低头/抬头都在视野内；`right = normalize(forward × 世界 up)` 保持水平、不随歪头 Roll 倾斜；`up = right × forward`），位置 = HMD 位置 + `forward × 0.62m` + `up × (-0.02m)`。光标偏移 = 位移投影 + 手柄朝向（前向 `-Z`）在轮盘平面上的变化量（相对按下瞬间，增益 `kWheelAimGainMeters = 0.16m`），再限幅到 0.15m；位移上限 0.15m（0.06m 以内为死区），超出后把原点向手柄方向拖动（指针贴边，往回 0.15m 即可回死区）。VRChat 的 OSC 输入按钮按 Int 1/0 处理：静音发送 `/input/Voice` Int 0 → 150ms → 1 → 150ms → 0（先复位再 0→1 触发切换，已真机验证可切换静音），需要 VRChat 设置「切换语音（Toggle Voice）」开启（本机注册表 `VRC_INPUT_TALK_TOGGLE=1`）。
  - 离屏纹理 `DXGI_FORMAT_R8G8B8A8_UNORM`，渲染用 `RenderInterface_DX11::Clear/BeginFrame/EndFrame`，仅在模型变化、输入事件或 RmlUi 要求动画更新时重绘。
  - 诊断：`dataDir/openvr.log` 记录初始化/纹理/显示/轮盘展开与选择事件；环境变量 `VRCP_OVERLAY_DUMP=1` 时导出 `dataDir/overlay-preview.bmp` 与 `overlay-wheel-preview.bmp`（32 位 BMP）用于无头显核对渲染。
  - 入口缩略图 `native/ui/icon.png`（随 `copyNativeUi` 进入插件资源，缺失时 SteamVR 显示默认占位）。
- `vrcp_engine_start` 初始化失败时必须先 join 失败线程再返回错误，避免插件紧接着回退 `window` 模式时撞上 `VRCP_E_ALREADY_RUNNING`；失败原因始终写入 `vrcp_engine_last_error()`，插件在 `overlayError` 展示并回退桌面窗口。
- 外部链接（`vrchat://launch`）必须经 `explorer.exe`（shell）转发打开，不要直接 `ShellExecuteW(url)`：直接打开会让 VRChat 成为 `keel-host` 的子进程，停止/重启调试宿主（进程树清理）时会把运行中的游戏一起结束。
- 换装数据：预设保存在 `dataDir/osc-presets.json`（按 `avatarId` 归属，记录 `lastUsed`），不改 VRChat 自身配置；VRChat 生成的 `Avatars/<avtr>.json` 带 UTF-8 BOM，解析前必须去掉；`/avatar/change` 回调需在 OSC 接收协程内**顺序 await** 完成模型加载，再处理后续参数回显，避免清空刚收到的参数值。
- OSC 编码：地址与类型标签字符串必须以 NUL 结尾并补齐到 4 字节边界；长度恰好是 4 的倍数时仍须补满 4 个 0（`/input/Voice` 长 12 字节，曾因只补 0 个 0 漏掉 NUL 导致 VRChat 收不到；`/input/Jump`、`/input/QuickMenuToggleLeft`、`/chatbox/input` 长度非 4 倍数而侥幸正常）。Kotlin 与任何测试脚本都要用 `repeat(4 - bytes.size % 4) { add(0) }`。
- `@PublicApi` 扩展契约（供同仓 `vrc-vrcft` 与外部插件依赖）：
  - 声明写在 `keel-plugin-vrcpanel/src/nativeMain/kotlin/moe/lolosia/vrcpanel/plugin/VrcPanelPlugin.kt` 的 `@PublicApi suspend fun`，DTO 在 `src/nativeMain/.../api/`（`VrcPanelOscKind`、`VrcPanelOscMessage`，同时 `@PublicApi` + `@Serializable`）。
  - 生成物在 `keel-plugin-vrcpanel/api/build/generated/keel/api/`（接口镜像、`VrcPanelPluginProxy`、`VrcPanelPluginKey`、`VrcPanelPluginAccessor`），不要手改、不要复制进源码；编译 `:vrc-panel:vrc-panel-api` 前会先跑 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate`。
  - 当前暴露：`avatarId(): String`（最近一次 `/avatar/change`）、`sendOscMessages(List<VrcPanelOscMessage>): String`（地址 `/` 开头按完整地址，否则补 `/avatar/parameters/`；空串成功）；消费方用 `context.vrcPanelPlugin` / `context.vrcPanelPluginOrNull`。
  - 消费方必须在 Worker 线程（`onEnable` 或 `ctx.onWorker`）做目录查找；`suspend` 代理方法走异步桥。
  - 同仓 `vrc-vrcft` 通过 `api(project(":vrc-panel:vrc-panel-api"))` 消费，改动后一次构建即可验证；发布给外部插件时执行 `.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal`。
- 修改 `@UiApi` / DTO / C ABI 时，同步更新 `ui/` 适配器、插件 service、本文档与 `doc/项目记忆.md`。

## 5. 构建与验证（从总仓根 `keel-vrc/` 执行）

```powershell
# 快速编译
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs

# 原生库（脚本会自动找 VS 自带 cmake；可加 -Pnative.cmake=... / -Pnative.generator=...）
.\gradlew.bat :vrc-panel:native:nativeBuild

# 对外 @PublicApi 契约工件（发布到本机 mavenLocal，供外部独立扩展插件依赖；同仓 vrc-vrcft 直接工程依赖）
.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal

# 插件包 / 单 exe / 开发启动
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelExecutableMingwX64
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=8000" "-Pkeel.run.port=off"
```

- 改代码至少跑对应 `keelRun` 冒烟；改 C ABI 必须真实调用一次；改面板必须验证 WebView2 页面 RPC；改原生渲染必须真机（SteamVR）验证。
- 环境：JDK 21、Visual Studio（2022 Community 或 18）、CMake、WebView2 Runtime、SteamVR；Node/pnpm 由 wasm 构建自动使用。
- 本机工具链注意：`native/build.gradle.kts` 会把候选 Visual Studio 生成器与当前 `cmake --help` 支持的生成器取交集（本机 PATH 的 CMake 3.31.5 不支持 `Visual Studio 18 2026`，自动落到 `Visual Studio 17 2022`）；也可用 `-Pnative.cmake=...` / `-Pnative.generator=...` 覆盖。`keelRun` 不带 `-Pkeel.run.serveMs=...` 时保持运行，带 8000 会在 8 秒后自动退出。
- 目录迁移后若 CMake 报 `CMakeCache.txt directory ... is different`，删除 `vrc-panel/native/build/cmake` 重新配置即可。
- 提交前 `git status` 不带入 `build/`、`.gradle/`、`.kotlin/`、`local.properties`、`node_modules/`、`dist/`、`work/`、`release/`。

## 6. 代码风格

- Kotlin 官方风格，4 空格缩进；注释与用户文案用中文；不加 emoji。
- 不写多余 `public`；业务代码 import 可用通配，Compose 页面逐条 import。
- 注释只解释「为什么 / 约束 / 不变量」，不写改动历史；用 KDoc。
- 一个 `.kt` 一个顶层类型（class / object / interface / enum）；嵌套类随宿主；`private` 顶层辅助声明不受限。
- C++：C++17；`/utf-8 /W4 /permissive-`；头文件用 `extern "C"` 暴露 C ABI；不跨边界传 C++ 类型/STL 容器；出错返回码 + 文本消息；后台线程有界停止。
- 展示文案只在一处维护，Kotlin 与 C++ 不重复写两份错误文案。
- 凭据、cookie、token、真实 API key、内网地址不入库；示例用占位符。

## 7. 进一步阅读

- [doc/需求文档.md](doc/需求文档.md)
- [doc/项目记忆.md](doc/项目记忆.md)
- 参考工程：`E:\Dev\Kotlin\ovr-translate`（Keel OpenVR 混合工程模板）、`E:\Dev\Kotlin\keel\keel-template-ui`、`E:\Dev\Kotlin\lolosia-keel-plugins`（Keel 插件约定）、`E:\Dev\Kotlin\lolosia-backend`（RmlUi 实现与代码规则参考，非 Keel 工程）
