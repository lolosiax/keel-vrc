# AGENTS.md —— vrc-vrcft 插件约定

> 位于 keel-vrc 总仓的 `vrc-vrcft/` 目录；系列级规范（单构建、版本、第三方依赖、发布规则等）见 [../AGENTS.md](../AGENTS.md)。
> 本文件是 vrc-vrcft 的规范性文档（约定，不是教程）：写代码、改结构、加依赖都按这里来。
> 与代码冲突时以代码为准，并顺手回来修本文。
> 当前进度、已验证结果与踩坑见 [doc/项目记忆.md](doc/项目记忆.md)。

## 0. 项目定位

- 产品名 **VRC VRCFT**：VRC Panel 的扩展插件，后续接入 VRCFT 表情追踪并复用 VRC Panel 的 OSC 通道与当前模型状态。
- 插件 id `vrc-vrcft`、包根 `moe.lolosia.vrcft`、Gradle 路径前缀 `:vrc-vrcft:`（模块 `:vrc-vrcft:core`、`:vrc-vrcft:ui`、`:vrc-vrcft:keel-plugin-vrc-vrcft`）、版本 `0.1.0`；`@UiApi` id `vrcft`；配置 section `vrcft`。
- 形态：**纯桌面面板**的 Keel 插件：K/N 插件 + Compose wasmJs 控制面板（由 `keel-plugin-webview` 通用 WebView2 壳托管），当前无 `native/` 模块。
- 交付形态：`.keel` 插件包（`keelPackage` / `keelPackageRelease`），由 Keel 加载器与 `vrc-panel` 同进程加载；`plugin.json` 声明 `requires = ["vrc-panel"]`，依赖 vrc-panel 先启用。
- 跨插件契约：同仓工程依赖 `api(project(":vrc-panel:vrc-panel-api"))`（目录 `vrc-panel/keel-plugin-vrcpanel/api`，由 `vrc-panel` 经 `@PublicApi` 机制生成）；外部独立插件消费发布坐标 `moe.lolosia.keel:vrc-panel-api:0.3.0-SNAPSHOT`。通过生成的 `context.vrcPanelPlugin` / `context.vrcPanelPluginOrNull` 调用。
- 长驻边界：
  - `core/`：纯 KMP 共享 DTO、`VrcftPort`、`@UiApi` 契约，不引用平台 API / Compose / 文件系统。
  - `ui/`：Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock），只经 `VrcftPort` 取数据。
  - `keel-plugin-vrc-vrcft/`：唯一 `@KeelPluginMain` 入口 + `plugin.json` + 资源打包；调用 vrc-panel 的 PublicApi 并做降级。

## 1. 目录与边界

```text
vrc-vrcft/                            （总仓 keel-vrc 下的插件组目录，Gradle 前缀 :vrc-vrcft:）
├── core/                             纯 KMP 共享模型 DTO、VrcftPort、@UiApi 契约（无平台 API、无 Compose）
├── ui/                               Compose Multiplatform 控制面板（jvm + wasmJs；浏览器直开用 Mock）
├── keel-plugin-vrc-vrcft/            唯一 @KeelPluginMain 入口 + plugin.json + UI 资源打包
├── AGENTS.md / README.md
└── doc/                              项目记忆
```

硬性边界：

- `core` 不引用平台 API / Compose / 文件系统。
- `ui` 只通过 `VrcftPort` 端口取数据，不直接写业务状态机；不写自研 WebView bridge / `bridge.js`。
- `keel-plugin-vrc-vrcft` 只依赖 `keel-api` / `keel-ui` / `core` 与 `*-api` 契约库，禁止反向依赖 `keel-host`。
- 配置面板统一由 `keel-plugin-webview` 托管，不打包私有 `*_webview.dll` / `WebView2Loader.dll`。
- 不认知 vrc-panel 的内部实现与 C++ 原生层；跨插件只走 `vrc-panel-api` 暴露的 `@PublicApi` 方法。
- **安全红线**：日志与仓库不出现 cookie / token / 密码 / 真实凭据。

## 2. 版本与依赖

- 版本唯一来源总仓 `gradle/libs.versions.toml`：Kotlin `2.4.20`、KSP `2.3.12`、Compose `1.11.1`、kotlinx-serialization `1.11.0`、coroutines `1.11.0`、keel `0.3.0-SNAPSHOT`。不要在 `vrc-vrcft/` 内再建 catalog / wrapper / settings。
- keel 工件从本机 mavenLocal 解析，先确保 `E:\Dev\Kotlin\keel` 执行过 `publishAllToMavenLocal`。
- `keelAbi { version = libs.versions.keel.get() }` 必须显式指向 keel 版本（不是插件版本 0.1.0）。
- 改了 `vrc-panel` 的 `@PublicApi` 声明 / DTO 后，同仓 `:vrc-vrcft:*` 下一次构建直接生效；要给外部插件用时再执行 `.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal`。
- 新增依赖先改总仓 catalog，不在子模块写死版本。

## 3. 插件与 keel 约定

