# AGENTS.md —— keel-vrc 系列仓库约定

> 本文件是系列级规范：写代码、改结构、加插件、加依赖都先看这里，再看对应插件目录下的 `AGENTS.md`。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 仓库定位

- 产品系列 **keel-vrc**：一组与 VRChat / SteamVR 相关的 Keel 插件，放在同一个仓库、同一套 Gradle 构建里共用版本与发布流程。
- 根工程名 `keel-vrc`；各插件以顶层目录分组，插件 id 即目录名（`vrc-panel`、`vrc-vrcft`…），`plugin.json` 的 id 发布后不要改。
- 当前插件：
  - `vrc-panel`：SteamVR 悬浮面板 + 桌面配置面板（好友位置、OSC 换装、OpenVR 轮盘），C/C++ 混合工程，同时通过 `@PublicApi` 发布契约工件 `vrc-panel-api`。详见 [vrc-panel/AGENTS.md](vrc-panel/AGENTS.md)。
  - `vrc-vrcft`：`vrc-panel` 的扩展插件，接入 VRCFT 表情追踪并复用 VRC Panel 的 OSC 通道与当前模型状态。详见 [vrc-vrcft/AGENTS.md](vrc-vrcft/AGENTS.md)。
  - `vrc-translate`：实时翻译（系统音频 / 麦克风 ASR + DeepSeek 翻译），强依赖 `vrc-panel`：悬浮窗注册为通用 overlay surface，聊天框消息走 vrc-panel 的 OSC 通道；C/C++ 原生引擎只保留音频与 ASR/翻译管线。详见 [vrc-translate/README.md](vrc-translate/README.md)。
- 开发调试用 `ovr-mock-plugin`（mock `openvr_api.dll` + 桌面预览窗口 + 键鼠虚拟手柄）已迁至 sibling 仓库 `../keel-xr/ovr-mock-plugin`；仅通过 `runPlugin` 在开发启动时加载，**不进入本仓任何单 exe / 发行包**。历史设计见 [doc/vrc-panel-悬浮UI与OVR模拟器方案.md](doc/vrc-panel-悬浮UI与OVR模拟器方案.md)。
- 交付形态：每个插件各自产出 `.keel` 插件包；`vrc-panel` 另可出单 exe `VrcPanel.exe`，`vrc-translate` 另可出单 exe `OvrTranslate.exe`。多个插件可以同进程加载到 Keel 宿主。
- 第三方上游（如 VRCFT）只作为外部二进制/运行时依赖，**不把上游源码拷入仓库、不跟踪上游大段代码**；详见第 4 节。

## 1. 目录规范

```text
keel-vrc/
├── settings.gradle.kts          # 单 Gradle 构建：include 全部插件模块
├── build.gradle.kts             # 只声明插件 apply false + allprojects version = keelVersion
├── gradle/libs.versions.toml    # 全系列唯一版本来源
├── gradle.properties
├── gradlew / gradlew.bat
├── AGENTS.md / README.md
├── THIRD-PARTY-NOTICES.md       # 全部第三方依赖清单（版本/URL/SHA-256/许可证/接入方式）
├── tools/thirdparty/            # 构建期第三方清单 manifest.json、fetch.ps1 与 licenses/（上游源码/二进制不入库）
├── doc/                         # 系列级文档与项目记忆
├── vrc-panel/                   # 插件组：vrc-panel
│   ├── core/
│   ├── ui/
│   ├── native/
│   ├── keel-plugin-vrcpanel/
│   │   └── api/                 # vrc-panel-api（@PublicApi 契约子工程）
│   ├── AGENTS.md / README.md
│   └── doc/
├── vrc-vrcft/                   # 插件组：vrc-vrcft（vrc-panel 扩展）
│   ├── core/
│   ├── ui/
│   ├── keel-plugin-vrc-vrcft/
│   ├── AGENTS.md / README.md
│   └── doc/
└── vrc-translate/               # 插件组：vrc-translate（实时翻译，强依赖 vrc-panel）
    ├── core/
    ├── ui/
    ├── native/
    ├── keel-plugin-vrc-translate/
    └── README.md
```

