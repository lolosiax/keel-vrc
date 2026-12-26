# AGENTS.md —— vrc-panel 插件约定

> 位于 keel-vrc 总仓的 `vrc-panel/` 目录；系列级规范（单构建、版本、第三方依赖等）见 [../AGENTS.md](../AGENTS.md)。
> 本文件是 vrc-panel 的规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 需求与方案见 [doc/需求文档.md](doc/需求文档.md)；当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC Panel**：SteamVR 悬浮面板 + 桌面配置面板，提供 VRChat 好友位置浏览、一键加入/邀请、模型与 OSC 换装预设。
- 插件 id `vrc-panel`、包根 `moe.lolosia.vrcpanel`、Gradle 工程名 `vrc-panel`、版本 `0.1.0`；`@UiApi` id `vrcpanel`；配置 section `vrcpanel`。
- 对外扩展契约：`vrc-panel/keel-plugin-vrcpanel/api/`（Gradle 工程 `:vrc-panel:vrc-panel-api`）由 `@PublicApi` 机制经 `keelApiGenerate` + `keel.plugin.api` 生成并发布为 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`；同仓扩展插件 `vrc-vrcft/`（`:vrc-vrcft:*`，id `vrc-vrcft`）直接依赖该工程，消费 `VrcPanelPlugin.avatarId()` / `sendOscMessages(...)`；外部独立插件经 `publishToMavenLocal` 的 Maven 坐标消费。`vrc-panel` 不反向依赖扩展插件内部实现。
- 形态：**C/C++ 混合 + OpenVR** 的 Keel 工程：K/N 插件 + Compose wasmJs 配置面板 + `keel-plugin-webview` 通用 WebView2 壳 + 原生 DLL `vrcp_engine.dll`（OpenVR 悬浮窗 / RmlUi 离屏渲染 / 通用 surface 管理 / VR 输入）。
  - `vrcp_engine.dll` **只保留 OpenVR 后端**：创建 SteamVR Dashboard 悬浮窗（Add-ons 入口，激光指针可交互）、HMD 跟随悬浮窗（只读展示）与轮盘悬浮窗，RmlUi 渲染到 D3D11 离屏纹理后以 `TextureType_DirectX` 提交 `IVROverlay`。旧桌面预览窗口（`vrcp_ui.cpp` / `displayMode=window`）已删除。
  - 无 VR 调试由配置 `runtimeMode = "vr" | "desktop"` 决定：`vr` 使用真实 SteamVR 的 `openvr_api.dll`；`desktop` 加载开发用 `ovr-mock-plugin`（通过 `runPluginFile` 只进开发启动）物化的 mock `openvr_api.dll`。发行 exe 不含 mock，选择 `desktop` 时给出明确错误，不会回退桌面窗口。
  - 操作面板只在 VR 悬浮窗中；配置面板由 Compose wasmJs 承担（登录、2FA、运行模式、OSC 路由表与状态）。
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
- C ABI 唯一来源：`native/include/vrcp_engine.h`（`vrcp_config`、`vrcp_engine_start/stop/is_running/last_error`、`vrcp_ui_*`、`vrcp_surface_*`、`vrcp_wheel_set_items`、`vrcp_haptic_pulse`、`vrcp_engine_get_native_context`）；改字段先改头文件，再同步 `native/src/vrcp_engine.cpp`、`native/src/vrcp_surfaces.cpp`、`native/src/vrcp_internal.h` 与插件侧 `EngineApi.kt`。宽字段靠前，总大小保持 8 字节倍数，字符串定长 UTF-8，错误统一“返回码 + `vrcp_engine_last_error()`”。
- RmlUi 面板公共代码在 `native/src/vrcp_panel.{h,cpp}`（字体、模型绑定、文档装载、动作回调）；OpenVR 悬浮窗与通用 surface 在 `native/src/vrcp_openvr.cpp`，surface 写入侧在 `native/src/vrcp_surfaces.cpp`；改面板/模型只改公共代码与 `native/ui/`。
- 通用 overlay surface（MVVM）：
  - C ABI：`vrcp_surface_create/destroy/set_document/view_model_*/resize/set_transform/set_visible/set_input/simulate_touch`；每个 surface 独立 RmlUi context 与 D3D11 纹理，文档只在 `rml/rcss` 变化时重载，模型按 revision 比较后仅对变化变量 `DirtyVariable`。
  - RML 数据模型 `surface` 固定标量：`title`、`subtitle`、`status`、`source`、`target`、`original`、`translated`、`previous`、`note`、`error`；布尔：`hasError`、`hasContent`、`hasPrevious`、`rowsEmpty`（缺省可按字符串推导）；行数组 `rows` 字段 `key/title/meta/value/state/action/arg`。`data-event-click="action('name','arg')"` 与 touch/pointer 事件经 `vrcp_surface_event_callback` 入队，再通过 Keel Messenger `target = key 前缀（插件 id）`、channel `vrc-panel/overlay-event`、JSON 载荷 `VrcPanelOverlayEvent` 回传所属插件。
  - 低层逃生口：`vrcp_engine_get_native_context` 返回当前 `IVRSystem*/IVROverlay*/IVRInput*/ID3D11Device*/ID3D11DeviceContext*` 与 `generation`；调用方必须校验 `abi_version`/`generation`，引擎重启后旧指针失效，不得调用 `VR_ShutdownInternal`。
- RmlUi 数据模型 / action 命名（`native/ui/panel.rml` 与 `native/src/vrcp_panel.cpp`、`keel-plugin-vrcpanel/.../EngineApi.kt` 必须同步维护）：
  - 模型 `main` 标量：`account`、`status`、`summary`、`notice`、`footer`、`emptyTitle`、`emptyDesc`；布尔：`loading`、`hasNotice`、`hasRows`、`empty`；数组：`instances`。
  - 行结构 `vrcp_instance_row`：`key`（主动作参数）、`title`、`meta`、`friends`、`primary_action`/`primary_label`、`secondary_action`/`secondary_label`/`secondary_arg`。按钮文案与动作由行自带，RML 只绑定字段，方便好友页/换装页/后续页面复用同一列表。
  - 动作（`data-event-click="action('name', arg)"` → `vrcp_ui_action_callback`）：`refresh`、`join`（arg=location）、`request-invite`（arg=userId）、`show-friends`、`show-outfits`、`save-preset`、`apply-preset`（arg=presetId）、`delete-preset`（arg=presetId）、`toggle-mute`、`apply-preset-index`（arg=0/1/2，取当前模型按保存顺序的预设）。
  - 粘滞子轮盘（`native/ui/wheel.rml` / `wheel.rcss`，上下文与数据模型均名 `wheel`，512×512 透明纹理）：字段 `rootLabel0`~`rootLabel7`、`rootActive0`~`rootActive7`、`subLabel0`~`subLabel7`、`subActive0`~`subActive7`、`centerLabel`；扇区编号 0=右、逆时针每 45° 一个。根层固定项（0 静音 / 1 预设 / 2 刷新 / 3 换装 / 4 好友页 / 5 扩展 / 6 预设 1 / 7 预设 2）与静态子数组在 `vrcp_panel.cpp` 的 `kWheelRootItems` 维护；根层 5「扩展」的子项由下游插件经 `@PublicApi registerWheelEntry` 注册，插件侧经 `EngineApi.setWheelItems` 调 C ABI `vrcp_wheel_set_items` 写入 `EngineShared::wheel_items`，渲染线程在 `PanelSession::SyncWheelExtensions` 按 revision 同步到 `kWheelRootItems[5].children`（最多 `VRCP_WHEEL_MAX_ITEMS = 8` 项，按 2/4/8 项均匀分布），点选后以 `action="wheel-entry"`、`arg=entry.key` 走 `vrcp_ui_action_callback` 派发。带 `children` 的根项（预设、换装、扩展）松手后进入粘滞子轮盘：主轮盘降透明度保留，子轮盘中心 = 松手时光标位置（像素坐标限幅 120~392），之后手柄位置持续驱动子项高亮（按角度选最近子项槽位），不再需要按住按钮；再点按左 X 确认（进入后约 140ms 冷却忽略点按），中心/空白区点按或 Esc/右键取消。`PanelSession::SetWheelCursorPx` / `SetWheelSubCenterPx` 直接设置像素位置。RCSS 的 `rgba()` 第 4 个参数是 0~255 整数（写小数会导致透明/不渲染）。
  - 所有文本按 UTF-8 字节截断后再写入 C ABI（避免截断半个中文字符）；RmlUi 只在窗口线程访问，跨线程模型更新经 `TouchModel()` + `WM_APP` 唤醒合并。
- OpenVR 悬浮窗约定（`native/src/vrcp_openvr.cpp`）：
  - `openvr_api.dll` 运行时从设置 `openvr_dll` 或注册表 / SteamVR 安装目录动态加载，不硬链接；`VR_InitInternal2` 使用 `VRApplication_Overlay`，初始化前先检查 `VR_IsRuntimeInstalled`/`VR_IsHmdPresent`。
  - Dashboard 悬浮窗 key `moe.lolosia.vrcpanel.main`（`CreateDashboardOverlay`，输入方式 Mouse + `SendVRDiscreteScrollEvents`，鼠标坐标左下原点转 RmlUi 左上原点，Dashboard 宽度为 HMD 基准宽度 × 2）；HMD 悬浮窗 key `moe.lolosia.vrcpanel.hmd`（仅 `overlay_enabled` 非 0 时创建，相对 HMD，位移 `overlay_offset_x/y`、距离 `overlay_distance`、宽度 `1.25m * overlay_scale`、透明度 `overlay_opacity`）；轮盘悬浮窗 key `moe.lolosia.vrcpanel.wheel`（`wheel_enabled` 非 0 时创建，透明预乘 alpha 纹理，`VROverlayFlags_IsPremultiplied`，按住动作时用 `SetOverlayTransformAbsolute` 放到 HMD 前方 0.62m）。不自动调用 `ShowDashboard`，入口常驻 SteamVR Dashboard → Add-ons → VRC Panel。
  - 左 X 轮盘输入走 OpenVR Input：启动时把动作清单写到 `dataDir/openvr/vrcp_actions.json` 与 `vrcp_bindings_oculus_touch.json`（默认绑定 `/user/hand/left/input/x/click` → `/actions/vrcp/in/OpenWheel`），调用 `IVRInput::SetActionManifestPath` 并在每帧 `UpdateActionState/GetDigitalActionData`。**SteamVR 不支持 Overlay 拦截发给 VRChat 的按键**，用户必须先在 VRChat 的控制器绑定中解绑左 X 静音。根层高亮/子轮盘高亮变化时调用 `IVRSystem::TriggerHapticPulse` 触发短震动；轮盘选择经 `vrcp_ui_action_callback` 派发。手柄位移用按下时的左手柄位置作原点、HMD **Yaw 平面**投影与 `HorizonLockedBasis` 地平线锁定公告板摆放，位移上限 0.15m（0.06m 死区），超出后原点跟随拖动；手柄朝向变化量按 `kWheelAimGainMeters = 0.16m` 叠加。VRChat 的 OSC 输入按钮按 Int 1/0 处理：静音发送 `/input/Voice` Int 0 → 150ms → 1 → 150ms → 0，需要 VRChat 设置「切换语音（Toggle Voice）」开启（本机注册表 `VRC_INPUT_TALK_TOGGLE=1`）。
  - 离屏纹理 `DXGI_FORMAT_R8G8B8A8_UNORM`，渲染用 `RenderInterface_DX11::Clear/BeginFrame/EndFrame`，仅在模型变化、输入事件或 RmlUi 要求动画更新时重绘。
  - 诊断：`dataDir/openvr.log` 记录初始化/纹理/显示/轮盘展开与选择/子轮盘/触觉事件；环境变量 `VRCP_OVERLAY_DUMP=1` 时导出 `overlay-preview.bmp`、`overlay-wheel-preview.bmp` / `overlay-wheel-root-preview.bmp` / `overlay-wheel-sub-preview.bmp` 与 `overlay-surface-*.bmp`（32 位 BMP）用于无头显核对渲染。
  - 入口缩略图 `native/ui/icon.png`（随 `copyNativeUi` 进入插件资源，缺失时 SteamVR 显示默认占位）。
- `vrcp_engine_start` 初始化失败时必须先 join 失败线程再返回错误，避免紧接着的重试撞上 `VRCP_E_ALREADY_RUNNING`；失败原因始终写入 `vrcp_engine_last_error()`，插件在 `overlayError` 展示，不再回退桌面窗口。
- 外部链接（`vrchat://launch`）必须经 `explorer.exe`（shell）转发打开，不要直接 `ShellExecuteW(url)`：直接打开会让 VRChat 成为 `keel-host` 的子进程，停止/重启调试宿主（进程树清理）时会把运行中的游戏一起结束。
- 换装数据：预设保存在 `dataDir/osc-presets.json`（按 `avatarId` 归属，记录 `lastUsed`），不改 VRChat 自身配置；VRChat 生成的 `Avatars/<avtr>.json` 带 UTF-8 BOM，解析前必须去掉；`/avatar/change` 回调需在 OSC 接收协程内**顺序 await** 完成模型加载，再处理后续参数回显，避免清空刚收到的参数值。
- OSC 编码：地址与类型标签字符串必须以 NUL 结尾并补齐到 4 字节边界；长度恰好是 4 的倍数时仍须补满 4 个 0（`/input/Voice` 长 12 字节，曾因只补 0 个 0 漏掉 NUL 导致 VRChat 收不到；`/input/Jump`、`/input/QuickMenuToggleLeft`、`/chatbox/input` 长度非 4 倍数而侥幸正常）。Kotlin 与任何测试脚本都要用 `repeat(4 - bytes.size % 4) { add(0) }`。
- `@PublicApi` 扩展契约（供同仓 `vrc-vrcft` / `vrc-translate` 与外部插件依赖）：
  - 声明写在 `keel-plugin-vrcpanel/src/nativeMain/kotlin/moe/lolosia/vrcpanel/plugin/VrcPanelPlugin.kt` 的 `@PublicApi suspend fun`，DTO 在 `src/nativeMain/.../api/`（同时 `@PublicApi` + `@Serializable`）。
  - 生成物在 `keel-plugin-vrcpanel/api/build/generated/keel/api/`（接口镜像、`VrcPanelPluginProxy`、`VrcPanelPluginKey`、`VrcPanelPluginAccessor`），不要手改、不要复制进源码；编译 `:vrc-panel:vrc-panel-api` 前会先跑 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate`。
  - 只读数据接口（默认面向下游只读，写入类 VRChat 接口需后续单独授权，本阶段不提供）：
    - `currentUser(): VrcPanelUserProfile`：当前登录用户资料（`id/displayName/status/statusDescription/bio/currentAvatar/currentAvatarImageUrl/currentAvatarTags/platform`，来自 `/auth/user`，登录后每 30s 刷新）。
    - `currentAvatar(): VrcPanelAvatarInfo`：当前模型（`id/name/imageUrl/tags/source/paramCount/oscConfigAvailable`）；`id` 优先 OSC `/avatar/change`，缺失时回退 API `currentAvatar`，`name/paramCount` 来自本地 OSC 参数配置。
    - `avatarId(): String`：当前模型 id 的简化读取（等价 `currentAvatar().id`）。
    - `accountState(): VrcPanelAccountState`：登录/2FA/Pipeline/API 可达/OSC 监听状态（不含 Cookie/令牌）。
    - `onlineFriends(): VrcPanelOnlineFriends`：在线好友位置快照（`id/displayName/location/worldId/worldName/instanceId/platform/state/travelingToLocation`）。
  - 通道与 UI 扩展接口：`sendOscMessages(List<VrcPanelOscMessage>): String`（地址 `/` 开头按完整地址，否则补 `/avatar/parameters/`；空串成功）、`sendChatbox(text: String, immediate: Boolean, sound: Boolean): String`（`/chatbox/input` 三参数消息；空串成功）、`overlayCreate(spec)` / `overlaySetViewModel(viewModel)` / `overlayUpdateSurface(spec)` / `overlayRemove(key)` / `overlaySimulateTouch(key, x, y, state)`、`registerWheelEntry(entry: VrcPanelWheelEntry): String` / `unregisterWheelEntry(key: String): String`（轮盘「扩展」子项，最多 8 个；`key` 形如 `插件 id.名称`，选中时经 Messenger `target = 前缀插件 id`、channel `vrc-panel/wheel-event` 回传 JSON `VrcPanelWheelEvent(key/action/arg)`）；消费方用 `context.vrcPanelPlugin` / `context.vrcPanelPluginOrNull`。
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
