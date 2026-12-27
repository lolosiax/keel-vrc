# keel-vrc

与 VRChat / SteamVR 相关的 [Keel](https://gitee.com/lolosia/keel) 插件系列仓库：一个 Gradle 构建、统一版本与发布流程，按插件分组存放。

## 插件

| 目录 | 插件 id | 说明 |
| --- | --- | --- |
| `vrc-panel/` | `vrc-panel` | SteamVR 悬浮面板与通用悬浮 UI 宿主：VRChat 好友位置、OSC 换装预设、注册表轮盘（主菜单/社交/翻译/面捕/服装）、OSC 路由表、插件 overlay surface（MVVM）；通过 `@PublicApi` 提供 `vrc-panel-api` 契约 |
| `vrc-vrcft/` | `vrc-vrcft` | `vrc-panel` 的扩展插件：薄 C# 无头宿主加载官方 VRCFaceTracking.Core 做表情追踪与 OSC 转发（自动下载 .NET 10 运行时、自动分配端口、优雅退出/崩溃退避），面板含官方模块库与模块图片（`requires = ["vrc-panel"]`） |
| `vrc-translate/` | `vrc-translate` | 强依赖 `vrc-panel` 的实时翻译：系统音频 / 麦克风 ASR + DeepSeek 翻译，译文经 vrc-panel 通用悬浮窗显示、聊天框经 vrc-panel OSC 通道输出 |

> 开发调试用 `ovr-mock-plugin` 已迁至 sibling 仓库 `../keel-xr/ovr-mock-plugin`，不进入本仓发行包。

## 环境要求

JDK 21、WebView2 Runtime、Node/pnpm（wasm 构建自动使用）；`vrc-panel` 与 `vrc-translate` 的原生模块另需 Visual Studio（C++ 桌面负载）+ CMake；`vrc-vrcft` 为纯 Kotlin 插件 + 薄 C# 宿主，构建时需 .NET SDK 10 并下载 VRCFaceTracking 5.1.1.0 MSIX 抽取 Core，运行期缺 .NET 10 时自动下载 10.0.16 运行时，目标机无需另装 VRCFT。Keel `0.3.0-SNAPSHOT` 需已发布到本机 mavenLocal（`E:\Dev\Kotlin\keel` 执行 `publishAllToMavenLocal`）；上游 `keel-xr` 工件（`moe.lolosia.keel.xr:keel-xr-api` / `keel-xr-ui`、`moe.lolosia.keel:keel-plugin-xr-ui-api`、宿主插件 `moe.lolosia.keel.plugins:keel-plugin-xr-ui`，以及迁入的 `keel-ui` / `keel-ui-ksp` / `keel-plugin-webview`，`0.3.0-SNAPSHOT`）同样需由 `E:\Dev\Kotlin\keel-xr` 发布到本机 mavenLocal；`keel-plugin-webview` 已标记 legacy，仅保留为现有 Compose wasmJs 配置页过渡宿主。

## 构建与运行

从仓库根执行：

```powershell
# 编译各插件的面板与共享模块
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-translate:core:compileKotlinMetadata :vrc-translate:ui:compileKotlinWasmJs

# 原生引擎（vrc-panel / vrc-translate）
.\gradlew.bat :vrc-panel:native:nativeBuild
.\gradlew.bat :vrc-translate:native:nativeBuild

# 打包插件（产物在各模块 build/keel/*.keel）
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelPackage

# 开发启动（vrc-vrcft 会联动加载并先打包 vrc-panel）
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

## 使用

- 单 exe：`vrc-panel` 可打 `VrcPanel.exe`、`vrc-translate` 可打 `OvrTranslate.exe`，数据根为 `%LOCALAPPDATA%\Keel`。
- 加载器目录模式：把需要的 `.keel` 放入 `plugins/`（`keel-plugin-webview` / `keel-plugin-console` 为通用依赖），用 `Keel.exe --plugins plugins` 启动；`vrc-vrcft` 与 `vrc-translate` 均强依赖 `vrc-panel`（`vrc-translate` 单 exe 已内嵌它）。
- 无 VR 调试：开发启动会自动构建并加载 sibling `../keel-xr` 的 `ovr-mock-plugin`（可用 `-Pkeel.xr.dir=<path>` 覆盖）；把 `vrc-panel` 设置的运行模式改为「桌面调试模式（ovr-mock）」，预览窗口按住 `R`/`Alt` 展开轮盘、鼠标模拟手柄位移、松开确认，`Esc`/右键取消；预览中显示 Dashboard 时可直接用鼠标点击镜像的 Keel WebView 面板。发行 exe 不含该插件。
- 控制面板由通用 WebView 壳统一展示，页面标题 `VRC Panel`、`VRC VRCFT` 与 `OVR Translate`。

## 文档

- 系列规范：[AGENTS.md](AGENTS.md)
- 项目记忆：[doc/项目记忆.md](doc/项目记忆.md)
- 插件说明：[vrc-panel/README.md](vrc-panel/README.md)、[vrc-vrcft/README.md](vrc-vrcft/README.md)、[vrc-translate/README.md](vrc-translate/README.md)

## 第三方说明

- 仓库不提交任何第三方源码、单头文件或预编译二进制。构建期依赖（RmlUi 6.3、FreeType 2.15.0、nlohmann/json 3.11.3、OpenVR 2.18.4 头文件、whisper.cpp b5907 Windows 运行时）统一由 `tools/thirdparty/manifest.json` + `tools/thirdparty/fetch.ps1` 按固定 URL + SHA-256 拉取到 `.cache/thirdparty/`（gitignore）后编译/打包；许可证文本在 `tools/thirdparty/licenses/`。
- VRCFT 作为外部二进制依赖，不拷贝上游源码；构建时由 `tools/thirdparty/fetch-vrcft.ps1` 拉取固定版本 MSIX 并校验 SHA-256，仅抽取 Core 与 `fti_osc.dll` 供 `vrc-vrcft` 的薄宿主加载；目标机缺失 .NET 10 运行时由插件自动下载固定版本。详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