- `ovr-mock-plugin` 不在本仓，归属 sibling 仓库 `../keel-xr/ovr-mock-plugin`（可用 `-Pkeel.xr.dir=<path>` 指定）；`vrc-panel` / `vrc-translate` 的 `keelPrepareRun` 通过根任务 `keelXrOvrMockPackage` 自动调用其 Gradle 打包，再以 `runPluginFile` 加载，不进入任何发行产物。

- Gradle 工程路径与目录一致：`vrc-panel` 组为 `:vrc-panel:core`、`:vrc-panel:ui`、`:vrc-panel:native`、`:vrc-panel:keel-plugin-vrcpanel`、`:vrc-panel:vrc-panel-api`（目录在 `vrc-panel/keel-plugin-vrcpanel/api`，为使发布的 artifactId 保持 `vrc-panel-api` 而单独命名）；`vrc-vrcft` 组为 `:vrc-vrcft:core`、`:vrc-vrcft:ui`、`:vrc-vrcft:keel-plugin-vrc-vrcft`；`vrc-translate` 组为 `:vrc-translate:core`、`:vrc-translate:ui`、`:vrc-translate:native`、`:vrc-translate:keel-plugin-vrc-translate`。
- 新增插件时按同构拆分创建 `vrc-<name>/` 目录组：`core/`（纯 KMP DTO + 端口 + `@UiApi`）、`ui/`（Compose wasmJs 面板）、`keel-plugin-<id>/`（唯一 `@KeelPluginMain` 入口 + `plugin.json`），需要原生时加 `native/`，需要对外契约时加 `api/` 并在根 settings 映射 `projectDir` 保持 artifactId 为 `<plugin>-api`。
- 不要在子插件里再放独立 `settings.gradle.kts` / wrapper / `libs.versions.toml`；全系列共享根构建与版本目录。
- 公共模块只作兼容转发会引入冗余；插件间共享代码优先走 `@PublicApi` 契约，确有通用工具再抽共享模块并在本文件登记。
- `ovr-mock-plugin` 只是开发用的外部运行时模拟器：不得被 `vrc-translate` 的 `executable.include(...)` 或任何发行包依赖；`vrc-panel` / `vrc-translate` 的 `keelPrepareRun` 才通过 `runPluginFile` 从 `../keel-xr/ovr-mock-plugin/...` 加载它。
- 上游 `keel-xr-ui` 宿主插件（窗口/系统轮盘/声明式 UI）归属 `../keel-xr/keel-plugin-xr-ui`，已以 keel 插件坐标发布到 mavenLocal（`moe.lolosia.keel.plugins:keel-plugin-xr-ui:0.3.0-SNAPSHOT@keel`）：开发期只有显式 `-Pkeel.run.xrUi=true` 才通过 `runPlugin(...)` 加载联调，默认不加载、暂不进发行包（待单一 OpenVR 初始化者切换后再内嵌）。
- 上游桌面主面板宿主 `keel-plugin-xr-desktop`（`../keel-xr/keel-plugin-xr-desktop`）已发布 `moe.lolosia.keel:keel-plugin-xr-desktop-api:0.3.0-SNAPSHOT` 与 `moe.lolosia.keel.plugins:keel-plugin-xr-desktop:0.3.0-SNAPSHOT@keel`：三个插件的 `keelRun` 已默认 `runPlugin(...)` 加载它，用于承载各插件 `registerDesktopPage` 提交的 KXDL 页面帧；单 exe 内嵌待阶段 3。
- `keel-ui`、`keel-ui-ksp` 与 `keel-plugin-webview` 已从 `keel` 迁入 `keel-xr` 发布（坐标与版本不变，均需先发布到 mavenLocal）；`keel-plugin-webview` 已标记为 legacy，只作为现有 Compose wasmJs 配置面板的过渡宿主，不再扩展新页面。
- **UI 方向（2026-12-27 确认）**：彻底弃用 WebView 与 Compose wasmJs 页面，所有桌面/VR UI 统一迁移到 `keel-xr-ui`（主题跟随 `VrcTheme`，布局沿用现有页面）；桌面保留主操作面板显示页面内容（由 `keel-plugin-xr-desktop` 承载），VR 内每个插件使用独立的可关闭悬浮窗口（只显示本插件页面），窗口记忆上次关闭时的大小与位置与关闭状态。阶段 2 首轮已落地（`vrc-translate` / `vrc-panel` / `vrc-vrcft` 的桌面页面与 VR 外部窗口；上游 a293876 已补 `Image` 节点并接入模块图片）；剩余阶段 3 旧栈清理（Compose wasmJs / webview / RmlUi 退役），清理前旧 UI 仅作 fallback 保留；进度与缺口见 [doc/UI迁移到keel-xr-ui待办.md](doc/UI迁移到keel-xr-ui待办.md)。

