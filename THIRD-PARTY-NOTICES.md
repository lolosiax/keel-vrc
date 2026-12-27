# 第三方组件说明（THIRD-PARTY-NOTICES）

本仓库不提交第三方源码、单头文件或预编译二进制；所有第三方依赖都在构建期按固定版本 URL + SHA-256 下载校验到 `.gitignore` 的 `.cache/thirdparty/<lib>/<version>/`（或由插件在运行期下载到自身 `dataDir`），再参与编译/打包。许可证文本随仓库保存在 `tools/thirdparty/licenses/` 并随产物分发。

## 构建期第三方（`tools/thirdparty/manifest.json` + `fetch.ps1`）

| 项目 | 用途 | 许可证 | 固定版本与来源 | 校验 / 接入方式 |
| --- | --- | --- | --- | --- |
| RmlUi | `vrc-panel` 原生悬浮窗/轮盘的 RML/RCSS 布局与 D3D11 离屏渲染（Win32 + DX11 后端随 `vrcp_engine.dll` 静态链接） | MIT | **6.3**：https://github.com/mikke89/RmlUi/archive/refs/tags/6.3.tar.gz | SHA-256 `d977298bb6147610e5984d5db85ddf284020d655a8713913f6982074f1dbdede`；解压到 `.cache/thirdparty/rmlui/6.3`；许可文本 `tools/thirdparty/licenses/rmlui/LICENSE.txt` |
| FreeType | RmlUi 的字体引擎（关闭 PNG/BZip2/HarfBuzz/Brotli/HVF，仅保留字形解析） | FTL（FreeType License，可选 GPLv2+） | **2.15.0**：https://github.com/freetype/freetype/archive/refs/tags/VER-2-15-0.tar.gz | SHA-256 `87c7f1f8699b91e89f773f7dcfa505b044e1dae67f62a55d4e29c3afdcac4fb8`；解压到 `.cache/thirdparty/freetype/2.15.0`；许可文本 `tools/thirdparty/licenses/freetype/{LICENSE.TXT,FTL.TXT}` |
| nlohmann/json | `vrc-translate` 原生引擎的 JSON 编解码（单头文件） | MIT | **3.11.3**：https://github.com/nlohmann/json/releases/download/v3.11.3/json.hpp | SHA-256 `9bea4c8066ef4a1c206b2be5a36302f8926f7fdc6087af5d20b417d0cf103ea6`；落到 `.cache/thirdparty/nlohmann-json/3.11.3/nlohmann/json.hpp`；许可文本 `tools/thirdparty/licenses/nlohmann-json/LICENSE.MIT` |
| OpenVR SDK 头文件 | `vrc-panel` 的 `openvr.h`（`ovr-mock-plugin` 已迁至 `keel-xr` 仓库，同版本拉取；不链接 Valve 运行库，运行期动态解析） | BSD-3-Clause | **2.18.4**：https://raw.githubusercontent.com/ValveSoftware/openvr/v2.18.4/headers/openvr.h | SHA-256 `8a60c7fca0541b5819da9b0ecdbaec9cb99a471887b652b62f034b96746b5fa9`；落到 `.cache/thirdparty/openvr/2.18.4/openvr.h`；许可文本 `tools/thirdparty/licenses/openvr/LICENSE` |
| whisper.cpp Windows 运行时 | `vrc-translate` 的 `whisper-cli.exe` + 12 个依赖 DLL（语音转写），复制进插件 `resources/whisper/` | MIT | **b5907（whisper.cpp 1.9.6）**：https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-x64.zip | SHA-256 `ecca07b277d943e9b9f4712856a144b857271a6b333104e511e1988e80db582b`；只抽取 `Release/` 下 13 个文件到 `.cache/thirdparty/whisper-windows/b5907`；许可文本 `tools/thirdparty/licenses/whisper-windows/LICENSE` |

- 拉取命令：`powershell -NoProfile -ExecutionPolicy Bypass -File tools/thirdparty/fetch.ps1 -Name all`（可传 `-Name rmlui,freetype,openvr` 等；支持 `HTTPS_PROXY` 或 `-Proxy`）。Gradle 的 native/资源任务会自动调用该脚本。
- 升级依赖时同步修改 `tools/thirdparty/manifest.json` 的 `version` / `url` / `sha256` / `size`，并更新本表与 `tools/thirdparty/licenses/`。
- `tools/thirdparty/vrcft.json` + `fetch-vrcft.ps1` 沿同一模式独立管理 VRCFT（见下）。

## 外部运行时 / 用户本机依赖

| 项目 | 用途 | 许可证 | 官网 / 仓库 | 接入方式 |
| --- | --- | --- | --- | --- |
| VRCFaceTracking (VRCFT) | 表情追踪运行时与 OSC 数据源（`vrc-vrcft` 用薄 C# 无头宿主加载其 Core 库） | Apache-2.0 | https://github.com/benaclejames/VRCFaceTracking | 构建时由 `tools/thirdparty/fetch-vrcft.ps1` 按 `tools/thirdparty/vrcft.json` 下载官方 MSIX 并校验 SHA-256，只抽取 `VRCFaceTracking.Core.dll`、`Newtonsoft.Json.dll`、`Microsoft.Extensions.Logging.Abstractions.dll`、`fti_osc.dll` 到 `.cache/thirdparty/vrcft/5.1.1.0/core`，随 `vrc-vrcft` 的薄宿主打包进插件资源 `resources/vrcft/` |
| .NET Runtime | 薄宿主的运行环境（framework-dependent net10.0；缺失时由 `vrc-vrcft` 自动下载固定版本） | MIT | https://github.com/dotnet/runtime | 运行期由 `vrc-vrcft` 的 `dotnet-runtime.ps1` 下载 `10.0.16` win-x64 zip 并校验 SHA-512 后解压到插件 `dataDir/dotnet` |

- 固定版本：VRCFaceTracking **5.1.1.0**（官方 MSIX，67,074,035 字节；本仓只使用其中未改动的 Core 程序集与 OSC 原生库，不打包官方 WinUI / WindowsAppSDK / 其自带 .NET 运行时）。
  - 下载地址：`https://github.com/benaclejames/VRCFaceTracking/releases/download/5.1.1.0/VRCFaceTracking_5.1.1.0_x64.msix`
  - SHA-256：`ecca131ff8218612fffa0d3d9f6b3dd95fa1ae98de786914f2935d5a191acc49`
- 本仓不提交上游源码或二进制；`vrc-vrcft` 以薄 C# 无头宿主加载官方 `VRCFaceTracking.Core.dll`，追踪模块（Pico4SAFT 等）与 `LocalSettings.json` 沿用 `%APPDATA%\VRCFaceTracking`。
- `vrc-vrcft` 的 OSC 端口仅在宿主进程内存中覆盖，宿主不落盘设置，不修改默认客户端的 `LocalSettings.json`（默认保持 `9000` / `9001` / `127.0.0.1`）。
- `vrc-vrcft` 的面板布局与官方模块库逻辑参考并改写了上游 Apache-2.0 的 `ShellPage.xaml`、`MainPage.xaml`、`OutputPage.xaml`、`SettingsPage.xaml`、`ModuleRegistryPage.xaml` / `ModuleRegistryDetailControl.xaml` 及 `ModuleDataService` / `ModuleInstaller` / `ModuleRegistryViewModel` 行为，界面与业务以 Compose / Kotlin 重写，未拷入上游源码文件。