- `plugin.json`：`id = "vrc-vrcft"`、`abiVersion = 1`、`entry = "keel_plugin_worker_main"`、`lib.mingwX64 = "lib/mingwX64/keel_plugin_vrc_vrcft.dll"`、`resources = "resources/"`、`requires = ["vrc-panel"]`。
- UI：`@UiApi("vrcft")` 的 suspend service；`onLoad` 里 `context.ui.register(UiPage(id="main", title="VRC VRCFT", order=40, entry="index.html"))` + `context.ui.provide(VrcftUiDispatcher(service))`；`onDisable` 反向 `unprovide("vrcft")` + `unregister("main")`。
- `@UiApi` 方法必须 `suspend`、0 或 1 个参数、不能 nullable / 泛型 / 直接集合；返回 `String` 时空串表示成功、非空为可展示错误。
- 配置：section `vrcft`，经 `context.config.read/write` + `save()` 持久化到 `config/plugins/vrc-vrcft.yaml`；不要自建用户目录。
- PublicApi 使用：
  - `context.vrcPanelPluginOrNull` / `context.vrcPanelPlugin` 等目录查找**只能在插件 Worker 线程**调用（`onEnable` 或 `ctx.onWorker { }`）；在 IO 协程里直接调用会触发 `HostLink` 非 Worker 线程告警并走阻塞兜底。
  - 取到代理后，`avatarId()`、`sendOscMessages(...)` 等 `suspend` 方法自身走异步桥，可在 IO 协程中轮询。
  - `vrc-panel` 未加载时返回 null（降级为“不可用”状态），不要抛异常打断插件启用。
- 打开终端：`Message(target = "console", channel = "console", payload = "open".encodeToByteArray())`，不自带终端窗口。
- 退出：不调用 `ExitProcess`；`onDisable` 取消轮询协程并有界退出。
- 资源同步任务 `copyUi` 必须同时挂在 `keelPackage` / `keelPackageRelease` / `keelPrepareRun`。
- Kotlin 注释里不要出现 `/*`（K/N 块注释可嵌套，打包可能吞掉后续代码）。

## 4. 数据契约

- Kotlin 模型唯一真源：`core/src/commonMain/kotlin/moe/lolosia/vrcft/model/`（`VrcftSettings`、`VrcftSnapshot`）；端口 `port/VrcftPort.kt`；UI 契约 `api/VrcftUiApi.kt`（`@UiApi("vrcft")`）。
- 跨插件输入契约来自 `vrc-panel-api`：`VrcPanelOscKind`、`VrcPanelOscMessage`（`moe.lolosia.vrcpanel.api`）与镜像类型 `moe.lolosia.vrcpanel.plugin.VrcPanelPlugin`；不要在本插件重复定义，也不要在源码里复制其镜像。
- 修改 `@UiApi` / DTO 时，同步更新 `ui/` 适配器、插件 service、本文档与 `doc/项目记忆.md`。

## 5. 构建与验证（从总仓根 `keel-vrc/` 执行）

```powershell
# 快速编译
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs

# 插件包
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackageRelease

# 开发启动（同进程加载 console、webview 与同仓 vrc-panel 的 .keel）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

- 前置：`E:\Dev\Kotlin\keel` 已 `publishAllToMavenLocal`；同仓 `:vrc-panel:keel-plugin-vrcpanel:keelApiGenerate` 由 `:vrc-panel:vrc-panel-api` 自动依赖。
- `runPluginFile` 指向 `rootProject.file("vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel")`，并且 `keelPrepareRun` 显式 `dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")`，不会用到过期上游包。
- 配置阶段 `keel-plugin-gradle-plugin` 可能提示 `plugin.json 的 requires 里有未登记的能力：vrc-panel`：这是其内置能力映射表不含第三方插件 id 所致；`runPluginFile` 已提供同仓 `.keel`，不影响运行。
- `keelRun` 不带 `-Pkeel.run.serveMs=...` 时保持运行；带 `9000` 会在 9 秒后自动退出。
- 改代码至少跑对应 `keelRun` 冒烟，确认日志出现 `已连接 VRC Panel 插件` 与 `WebView 窗口已启动：pages=vrc-panel/main, vrc-vrcft/main`。
- 提交前 `git status` 不带入 `build/`、`.gradle/`、`.kotlin/`、`local.properties`、`node_modules/`、`dist/`。

## 6. 代码风格

- Kotlin 官方风格，4 空格缩进；注释与用户文案用中文；不加 emoji。
- 不写多余 `public`；业务代码 import 可用通配，Compose 页面逐条 import。
- 注释只解释「为什么 / 约束 / 不变量」，不写改动历史；用 KDoc。
- 一个 `.kt` 一个顶层类型（class / object / interface / enum）；嵌套类随宿主；`private` 顶层辅助声明不受限。
- 展示文案只在一处维护，Kotlin 与 C++ 不重复写两份错误文案。

## 7. 进一步阅读

- [doc/项目记忆.md](doc/项目记忆.md)
- 总仓规范：[../AGENTS.md](../AGENTS.md)
- 上游插件约定：[../vrc-panel/AGENTS.md](../vrc-panel/AGENTS.md)（提供 `vrc-panel-api` 与 OSC / 模型状态）
- 参考工程：`E:\Dev\Kotlin\keel\keel-template-ui`（最小 UI 模板）、`E:\Dev\Kotlin\keel\keel-example-dog`（消费 `@PublicApi` 的插件示例）
