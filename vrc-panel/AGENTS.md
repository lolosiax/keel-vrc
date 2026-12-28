# AGENTS.md —— vrc-panel 插件约定

> 位于 keel-vrc 总仓的 `vrc-panel/` 目录；系列级规范（单构建、版本、第三方依赖等）见 [../AGENTS.md](../AGENTS.md)。
> 本文件是 vrc-panel 的规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 需求与方案见 [doc/需求文档.md](doc/需求文档.md)；当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC Panel**：SteamVR 悬浮面板 + 桌面配置面板，提供 VRChat 好友位置浏览、一键加入/邀请、模型与 OSC 换装预设。
- 插件 id `vrc-panel`、包根 `moe.lolosia.vrcpanel`、Gradle 工程名 `vrc-panel`、版本 `0.1.0`；`@UiApi` id `vrcpanel`；配置 section `vrcpanel`。
- 对外扩展契约：`vrc-panel/keel-plugin-vrcpanel/api/`（Gradle 工程 `:vrc-panel:vrc-panel-api`）由 `@PublicApi` 机制经 `keelApiGenerate` + `keel.plugin.api` 生成并发布为 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`；同仓扩展插件 `vrc-vrcft/`（`:vrc-vrcft:*`，id `vrc-vrcft`）直接依赖该工程，消费 `VrcPanelPlugin.avatarId()` / `sendOscMessages(...)`；外部独立插件经 `publishToMavenLocal` 的 Maven 坐标消费。`vrc-panel` 不反向依赖扩展插件内部实现。
- 形态：**C/C++ 混合 + OpenVR** 的 Keel 工程：K/N 插件 + Compose wasmJs 配置面板 + `keel-plugin-webview` 通用 WebView2 壳 + 原生 DLL `vrcp_engine.dll`（OpenVR 悬浮窗 / RmlUi 离屏渲染 / 通用 surface 管理 / VR 输入）。**UI 已决定全部迁往 `keel-xr-ui` 并弃用 WebView/Compose/RmlUi**，迁移前不再扩展这些旧 UI；缺口与待办见 [doc/UI迁移到keel-xr-ui待办.md](../doc/UI迁移到keel-xr-ui待办.md)。
  - `vrcp_engine.dll` **只保留 OpenVR 后端**：创建 SteamVR Dashboard 悬浮窗（世界内 active 主菜单，`ShowDashboard` 唤出，激光指针可交互）、可选旧 HMD 跟随悬浮窗（`overlayEnabled` 默认 `false`）与轮盘悬浮窗。**默认把同进程 `keel-webview` 的实时 WebView 画面镜像到 Dashboard 悬浮窗**（`dashboardView = "webview"`，所有插件页面与开关都能在 VR 内操作，鼠标事件经 DevTools Protocol 注入页面）；RmlUi 渲染到 D3D11 离屏纹理后以 `TextureType_DirectX` 提交 `IVROverlay`，用于回退主面板、轮盘与插件 surface。旧桌面预览窗口（`vrcp_ui.cpp` / `displayMode=window`）已删除。
  - 轮盘为扁平 8 扇区注册表（0=右逆时针每 45°）：默认静音 / 主菜单 / 社交 / 实时翻译 / 面捕设置 / 服装设置，6、7 留空；扇区槽位由插件侧注册表经 `vrcp_wheel_set_slots` 推送，用户可在设置里自由勾选、排序与覆盖图标（`wheelLayout` / `wheelIcons`），空扇区不显示、不参与高亮/确认/震动。
  - 无 VR 调试由配置 `runtimeMode = "vr" | "desktop"` 决定：`vr` 使用真实 SteamVR 的 `openvr_api.dll`；`desktop` 加载 sibling `../keel-xr` 仓库的开发用 `ovr-mock-plugin`（通过 `runPluginFile` 只进开发启动）物化的 mock `openvr_api.dll`。发行 exe 不含 mock，选择 `desktop` 时给出明确错误，不会回退桌面窗口。
  - 操作面板只在 VR 悬浮窗中，默认直接镜像 Keel WebView 控制面板（Compose wasmJs 页面：VRC Panel / VRCFT / Translate 等统一入口）；WebView 不可用或超时无帧时回退内置 RmlUi 面板。`dashboardView` 可选 `webview`（默认）/ `native`。
- 交付形态：单 exe `VrcPanel.exe`（`appId = "Keel"`、`dataMode = USERDATA`，数据根 `%LOCALAPPDATA%\Keel`）；另支持 `Keel.exe --plugins plugins` 目录模式。
- 长驻边界：
  - `native/`：OpenVR Overlay（Dashboard / HMD / 轮盘 / 插件通用 surface）、RmlUi(D3D11 离屏) 渲染、VR 指针/手柄输入、低层 `vrcp_native_overlay_context` 逃逸口；不认知 VRChat API。
  - `keel-plugin-vrcpanel/`：VRChat API / Pipeline WS / 日志监听 / OSC 收发与路由表 / OSCQuery / 预设与缓存存储 / 深链与邀请 / overlay surface PublicApi 与事件转发；不直接触碰 OpenVR。
  - 跨层唯一真源：`native/include/vrcp_engine.h` 的 C ABI。

## 1. 目录与边界

```text
vrc-panel/                            （总仓 keel-vrc 下的插件组目录，Gradle 路径前缀 :vrc-panel:）
├── core/                             纯 KMP 共享模型 DTO、VrcPanelPort、@UiApi 契约（无平台 API、无 Compose）
├── ui/                               Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock）
├── native/                           C++ 引擎：CMake 独立构建，只暴露 vrcp_engine.h 的 C ABI；RmlUi/FreeType/openvr.h 由 tools/thirdparty 清单拉取到 .cache，不入库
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
- **VR 悬浮窗主画面默认镜像上游 `keel-plugin-webview` 的 WebView 帧**：`vrcp_engine.dll` 运行时动态解析同进程 `keel_webview.dll` 的镜像/输入导出，不硬链接、不打包私有 `*_webview.dll` / `WebView2Loader.dll`；**回退主面板、轮盘与插件 surface 仍用 RmlUi + RML/RCSS**（在 `native/` 内）。**控制面板/配置面板用 Compose wasmJs**（由 `keel-plugin-webview` 托管）。
- **安全红线**：不读写 VRChat 进程内存、不注入游戏进程；不读取/解密 VRCX 的 `cookies` / `savedcredentials`；不抓取第三方凭据；凭据只存 DPAPI 加密结果，日志与仓库不出现 cookie/token/密码。
- VRCX 仅作为**可选的只读缓存增强**：`%APPDATA%\VRCX\VRCX.sqlite3` 不存在、被锁或表结构变化时必须静默跳过，不得影响主流程。
- `lolosia-backend` 不是 Keel 工程，只作代码规则与 RmlUi 实现参考，不引入其模块或构建系统；第三方库（freetype/rmlui/openvr 等）按 `tools/thirdparty/manifest.json` 拉取到 `.cache/thirdparty` 并在根 `THIRD-PARTY-NOTICES.md` 记录，不提交源码/二进制。