## 2. 版本、依赖与发布规则

- 版本唯一来源 `gradle/libs.versions.toml`：Kotlin `2.4.20`、KSP `2.3.12`、Compose `1.11.1`、kotlinx-serialization `1.11.0`、coroutines `1.11.0`、keel `0.3.0-SNAPSHOT`、keel-xr `0.3.0-SNAPSHOT`。所有插件必须用同一套 Kotlin / Compose / keel 版本。
- keel 工件从本机 mavenLocal 解析，先确保 `e:/Dev/Kotlin/keel` 执行过 `publishAllToMavenLocal`。
- keel-xr 工件同样来自本机 mavenLocal，先确保 `e:/Dev/Kotlin/keel-xr` 已发布：`moe.lolosia.keel.xr:keel-xr-api`、`moe.lolosia.keel.xr:keel-xr-ui`、`moe.lolosia.keel:keel-plugin-xr-ui-api`、`moe.lolosia.keel:keel-plugin-xr-desktop-api`、`moe.lolosia.keel.plugins:keel-plugin-xr-ui:0.3.0-SNAPSHOT@keel`、`moe.lolosia.keel.plugins:keel-plugin-xr-desktop:0.3.0-SNAPSHOT@keel`（以及迁入的 `moe.lolosia.keel:keel-ui` / `keel-ui-ksp`、`moe.lolosia.keel.plugins:keel-plugin-webview`；均 `0.3.0-SNAPSHOT`）。`keel-xr-api` 是通用悬浮窗口/轮盘/窗口/桌面宿主协议契约的唯一真源（vrc-panel 的 overlay surface DTO 直接复用它，不再重复定义）；消费方在 catalog 统一用 `libs.keel.xr.*` / `libs.keel.plugin.xr.ui.api` / `libs.keel.plugin.xr.desktop.api`。
- 根 `build.gradle.kts` 用 `allprojects { version = keelVersion }`：`keel.plugin.api` 会按 `rootProject.version` 发布 api 工件并自动依赖同版本 `keel-api`，因此根版本必须等于 keel 版本；各插件模块仍显式写自己的插件版本（如 `version = "0.1.0"`）。
- 同仓插件间只允许依赖对方的 `*-api` 工程（例如 `api(project(":vrc-panel:vrc-panel-api"))`），禁止直接 `implementation` 对方内部模块；同时保留 `:vrc-panel:vrc-panel-api:publishToMavenLocal` 供外部独立插件消费 Maven 坐标。
- 新增依赖先改 catalog，不在子模块写死版本。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件版本）。

## 3. 插件约定（系列通用）

