# keel-vrc

与 VRChat / SteamVR 相关的 [Keel](https://gitee.com/lolosia/keel) 插件系列仓库：一个 Gradle 构建、统一版本与发布流程，按插件分组存放。

## 插件

| 目录 | 插件 id | 说明 |
| --- | --- | --- |
| `vrc-panel/` | `vrc-panel` | SteamVR 悬浮面板 + 桌面配置面板：VRChat 好友位置、一键加入/邀请、模型 OSC 换装预设、OpenVR 径向轮盘；通过 `@PublicApi` 提供 `vrc-panel-api` 契约 |
| `vrc-vrcft/` | `vrc-vrcft` | `vrc-panel` 的扩展插件：内嵌 VRCFT 运行时（从插件包释放启动、自动分配 OSC 端口），把表情参数经 VRC Panel 的 OSC 通道转发并展示当前模型状态（`requires = ["vrc-panel"]`） |
| `vrc-translate/` | `vrc-translate` | 基于 OpenVR 运行时的实时翻译：系统音频 / 麦克风 ASR 识别 + DeepSeek 翻译，中文译文显示在 SteamVR 悬浮窗并经 OSC 输出到 VRChat 聊天框 |

## 环境要求

JDK 21、WebView2 Runtime、Node/pnpm（wasm 构建自动使用）；`vrc-panel` 与 `vrc-translate` 的原生模块另需 Visual Studio（C++ 桌面负载）+ CMake；`vrc-vrcft` 为纯 Kotlin 插件，但构建时需下载内嵌的 VRCFaceTracking 5.1.1.0 MSIX（官方自包含运行时，目标机无需另装 VRCFT / .NET 7）。Keel `0.3.0-SNAPSHOT` 需已发布到本机 mavenLocal（`E:\Dev\Kotlin\keel` 执行 `publishAllToMavenLocal`）。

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
- 加载器目录模式：把需要的 `.keel` 放入 `plugins/`（`keel-plugin-webview` / `keel-plugin-console` 为通用依赖），用 `Keel.exe --plugins plugins` 启动；`vrc-vrcft` 需与 `vrc-panel` 同时存在。
- 控制面板由通用 WebView 壳统一展示，页面标题 `VRC Panel`、`VRC VRCFT` 与 `OVR Translate`。

## 文档

- 系列规范：[AGENTS.md](AGENTS.md)
- 项目记忆：[doc/项目记忆.md](doc/项目记忆.md)
- 插件说明：[vrc-panel/README.md](vrc-panel/README.md)、[vrc-vrcft/README.md](vrc-vrcft/README.md)、[vrc-translate/README.md](vrc-translate/README.md)

## 第三方说明

- VRCFT 作为外部二进制/运行时依赖，不拷贝上游源码；构建时由 `tools/thirdparty/fetch-vrcft.ps1` 拉取固定版本并校验 SHA-256，随后嵌入 `vrc-vrcft` 的插件包。详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