## 2. 版本与依赖

- 版本唯一来源 `gradle/libs.versions.toml`：Kotlin `2.4.20`、KSP `2.3.12`、Compose `1.11.1`、kotlinx-serialization `1.11.0`、coroutines `1.11.0`、keel `0.3.0-SNAPSHOT`、keel-xr `0.3.0-SNAPSHOT`。
- keel 工件从本机 mavenLocal 解析，先确保 `E:\Dev\Kotlin\keel` 执行过 `publishAllToMavenLocal`；keel-xr 工件（`moe.lolosia.keel.xr:keel-xr-api` / `keel-xr-ui`、`moe.lolosia.keel:keel-plugin-xr-ui-api`、宿主插件 `moe.lolosia.keel.plugins:keel-plugin-xr-ui:0.3.0-SNAPSHOT@keel`）同样需 `E:\Dev\Kotlin\keel-xr` 先发布到 mavenLocal。`vrc-panel-api` 传递依赖 `keel-xr-api`。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件 0.1.0）。
- 总仓根 `build.gradle.kts` 的 `allprojects { version = keelVersion }` 只为 `keel.plugin.api` 发布 `vrc-panel-api` 时与 `keel-api` 同版本；插件模块自身仍显式 `version = "0.1.0"`。
- `:vrc-panel:vrc-panel-api` 的 `build.gradle.kts` 显式让编译任务依赖 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate`：多模块下 `keel.plugin.api` 只按 `rootProject` 查找该任务。
- 新增依赖先改 catalog，不在子模块写死版本；Kotlin 侧不引 Ktor/libcurl 等，外发 HTTP 优先用 `keel-api` 提供的 `ctx.http` / `WebClient`（若能力不足需在记忆文档记录原因）。
  - 现状偏差：VRChat API 与 Pipeline 由插件自带的 WinHTTP 传输（`WinHttpTransport` / `PipelineClient`）直连，原因与已验证结果见 `doc/项目记忆.md`：Host 的 Ktor WinHttp 引擎不能指定程序内代理，且在 IPv6 被黑洞的双栈网络会卡住；Keel WebSocket 的信封格式还会丢掉 VRChat Pipeline 原始帧。后续若 `ctx.http` 支持代理/原始帧再切回。
- C++ 依赖只走 CMake 链接系统库或构建期从 `.cache/thirdparty` 拉取的第三方（清单见 `tools/thirdparty/manifest.json`，不入库）：RmlUi 6.3、FreeType 2.15.0、`openvr.h` 2.18.4；不要在仓库里提交上游源码或头文件。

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
- C ABI 唯一来源：`native/include/vrcp_engine.h`（`vrcp_config`、`vrcp_engine_start/stop/is_running/last_error/show_dashboard`、`vrcp_ui_*`、`vrcp_surface_*`、`vrcp_wheel_set_slots`、`vrcp_haptic_pulse`、`vrcp_engine_get_native_context`）；改字段先改头文件，再同步 `native/src/vrcp_engine.cpp`、`native/src/vrcp_surfaces.cpp`、`native/src/vrcp_internal.h` 与插件侧 `EngineApi.kt`。宽字段靠前，总大小保持 8 字节倍数，字符串定长 UTF-8，错误统一“返回码 + `vrcp_engine_last_error()`”。
  - `vrcp_wheel_set_slots(const vrcp_wheel_slot* slots, int32_t count)`：按槽位索引替换 8 个根扇区；字段 `id`（空串=留空）/`label`/`description`/`icon`（图标名或 TGA 绝对路径）/`action`（空回退 `id`）/`arg`。
  - `vrcp_engine_show_dashboard()`：任意线程可调，渲染线程下一轮调用 `IVROverlay::ShowDashboard("moe.lolosia.vrcpanel.main")` 打开世界内主面板；mock 运行时置 Dashboard 可见。
  - `vrcp_config.webview_dashboard` 非 0（设置 `dashboardView = "webview"` 默认）时启用 WebView 镜像主画面；为 0（`"native"`）走内置 RmlUi 面板。
- WebView 镜像主画面（`native/src/vrcp_openvr.cpp`）：
  - 上游 `keel-plugin-webview` 的 `keel_webview.h` 新增导出 `keel_webview_mirror_set_enabled(enabled, fps)`、`keel_webview_mirror_copy_frame(known_seq, dst, capacity, width, height, seq)`、`keel_webview_input_pointer(action, x, y, button, wheel_delta)`；帧为 RGBA8（`width*4` 紧排行距，对应 `DXGI_FORMAT_R8G8B8A8_UNORM`），指针坐标为 0~1 归一化视口坐标，内部经 WebView2 CDP `Input.dispatchMouseEvent` 注入（不依赖桌面窗口焦点）；上游初始化前 3 秒忽略纯白帧避免 VR 面板闪白。
  - vrcp 侧用 `GetModuleHandleW(L"keel_webview.dll")` 动态解析导出并 `GetModuleHandleExW(FROM_ADDRESS)` 持模块引用（WebView 插件停用/重启不会留下悬空指针），12 fps 拉取最新帧，`UpdateSubresource` 上传到独立 D3D11 纹理后提交 Dashboard 与 HMD overlay；Dashboard 输入在镜像模式下转发给 WebView（移动/左右中键/滚轮），不再送给 RmlUi。WebView 不可用或超过 2.5s 无新帧自动回退 RmlUi 主面板，恢复后自动切回。`VRCP_OVERLAY_DUMP=1` 时每 4 帧导出 `overlay-webview-preview.bmp`。
  - 轮盘、插件 surface 与 RmlUi 回退面板不受影响；镜像模式下 RmlUi 主面板暂停渲染但模型继续同步。
- RmlUi 面板公共代码在 `native/src/vrcp_panel.{h,cpp}`（字体、模型绑定、文档装载、动作回调）；OpenVR 悬浮窗与通用 surface 在 `native/src/vrcp_openvr.cpp`，surface 写入侧在 `native/src/vrcp_surfaces.cpp`；改面板/模型只改公共代码与 `native/ui/`。
- 通用 overlay surface（MVVM）：
  - 对外契约复用上游 `keel-xr-api`：`VrcPanelOverlaySurface` 包裹 `OverlaySurfaceDescriptor`（key/title/宽高/显隐/交互/输入模式/`OverlayTransform`），事件回传 JSON 使用 `OverlaySurfaceEvent`；不再在 `vrc-panel-api` 里重复定义变换/事件 DTO。
  - C ABI：`vrcp_surface_create/destroy/set_document/view_model_*/resize/set_transform/set_visible/set_input/simulate_touch`；每个 surface 独立 RmlUi context 与 D3D11 纹理，文档只在 `rml/rcss` 变化时重载，模型按 revision 比较后仅对变化变量 `DirtyVariable`。`OverlayInputMode.cValue` 直接作为 `input_mode` 传给 C ABI。
  - RML 数据模型 `surface` 固定标量：`title`、`subtitle`、`status`、`source`、`target`、`original`、`translated`、`previous`、`note`、`error`；布尔：`hasError`、`hasContent`、`hasPrevious`、`rowsEmpty`（缺省可按字符串推导）；行数组 `rows` 字段 `key/title/meta/value/state/action/arg`。`data-event-click="action('name','arg')"` 与 touch/pointer 事件经 `vrcp_surface_event_callback` 入队，再通过 Keel Messenger `target = key 前缀（插件 id）`、channel `vrc-panel/overlay-event`、JSON 载荷 `OverlaySurfaceEvent` 回传所属插件。
  - 轮盘已迁移：检测到 `keel-xr-ui` 宿主（`-Pkeel.run.xrUi=true`，从 mavenLocal 加载）时，vrc-panel 把自己的槽位（静音固定左扇区、主菜单/社交/服装设置自动扇区）经 `KeelXrUiPlugin.updateWheelDeclaration` 注册到系统轮盘，`onMessage` 处理 `keel-xr/wheel-event` 的 `WheelEvent.SlotSelected` 并转成现有 `NativeAction`，启动引擎时把 `wheelEnabled` 置 false 关闭 `vrcp_engine` 自有轮盘；`onEnable` 因启用顺序可能早于宿主注册，会先用 `ctx.onWorker { keelXrUiPluginOrNull }` 短暂等待（最多 1.5s）再启动引擎。宿主缺席时回退原 `registerWheelEntry`/`vrcp_wheel_set_slots` 旧链路；旧 `wheelLayout`/`wheelIcons` 设置只作用于旧链路（`wheelIcons` 的已知图标名会映射到系统轮盘内置矢量图标）。
  - 过渡期 `vrc-panel` 仍保留 RmlUi surface、toast 与自有 WebView/RmlUi 面板，待单一 OpenVR 初始化者切换后迁移/删除；`keel-plugin-webview` 上游已标记 legacy。
  - 低层逃生口：`vrcp_engine_get_native_context` 返回当前 `IVRSystem*/IVROverlay*/IVRInput*/ID3D11Device*/ID3D11DeviceContext*` 与 `generation`；调用方必须校验 `abi_version`/`generation`，引擎重启后旧指针失效，不得调用 `VR_ShutdownInternal`。
- RmlUi 数据模型 / action 命名（`native/ui/panel.rml` 与 `native/src/vrcp_panel.cpp`、`keel-plugin-vrcpanel/.../EngineApi.kt` 必须同步维护）：
  - 模型 `main` 标量：`account`、`status`、`summary`、`notice`、`footer`、`emptyTitle`、`emptyDesc`；布尔：`loading`、`hasNotice`、`hasRows`、`empty`；数组：`instances`。
  - 行结构 `vrcp_instance_row`：`key`（主动作参数）、`title`、`meta`、`friends`、`primary_action`/`primary_label`、`secondary_action`/`secondary_label`/`secondary_arg`。按钮文案与动作由行自带，RML 只绑定字段，方便好友页/换装页/后续页面复用同一列表。
  - 动作（`data-event-click="action('name', arg)"` → `vrcp_ui_action_callback`）：`refresh`、`join`（arg=location）、`request-invite`（arg=userId）、`show-friends`、`show-outfits`、`save-preset`、`apply-preset`（arg=presetId）、`delete-preset`（arg=presetId）、`toggle-mute`、`apply-preset-index`（arg=0/1/2，取当前模型按保存顺序的预设）、`open-main-menu`（切回 WebView 主页面并 `ShowDashboard`）、`open-route`（arg=`pluginId/pageId?tab=xxx`，经 `webview.command` 驱动壳切页，可选切 RmlUi page，再 `ShowDashboard`）、`wheel-entry`（arg=entry.key，转发下游插件）。
  - 轮盘（`native/ui/wheel.rml` / `wheel.rcss`，上下文与数据模型均名 `wheel`，512×512 透明纹理）：字段 `rootVisible0..7`、`rootActive0..7`、`rootLabel0..7`、`rootDesc0..7`、`rootIcon0..7`、`centerLabel`、`centerDesc`；扇区编号 0=右、逆时针每 45° 一个。原生默认槽位（静音/主菜单/社交/实时翻译/面捕设置/服装设置，6/7 留空）只在 `Shared().wheel_slots_revision == 0` 时兜底；插件侧注册表（内置 6 项 + `registerWheelEntry` 动态项）按 `settings.wheelLayout`（空 = 默认可见项自动排布）与 `settings.wheelIcons` 生成槽位经 `EngineApi.setWheelSlots` 推送，渲染线程 `PanelSession::SyncWheelSlots` 按 revision 同步并刷新模型。空扇区 `rootVisible=false` 且 `WheelSlotAt(index).Present()` 为 false：`wheel_server_sector` 直接返回 -1，不参与高亮/确认/震动。选中松手即 `DispatchPanelAction(slot.action, slot.arg)`；无粘滞子轮盘。图标由 `ResolveIconSource` 解析：绝对路径原样使用，否则 `icons/<name>.tga`（`bi-` 前缀剥离并支持 `mute/main-menu/social/face/outfit` 别名）；`native/ui/icons/` 提供 6 个 64×64 32 位 TGA 图标，RmlUi 通过自定义 `Win32FileInterface` + `OverlaySystemInterface::JoinPath` 以界面目录为根读取（TGA 仅支持未压缩 24/32 位）。纹理实际分辨率 `kWheelSize = 1280`（`kWheelLayoutSize = 512`、`kWheelPixelRatio = 2.5`；`wheel.rcss` 直接写 1280 物理 px，不用 `dp` 单位/密度比）；`PanelSession::SetWheelCursorPx` 入参为 512 逻辑坐标，内部乘倍率后写成物理 px。`wheel.rcss` 用 `radial-gradient`/`linear-gradient` 绘制玻璃底盘与选中态，光标 DOM 位于 hub 之前使其在中心被 hub 遮住。**禁止在轮盘 RCSS 使用 `box-shadow`**：当前 RmlUi DX11 后端会把阴影渲染成偏移的白色环（曾导致外层大圈与内容看似错位）；柔和光晕改用 `halo` 径向渐变或独立渐变层实现。RCSS 的 `rgba()` 第 4 个参数是 0~255 整数（写小数会导致透明/不渲染）。
  - 所有文本按 UTF-8 字节截断后再写入 C ABI（避免截断半个中文字符）；RmlUi 只在窗口线程访问，跨线程模型更新经 `TouchModel()` + `WM_APP` 唤醒合并。
- OpenVR 悬浮窗约定（`native/src/vrcp_openvr.cpp`）：
  - `openvr_api.dll` 运行时从设置 `openvr_dll` 或注册表 / SteamVR 安装目录动态加载，不硬链接；`VR_InitInternal2` 使用 `VRApplication_Overlay`，初始化前先检查 `VR_IsRuntimeInstalled`/`VR_IsHmdPresent`。
  - Dashboard 悬浮窗 key `moe.lolosia.vrcpanel.main`（`CreateDashboardOverlay`，输入方式 Mouse + `SendVRDiscreteScrollEvents`，鼠标坐标左下原点转左上原点；默认转发给 WebView 镜像页面，回退模式下送给 RmlUi；Dashboard 宽度为 HMD 基准宽度 × 2）；HMD 悬浮窗 key `moe.lolosia.vrcpanel.hmd`（仅 `overlay_enabled` 非 0 时创建，设置默认 `false`；相对 HMD，位移 `overlay_offset_x/y`、距离 `overlay_distance`、宽度 `1.25m * overlay_scale`、透明度 `overlay_opacity`）；轮盘悬浮窗 key `moe.lolosia.vrcpanel.wheel`（`wheel_enabled` 非 0 时创建，透明预乘 alpha 纹理，`VROverlayFlags_IsPremultiplied`，按住动作时用 `SetOverlayTransformAbsolute` 放到 HMD 前方 0.62m）。启动时不自动打开 Dashboard；轮盘「主菜单」/路由项经 `vrcp_engine_show_dashboard` 请求渲染线程调用 `ShowDashboard`（openvr.log 记录 `已请求显示 SteamVR Dashboard 主面板`），也可从 SteamVR Dashboard → Add-ons → VRC Panel 手动进入。
  - WebView 切页：`vrc-panel` 经 Messenger `target="webview"`、channel `webview.command` 发送 JSON `{"type":"navigate","pluginId":"...","pageId":"...","params":""}`；上游 `WebViewPlugin` 转成 `shell.navigate` 发给壳，`shell.js` 按 pluginId/pageId 切换 iframe 显隐（不重载页面），页面列表未就绪时先挂起。
  - 左 X 轮盘输入走 OpenVR Input：启动时把动作清单写到 `dataDir/openvr/vrcp_actions.json` 与 `vrcp_bindings_oculus_touch.json`（默认绑定 `/user/hand/left/input/x/click` → `/actions/vrcp/in/OpenWheel`），调用 `IVRInput::SetActionManifestPath` 并在每帧 `UpdateActionState/GetDigitalActionData`。**SteamVR 不支持 Overlay 拦截发给 VRChat 的按键**，用户必须先在 VRChat 的控制器绑定中解绑左 X 静音。根层高亮/子轮盘高亮变化时调用 `IVRSystem::TriggerHapticPulse` 触发短震动；轮盘选择经 `vrcp_ui_action_callback` 派发。手柄位移用按下时的左手柄位置作原点、HMD **Yaw 平面**投影与 `HorizonLockedBasis` 地平线锁定公告板摆放，位移上限 0.15m（0.06m 死区），超出后原点跟随拖动；手柄朝向变化量按 `kWheelAimGainMeters = 0.16m` 叠加。VRChat 的 OSC 输入按钮按 Int 1/0 处理：静音发送 `/input/Voice` Int 0 → 150ms → 1 → 150ms → 0，需要 VRChat 设置「切换语音（Toggle Voice）」开启（本机注册表 `VRC_INPUT_TALK_TOGGLE=1`）。
  - 离屏纹理 `DXGI_FORMAT_R8G8B8A8_UNORM`，渲染用 `RenderInterface_DX11::Clear/BeginFrame/EndFrame`，仅在模型变化、输入事件或 RmlUi 要求动画更新时重绘。
  - 诊断：`dataDir/openvr.log` 记录初始化/纹理/显示/轮盘展开与选择/槽位更新/触觉事件；环境变量 `VRCP_OVERLAY_DUMP=1` 时导出 `overlay-preview.bmp`、`overlay-wheel-preview.bmp`（空闲）/ `overlay-wheel-root-preview.bmp`（选中主菜单）与 `overlay-surface-*.bmp`（32 位 BMP）用于无头显核对渲染。`native/build/cmake/Release/vrcp_demo.exe --openvr-dll <mock dll> --ui <ui dir> --data <dir> --auto-close 1500` 可直接配合 mock 输出预览做快速视觉迭代。
  - 入口缩略图 `native/ui/icon.png`（随 `copyNativeUi` 进入插件资源，缺失时 SteamVR 显示默认占位）。
- `vrcp_engine_start` 初始化失败时必须先 join 失败线程再返回错误，避免紧接着的重试撞上 `VRCP_E_ALREADY_RUNNING`；失败原因始终写入 `vrcp_engine_last_error()`，插件在 `overlayError` 展示，不再回退桌面窗口。
- 外部链接（`vrchat://launch`）必须经 `explorer.exe`（shell）转发打开，不要直接 `ShellExecuteW(url)`：直接打开会让 VRChat 成为 `keel-host` 的子进程，停止/重启调试宿主（进程树清理）时会把运行中的游戏一起结束。
- 换装数据：预设保存在 `dataDir/osc-presets.json`（按 `avatarId` 归属，记录 `lastUsed`），不改 VRChat 自身配置；VRChat 生成的 `Avatars/<avtr>.json` 带 UTF-8 BOM，解析前必须去掉；`/avatar/change` 回调需在 OSC 接收协程内**顺序 await** 完成模型加载，再处理后续参数回显，避免清空刚收到的参数值。
- OSC 编码：地址与类型标签字符串必须以 NUL 结尾并补齐到 4 字节边界；长度恰好是 4 的倍数时仍须补满 4 个 0（`/input/Voice` 长 12 字节，曾因只补 0 个 0 漏掉 NUL 导致 VRChat 收不到；`/input/Jump`、`/input/QuickMenuToggleLeft`、`/chatbox/input` 长度非 4 倍数而侥幸正常）。Kotlin 与任何测试脚本都要用 `repeat(4 - bytes.size % 4) { add(0) }`。
- OSCQuery（`OscQueryService`）：`OscService.start()` 绑定固定接收端口成功后自动启动；mDNS 广播 `VrcPanel._oscjson._tcp.local` / `VrcPanel._osc._udp.local`，本机随机 TCP 端口提供 OSCQuery HTTP（`/` 与 `/?HOST_INFO`），`OSC_IP/OSC_PORT` 直接指向已有 `oscListenPort`（默认 9001），**不新增 UDP 接收端口**。OSCQuery 树只声明 `/tracking/vrsystem/head\|leftwrist\|rightwrist/pose`（ACCESS=2、TYPE `ffffff`），不声明 `/avatar`，避免与固定端口上的传统 avatar 参数流重复。VRChat 仅在应用 OSCQuery 订阅后才下发 vrsystem 位姿（单纯监听 9001 没有），约 20Hz，三路位姿装在同一个 OSC Bundle（`#bundle` + timetag + size 前缀）里，接收循环必须解析 Bundle；位姿为 VRChat 世界坐标（Unity 左手系、米、欧拉角 ZXY，随摇杆移动/转身/playspace 拖动与 avatar 缩放变化），是未文档化接口，可能随客户端版本变化。客户端还需开启 OSC 并允许发送 VR 系统位姿。
- `@PublicApi` 扩展契约（供同仓 `vrc-vrcft` / `vrc-translate` 与外部插件依赖）：
  - 声明写在 `keel-plugin-vrcpanel/src/nativeMain/kotlin/moe/lolosia/vrcpanel/plugin/VrcPanelPlugin.kt` 的 `@PublicApi suspend fun`，DTO 在 `src/nativeMain/.../api/`（同时 `@PublicApi` + `@Serializable`）。
  - 生成物在 `keel-plugin-vrcpanel/api/build/generated/keel/api/`（接口镜像、`VrcPanelPluginProxy`、`VrcPanelPluginKey`、`VrcPanelPluginAccessor`），不要手改、不要复制进源码；编译 `:vrc-panel:vrc-panel-api` 前会先跑 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate`。
  - 只读数据接口（默认面向下游只读，写入类 VRChat 接口需后续单独授权，本阶段不提供）：
    - `currentUser(): VrcPanelUserProfile`：当前登录用户资料（`id/displayName/status/statusDescription/bio/currentAvatar/currentAvatarImageUrl/currentAvatarTags/platform`，来自 `/auth/user`，登录后每 30s 刷新）。
    - `currentAvatar(): VrcPanelAvatarInfo`：当前模型（`id/name/imageUrl/tags/source/paramCount/oscConfigAvailable`）；`id` 优先 OSC `/avatar/change`，缺失时回退 API `currentAvatar`，`name/paramCount` 来自本地 OSC 参数配置。
    - `avatarId(): String`：当前模型 id 的简化读取（等价 `currentAvatar().id`）。
    - `accountState(): VrcPanelAccountState`：登录/2FA/Pipeline/API 可达/OSC 监听/OSCQuery 广播状态（`oscQueryAdvertised/oscQueryHttpPort/oscQueryError`，不含 Cookie/令牌）。
    - `trackingState(): VrcPanelTrackingState`：最近一次从 `/tracking/vrsystem/` 只读输出收到的 `head`/`leftWrist`/`rightWrist`（`VrcPanelTrackingPose`：`x/y/z` 米 + `eulerX/Y/Z` 度，VRChat 世界坐标）与 `updatedAtMillis`；未收到时各部位为 null，消费方按需轮询。
    - `onlineFriends(): VrcPanelOnlineFriends`：在线好友位置快照（`id/displayName/location/worldId/worldName/instanceId/platform/state/travelingToLocation`）。
  - 通道与 UI 扩展接口：`sendOscMessages(List<VrcPanelOscMessage>): String`（地址 `/` 开头按完整地址，否则补 `/avatar/parameters/`；空串成功）、`sendChatbox(text: String, immediate: Boolean, sound: Boolean): String`（`/chatbox/input` 三参数消息；空串成功）、`overlayCreate(spec)` / `overlaySetViewModel(viewModel)` / `overlayUpdateSurface(spec)` / `overlayRemove(key)` / `overlaySimulateTouch(key, x, y, state)`、`registerWheelEntry(entry: VrcPanelWheelEntry): String` / `unregisterWheelEntry(key: String): String`（轮盘注册表动态项，最多 8 个；`key` 形如 `插件 id.名称`，`label/action/arg/description/icon/order`；默认 `defaultVisible=false`，用户在设置里勾选后才占扇区，选中时经 Messenger `target = 前缀插件 id`、channel `vrc-panel/wheel-event` 回传 JSON `VrcPanelWheelEvent(key/action/arg)`）；消费方用 `context.vrcPanelPlugin` / `context.vrcPanelPluginOrNull`。`@UiApi("vrcpanel")` 另提供 `wheelRegistry(): VrcPanelWheelRegistry` 给设置面板排布；`wheelLayout`（项 id 有序列表，空=默认可见自动排布）与 `wheelIcons`（按 id 覆盖图标名/TGA 路径）保存在 `VrcPanelSettings`。
  - OSC 设置中的 `oscRoutes: List<VrcPanelOscRoute>` 路由表：`outbound` 在 `sendBatch` / `sendRawPackets` 时按地址前缀把消息复制到额外目标；`inbound` 在接收循环中把原始 UDP 包转发到额外目标（跳过本机监听端口防环）；路由失败只记日志不阻断主目标。管理界面在 Compose 配置面板。
  - 高频原始包通道：扩展插件（`vrc-vrcft`）每 20ms 合并参数后，把原始 OSC 包按 `[4 字节小端长度][包]` 打包成帧，经 `Message(target="vrc-panel", channel="vrc-panel/osc-relay-v1")` 的 `BinaryFrame` 原始字节段投递（不走 CBOR）；`VrcPanelPlugin.onMessage` 收到后放入容量 16 的 Channel，由独立 IO 协程调用 `OscService.sendRawPackets` 发送。`@PublicApi sendOscMessages` 仅保留给低频/外部调用，高频大量数据不要走它。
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

## 5.1 双层轮盘与动态更新约定

- 轮盘纹理 1536²（768 逻辑 px × 2），RCSS 直接写物理 px 且禁用 `box-shadow`；外层 16 槽（父项方向 0 对齐，offset=0 为默认动作，±1..±7 两侧、±8 对面，步进 22.5°），按钮保持水平胶囊不旋转。
- 原生 ABI：`vrcp_wheel_set_children` 推送外层子项；`vrcp_wheel_slot.kind` / `has_submenu` 区分单次/多点击与子菜单。单次按钮松开执行并立刻关闭轮盘；多点击按钮松开触发但保持打开，离开按钮、或 X 键 touch 释放（`OpenWheelTouch`，当前 SteamVR 绑定需带 `x/touch`）时关闭。
- 状态反馈走 `VrcPanelPlugin.showToast(text, durationMs)`（HMD 下方临时 surface，不交互、替换旧消息）；插件同步状态/子菜单用 `updateWheelMenu(VrcPanelWheelMenu)`，不要在按钮上常驻显示。
- 轮盘默认字体为粗体（`msyhbd.ttc` 等优先），光标为深色外环+白内环+柔光多层结构；已知 Keel 配置重复顶层键修复在 `YamlConfig`（去重并兼容 CRLF）。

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