- `plugin.json`：`id` 全小写 kebab、`abiVersion = 1`、`entry = "keel_plugin_worker_main"`、`lib.mingwX64 = "lib/mingwX64/keel_plugin_<id>.dll"`、`resources = "resources/"`；依赖其他已加载插件时写 `requires`（如 `vrc-vrcft` 的 `["vrc-panel"]`）。
- 每个插件只有一个 `@KeelPluginMain` 入口；UI 页通过 `context.ui.register(UiPage(...))` + `context.ui.provide(<Base>UiDispatcher(service))` 注册，`onDisable` 反向注销。
- `@UiApi("<apiId>")` 方法必须 `suspend`、0 或 1 个参数、不能 nullable / 泛型 / 直接集合；返回 `String` 时空串表示成功、非空为可展示错误。生成物由 `keel-ui-ksp` 输出，不要手改。
- `@PublicApi` 声明写在实现插件里，镜像/代理/Key/访问器由 `keelApiGenerate` 生成到 `api/` 子工程并发布；消费方只依赖 `*-api`，且目录查找（`context.xxxPluginOrNull`）只能在 Worker 线程（`onEnable` 或 `ctx.onWorker { }`）调用。
- 配置经 `context.config.read/write` + `save()` 持久化在插件 section；不要自建用户目录。
- 打开终端：`Message(target = "console", channel = "console", payload = "open".encodeToByteArray())`，不自带终端窗口。
- 资源同步任务（`copyNative` / `copyUi` / …）必须同时挂到 `keelPackage`、`keelPackageRelease`、`keelPrepareRun`。
- 退出不调用 `ExitProcess`；`onDisable` 停止后台任务/原生引擎并有界退出。
- 热路径跨边界载荷用 Protobuf / CBOR 或 `Message` 原始字节通道（如 vrc-vrcft 的 OSC relay），不要用 JSON；大 `ByteArray` 不要塞进 CBOR（kotlinx CBOR 按整数数组编码、约 2 倍膨胀），只把控制字段放 CBOR。
- `@PublicApi` 生成物（`api/build/generated/keel/api` 的镜像/代理/Key/访问器）属构建产物，不入库、不手改、不复制进源码；同仓消费只依赖 `*-api` 工程。
- Kotlin 注释里不要出现 `/*`（K/N 块注释可嵌套，打包可能吞掉后续代码）。

## 4. 第三方与上游依赖规则

- 第三方上游（VRCFT、RmlUi、FreeType、nlohmann/json、OpenVR 头文件、whisper.cpp 等）的源码/单头文件/预编译二进制**一律不入库、不做 vendor**。需要用到时以“外部运行时/二进制依赖”方式接入：
  - 固定版本 + 校验信息（版本号、下载地址、SHA-256、大小）统一登记在 `tools/thirdparty/manifest.json`（VRCFT 为 `tools/thirdparty/vrcft.json`），由 `tools/thirdparty/fetch.ps1` / `fetch-vrcft.ps1` 拉取校验到 `.gitignore` 的 `.cache/thirdparty/<lib>/<version>/` 或插件 `dataDir`；
  - CMake / Gradle 只能从 `.cache/thirdparty`（或插件 `dataDir`）读取第三方，禁止引用仓库内 `third_party/`、`whisper/` 等目录；缓存缺失时通过 `fetch.ps1 -Name <lib>` 自动拉取；
  - 许可证文本统一放在 `tools/thirdparty/licenses/<lib>/` 并随产物分发；协议适配、映射与业务逻辑放在本仓 Kotlin/C++ 代码里；
  - 在根 `THIRD-PARTY-NOTICES.md` 记录上游名称、版本、下载地址、SHA-256 与许可证，不拷源码；
  - **许可策略（对齐 `keel/doc/thirdparty-licensing.md`）**：MIT / BSD / ISC / Zlib / BSL / Apache-2.0 / Public Domain / FTL 允许静态或动态；LGPL 只允许动态链接并附许可全文、源码地址与可替换说明；GPL / AGPL、未知许可以及无许可证上游默认拒绝。最终 `.keel` 与单 exe 也必须携带对应 `licenses/` 与合并后的第三方声明；
  - **项目/插件级 AGENTS 不得放宽或写相反规则**（如「随包第三方源码」「openvr.h 来自某工程拷贝」「按需引入并记录来源」）；发现冲突先修 AGENTS，再改代码；
  - 当前构建期依赖：`rmlui 6.3`、`freetype 2.15.0`、`nlohmann-json 3.11.3`、`openvr 2.18.4`、`whisper-windows b5907`（具体信息见 manifest）；提交前运行 `powershell -NoProfile -ExecutionPolicy Bypass -File tools/check-thirdparty.ps1` 做防回归检查。
- 只有当确实必须自己写宿主时，才在对应插件目录内提交**我们自己的**最小宿主代码（如 `vrc-vrcft/host-<lang>/`），上游依赖走包管理器或构建时拉取；不要引入上游源码副本。
- **安全红线**：不读写 VRChat 进程内存、不注入游戏进程；不读取/解密 VRCX 凭据；日志与仓库不出现 cookie / token / 密码 / 真实 API key / 内网地址；**代码默认值里也不得写真实 API key**，示例一律用空串或占位符，由配置/用户输入提供。

