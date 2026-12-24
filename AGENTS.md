# AGENTS.md —— vrc-panel 仓库约定

> 本文件是规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 需求与方案见 [doc/需求文档.md](doc/需求文档.md)；当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC Panel**：SteamVR 悬浮面板 + 桌面配置面板，提供 VRChat 好友位置浏览、一键加入/邀请、模型与 OSC 换装预设。
- 插件 id `vrc-panel`、包根 `moe.lolosia.vrcpanel`、Gradle 工程名 `vrc-panel`、版本 `0.1.0`；`@UiApi` id `vrcpanel`；配置 section `vrcpanel`。
- 形态：**C/C++ 混合 + OpenVR** 的 Keel 工程：K/N 插件 + Compose wasmJs 控制面板 + `keel-plugin-webview` 通用 WebView2 壳 + 原生 DLL `vrcp_engine.dll`（OpenVR 悬浮窗 / RmlUi 离屏渲染 / VR 输入）。
  - 当前阶段无 VR / 不开游戏时，`vrcp_engine.dll` 用同一套 RmlUi 数据模型与动作协议打开 **Win32 + D3D11 桌面预览窗口**，临时替代 OpenVR 悬浮窗；它不是 Keel 控制面板（控制面板仍是 Compose wasmJs，负责登录、2FA、设置与状态）。
- 交付形态：单 exe `VrcPanel.exe`（`appId = "Keel"`、`dataMode = USERDATA`，数据根 `%LOCALAPPDATA%\Keel`）；另支持 `Keel.exe --plugins plugins` 目录模式。
- 长驻边界：
  - `native/`：OpenVR Overlay（Dashboard / HMD / 手腕 / 全局快捷键 action manifest）、RmlUi(D3D11 离屏) 渲染、VR 指针/手柄输入；不认知 VRChat API。
  - `keel-plugin-vrcpanel/`：VRChat API / Pipeline WS / 日志监听 / OSC 收发 / OSCQuery / 预设与缓存存储 / 深链与邀请；不直接触碰 OpenVR。
  - 跨层唯一真源：`native/include/vrcp_engine.h` 的 C ABI。

## 1. 目录与边界

```text
core/                  纯 KMP 共享模型 DTO、VrcPanelPort、@UiApi 契约（无平台 API、无 Compose）
ui/                    Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock）
native/                C++ 引擎：CMake 独立构建，只暴露 vrcp_engine.h 的 C ABI，含 openvr.h
keel-plugin-vrcpanel/  唯一 @KeelPluginMain 入口 + plugin.json + cinterop + 资源打包
doc/                   需求文档.md、项目记忆.md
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
- keel 工件从本机 mavenLocal 解析，先确保 `F:\Develop\Kotlin\keel` 执行过 `publishAllToMavenLocal`。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件 0.1.0）。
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
- RmlUi 数据模型 / action 命名（`native/ui/panel.rml` 与 `native/src/vrcp_ui.cpp`、`keel-plugin-vrcpanel/.../EngineApi.kt` 必须同步维护）：
  - 模型 `main` 标量：`account`、`status`、`summary`、`notice`、`footer`、`emptyTitle`、`emptyDesc`；布尔：`loading`、`hasNotice`、`hasRows`、`empty`；数组：`instances`。
  - 行结构 `vrcp_instance_row`：`key`（主动作参数）、`title`、`meta`、`friends`、`primary_action`/`primary_label`、`secondary_action`/`secondary_label`/`secondary_arg`。按钮文案与动作由行自带，RML 只绑定字段，方便好友页/换装页/后续页面复用同一列表。
  - 动作（`data-event-click="action('name', arg)"` → `vrcp_ui_action_callback`）：`refresh`、`join`（arg=location）、`request-invite`（arg=userId）、`show-friends`、`show-outfits`、`save-preset`、`apply-preset`（arg=presetId）、`delete-preset`（arg=presetId）。
  - 所有文本按 UTF-8 字节截断后再写入 C ABI（避免截断半个中文字符）；RmlUi 只在窗口线程访问，跨线程模型更新经 `TouchModel()` + `WM_APP` 唤醒合并。
- 换装数据：预设保存在 `dataDir/osc-presets.json`（按 `avatarId` 归属，记录 `lastUsed`），不改 VRChat 自身配置；VRChat 生成的 `Avatars/<avtr>.json` 带 UTF-8 BOM，解析前必须去掉；`/avatar/change` 回调需在 OSC 接收协程内**顺序 await** 完成模型加载，再处理后续参数回显，避免清空刚收到的参数值。
- 修改 `@UiApi` / DTO / C ABI 时，同步更新 `ui/` 适配器、插件 service、本文档与 `doc/项目记忆.md`。

## 5. 构建与验证

```powershell
# 快速编译
.\gradlew.bat :core:compileKotlinMetadata :ui:compileKotlinWasmJs

# 原生库（脚本会自动找 VS 自带 cmake；可加 -Pnative.cmake=... / -Pnative.generator=...）
.\gradlew.bat :native:nativeBuild

# 插件包 / 单 exe / 开发启动
.\gradlew.bat :keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :keel-plugin-vrcpanel:keelExecutableMingwX64
.\gradlew.bat :keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=8000" "-Pkeel.run.port=off"
```

- 改代码至少跑对应 `keelRun` 冒烟；改 C ABI 必须真实调用一次；改面板必须验证 WebView2 页面 RPC；改原生渲染必须真机（SteamVR）验证。
- 环境：JDK 21、Visual Studio 18（BuildTools + Community）、CMake（VS 自带）、WebView2 Runtime、SteamVR；Node/pnpm 由 wasm 构建自动使用。
- 本机工具链注意：`cmake` 不在 PATH，`native/build.gradle.kts` 已自动回退到 VS 自带路径。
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
- 参考工程：`F:\Develop\Kotlin\ovr-translate`（Keel OpenVR 混合工程模板）、`F:\Develop\Kotlin\keel\keel-template-ui`、`F:\Develop\Kotlin\lolosia-keel-plugins`（Keel 插件约定）、`F:\Develop\Kotlin\lolosia-backend`（RmlUi 实现与代码规则参考，非 Keel 工程）