## 5. 构建与验证（从仓库根执行）

```powershell
# 快速编译
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-translate:core:compileKotlinMetadata :vrc-translate:ui:compileKotlinWasmJs

# 原生库（vrc-panel / vrc-translate）
.\gradlew.bat :vrc-panel:native:nativeBuild
.\gradlew.bat :vrc-translate:native:nativeBuild

# 插件包
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelPackage

# 对外 @PublicApi 契约工件（发布到本机 mavenLocal）
.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal

# 开发启动（vrc-vrcft 会自动先打包同仓 vrc-panel 的 .keel；vrc-panel 的 keelRun 同进程加载 keel-xr 的 ovr-mock-plugin、vrc-translate 与 vrc-vrcft；vrc-translate 加载 ovr-mock-plugin）
# keelPrepareRun 会自动执行根任务 keelXrOvrMockPackage（默认 sibling ../keel-xr，可用 -Pkeel.xr.dir=<path> 覆盖）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
# 联调 keel-xr-ui 宿主（声明式窗口/系统轮盘）：追加 -Pkeel.run.xrUi=true（从 mavenLocal 加载宿主插件）
# 需要 vrc-panel 运行模式为 desktop（ovr-mock）与宿主共享同一个 mock OpenVR 运行时；真机 SteamVR 下暂不要同时加载两者
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelRun "-Pkeel.run.serveMs=12000" "-Pkeel.run.port=off" "-Pkeel.run.xrUi=true"
```

- 开发调试用 `ovr-mock-plugin` 在 sibling `../keel-xr` 仓库单独构建：`cd ../keel-xr && gradlew.bat :ovr-mock-plugin:native:nativeBuild :ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage`。
- `keel-xr-ui` 宿主从 mavenLocal 坐标加载（`moe.lolosia.keel.plugins:keel-plugin-xr-ui:0.3.0-SNAPSHOT@keel`），无需再构建 sibling 文件；注意 `keel-xr-ui` 演示插件自带轮盘示例槽位（左/上/下），会与业务插件争抢 8 个扇区，生产前需在上游移除示例槽位。迁移期间 `vrc-panel` 仍是自有 OpenVR 初始化者，只能在 dev/mock（vrc-panel `runtimeMode=desktop`）下与 `keel-xr-ui` 并存联调，真机切换单一 OpenVR 初始化者属后续阶段。

- 改代码至少跑对应 `keelRun` 冒烟；改 C ABI 必须真实调用一次；改面板必须验证 WebView2 页面 RPC；改原生渲染必须真机（SteamVR）验证。
- 环境：JDK 21、Visual Studio + CMake（vrc-panel / vrc-translate 的 native 需要）、WebView2 Runtime、SteamVR；Node/pnpm 由 wasm 构建自动使用。
- 提交前 `git status` 不带入 `build/`、`.gradle/`、`.kotlin/`、`local.properties`、`node_modules/`、`dist/`、`work/`、`release/`。

## 6. 代码风格

- Kotlin 官方风格，4 空格缩进；注释与用户文案用中文；不加 emoji。
- 不写多余 `public`；业务代码 import 可用通配，Compose 页面逐条 import。
- 注释只解释「为什么 / 约束 / 不变量」，不写改动历史；用 KDoc。
- 一个 `.kt` 一个顶层类型（class / object / interface / enum）；嵌套类随宿主；`private` 顶层辅助声明不受限。
- 展示文案只在一处维护。
- 凭据、cookie、token、真实 API key、内网地址不入库（含 Kotlin/C++/JSON 默认值与历史提交）；示例用占位符；如曾提交真实凭据，必须移除默认值、轮换密钥并按需改写历史。

## 7. 进一步阅读

- [doc/项目记忆.md](doc/项目记忆.md)
- [vrc-panel/AGENTS.md](vrc-panel/AGENTS.md)
- [vrc-vrcft/AGENTS.md](vrc-vrcft/AGENTS.md)
- [vrc-translate/README.md](vrc-translate/README.md)
- 参考工程：`E:\Dev\Kotlin\keel`（Keel 宿主与插件示例）
