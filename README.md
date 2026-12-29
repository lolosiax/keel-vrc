<div align="center">

<img src="assets/icons/keel-vrc.svg" width="112" alt="keel-vrc" />

# keel-vrc

**A Keel plugin platform for VRChat / SteamVR**

An extensible plugin platform that turns overlay panels, real-time translation, expression tracking and VRCLS subtitle translation into independent `.keel` plugins: one Gradle build, version catalog and release pipeline, dynamically loaded by the [Keel](https://gitee.com/lolosia/keel) host, sharing [keel-xr](https://gitee.com/lolosia/keel-xr) declarative windows, system wheel and IME keyboard in VR.

[中文](README.zh.md) · English

[Plugins](#plugins) · [Preview](#preview) · [Features](#core-features) · [Requirements](#requirements) · [Build & Run](#build--run) · [Third-party & Security](#third-party--security) · [Documentation](#documentation)

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Kotlin/Native](https://img.shields.io/badge/Kotlin%2FNative-mingwX64-7F52FF)](https://kotlinlang.org/docs/native-overview.html)
[![Keel](https://img.shields.io/badge/Keel-0.3.0--SNAPSHOT-4E7FEA)](https://gitee.com/lolosia/keel)
[![keel-xr](https://img.shields.io/badge/keel--xr-0.3.0--SNAPSHOT-6FA8FF)](https://gitee.com/lolosia/keel-xr)
[![License](https://img.shields.io/badge/License-MIT-3DA639)](LICENSE)

</div>

## Preview

> Real-device Pico VR screenshots: `vrc-vrcls` overlay window with the `keel-xr-ui` virtual keyboard and system IME, and `vrc-translate` + `vrc-vrcft` overlay windows shown side by side.

| VRCLS with virtual keyboard & IME | OVR Translate + VRCFaceTracking overlays |
| --- | --- |
| ![VRCLS with virtual keyboard & IME](assets/screenshots/vrcls-keyboard-ime.jpg) | ![OVR Translate + VRCFaceTracking overlays](assets/screenshots/vr-multi-window.jpg) |
| `vrc-vrcls` main window with the virtual keyboard and Chinese IME candidates | `vrc-translate` and `vrc-vrcft` overlay windows rendered together in VR |

## Plugins

| Icon | Directory | Plugin id | Description |
| --- | --- | --- | --- |
| <img src="assets/icons/vrc-panel.svg" width="28" alt="vrc-panel" /> | `vrc-panel/` | `vrc-panel` | SteamVR overlay panel and general overlay UI host: VRChat friend locations, OSC avatar preset switching, system wheel slots, OSC routing table, OpenVR overlay surfaces; publishes `@PublicApi` contract artifact `vrc-panel-api` |
| <img src="assets/icons/vrc-vrcft.svg" width="28" alt="vrc-vrcft" /> | `vrc-vrcft/` | `vrc-vrcft` | `vrc-panel` extension plugin: a thin headless C# host running the official [VRCFaceTracking](https://github.com/benaclejames/VRCFaceTracking) Core for expression tracking and OSC forwarding (auto-downloads the .NET 10 runtime, allocates ports, backs off on crash); the panel provides the official module library with module images |
| <img src="assets/icons/vrc-translate.svg" width="28" alt="vrc-translate" /> | `vrc-translate/` | `vrc-translate` | Real-time translation on top of `vrc-panel`: system audio / microphone ASR + DeepSeek translation, subtitles shown in a keel-xr-ui overlay window, chatbox output through the vrc-panel OSC channel |
| <img src="assets/icons/vrc-vrcls.svg" width="28" alt="vrc-vrcls" /> | `vrc-vrcls/` | `vrc-vrcls` | Migrated [VoiceLinkVR (VRCLS)](https://github.com/VoiceLinkVR/VRCLS) plugin: text translation (up to 3 target languages), account / guest trial, quota and usage details, translation history, VRChat chatbox output; requires `vrc-panel` |

> The development `ovr-mock-plugin`, the declarative UI host `keel-plugin-xr-ui` and the desktop main-panel host `keel-plugin-xr-desktop` live in the sibling repository [keel-xr](../keel-xr) and are not included in any plugin package of this repository.

## Core Features

- **Unified build and versioning**: a single Gradle build and a single version catalog `gradle/libs.versions.toml`; all plugins share Kotlin `2.4.20`, Compose `1.11.1`, Keel / keel-xr `0.3.0-SNAPSHOT`.
- **Independent delivery**: each plugin produces its own `.keel` package; `vrc-panel` can also build the single executable `VrcPanel.exe`, and `vrc-translate` can build `OvrTranslate.exe`; multiple plugins can be loaded into the same Keel host process.
- **Unified VR / desktop UI**: fully migrated to `keel-xr-ui` declarative UI (Mica surfaces, theme presets, window chrome, DPI and scale persistence); `vrc-panel` / `vrc-translate` / `vrc-vrcft` / `vrc-vrcls` all register as independent VR overlay windows, integrated with the keel-xr system wheel and desktop main-panel pages.
- **VR overlay keyboard and system IME**: the `keel-xr-ui` host provides traditional five-row / Android-style 3D keyboard popups wired to the hidden Windows IMM32 host for Chinese composition, candidates, word selection and commit; keyboard window-chrome mode supports moving, resizing, DPI and theme adjustment, with pose persisted per user settings.
- **VRCLS subtitle translation**: live subtitle stream in the main view, translation settings (source language / three target languages / filters / chatbox template), user center (login / guest trial, daily quota, boost packs, interval usage tables); the text protocol matches the VoiceLinkVR V2 HTTP guide.
- **Security and privacy**: VRChat session cookies and VRCLS tokens are encrypted with Windows DPAPI and stored in the plugin data directory; logs and the repository never record cookies / tokens / passwords / real API keys; default configuration contains no real credentials.

## Requirements

- **JDK 21**.
- **Visual Studio (C++ desktop workload) + CMake**: for the native engines of `vrc-panel` / `vrc-translate` and the OpenVR / IME native hosts in keel-xr.
- **.NET SDK 10**: only needed to build the thin C# host of `vrc-vrcft` and fetch VRCFT dependencies; the plugin automatically downloads a pinned .NET 10 runtime when missing on the target machine.
- **Keel artifacts**: first run `publishAllToMavenLocal` in the sibling `../keel` repository so `moe.lolosia.keel:*:0.3.0-SNAPSHOT` exists in the local mavenLocal.
- **keel-xr artifacts**: publish `keel-xr-api`, `keel-xr-ui`, `keel-plugin-xr-ui-api`, `keel-plugin-xr-desktop-api` and the host plugins `keel-plugin-xr-ui` / `keel-plugin-xr-desktop` (all `0.3.0-SNAPSHOT`) from the sibling `../keel-xr`.
- **SteamVR**: required for real-device runs; `ovr-mock-plugin` can be used for headless debugging.

## Build & Run

All commands are run from the repository root (Windows):

```powershell
# Quick compile of each plugin's Kotlin modules
.\gradlew.bat :vrc-panel:core:compileKotlinMetadata :vrc-panel:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcft:core:compileKotlinMetadata :vrc-vrcft:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-translate:core:compileKotlinMetadata :vrc-translate:ui:compileKotlinWasmJs
.\gradlew.bat :vrc-vrcls:core:compileKotlinMetadata :vrc-vrcls:keel-plugin-vrc-vrcls:compileKotlinMingwX64

# Native libraries (vrc-panel / vrc-translate)
.\gradlew.bat :vrc-panel:native:nativeBuild
.\gradlew.bat :vrc-translate:native:nativeBuild

# Package plugins (artifacts under each build/keel/*.keel)
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelPackage
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelPackage
.\gradlew.bat :vrc-vrcls:keel-plugin-vrc-vrcls:keelPackage

# Public @PublicApi contract artifacts (published to local mavenLocal)
.\gradlew.bat :vrc-panel:vrc-panel-api:publishToMavenLocal

# Development run: load the full suite (keel-xr-ui + desktop host + ovr-mock + all business plugins)
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.xrUi=true"
.\gradlew.bat :vrc-vrcls:keel-plugin-vrc-vrcls:keelRun "-Pkeel.run.xrUi=true"
.\gradlew.bat :vrc-vrcft:keel-plugin-vrc-vrcft:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelRun "-Pkeel.run.serveMs=9000" "-Pkeel.run.port=off"
```

- `keelPrepareRun` automatically builds the sibling `../keel-xr` `ovr-mock-plugin` (override with `-Pkeel.xr.dir=<path>`) and the `.keel` packages of `vrc-panel` / `vrc-translate` / `vrc-vrcft` / `vrc-vrcls` in this repository.
- To try declarative windows / system wheel / keyboard and IME, append `-Pkeel.run.xrUi=true` to load `keel-plugin-xr-ui` from mavenLocal (`keelRun` also loads `keel-plugin-xr-desktop` by default to host desktop main-panel pages).
- See [doc/项目记忆.md](doc/项目记忆.md) and [vrc-panel/README.md](vrc-panel/README.md) for real SteamVR and mock-mode development notes and keyboard / mouse virtual controller controls.

## Usage

- **Single executable**: `vrc-panel` produces `VrcPanel.exe` and `vrc-translate` produces `OvrTranslate.exe`; the default data root is `%LOCALAPPDATA%\Keel`.
- **Loader directory mode**: put the required `.keel` files into `plugins/` (`keel-plugin-webview` / `keel-plugin-console` are generic dependencies) and start with `Keel.exe --plugins plugins`; `vrc-vrcft`, `vrc-translate` and `vrc-vrcls` all require `vrc-panel`.
- **Debugging without VR**: set the `vrc-panel` runtime mode to desktop debug mode (ovr-mock); hold `R` / `Alt` in the preview window to open the wheel, move the mouse as a virtual controller, release to confirm, `Esc` / right click to cancel; release artifacts never include the mock plugin.

## Third-party & Security

- The repository never commits third-party source, single headers or prebuilt binaries. Build-time dependencies (RmlUi 6.3, FreeType 2.15.0, nlohmann/json 3.11.3, OpenVR 2.18.4 headers, whisper.cpp b5907 Windows runtime, etc.) are fetched with pinned URLs and SHA-256 into `.cache/thirdparty/` (gitignored) by [tools/thirdparty/manifest.json](tools/thirdparty/manifest.json) + [tools/thirdparty/fetch.ps1](tools/thirdparty/fetch.ps1); license texts live in `tools/thirdparty/licenses/`.
- VRCFT is an external binary dependency: the official MSIX is fetched and Core extracted through a pinned-version verification script; upstream source never enters the repository. See [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for the complete list.
- **Security red lines**: do not read or write VRChat process memory, do not inject into the game process; do not read or decrypt VRCX credentials; logs and the repository never contain cookies / tokens / passwords / real API keys / internal addresses; examples use placeholders.
- Run `powershell -NoProfile -ExecutionPolicy Bypass -File tools/check-thirdparty.ps1` before committing to guard third-party compliance.

## Documentation

- Series conventions and development constraints: [AGENTS.md](AGENTS.md)
- Project notes and pitfalls: [doc/项目记忆.md](doc/项目记忆.md)
- UI migration TODOs: [doc/UI迁移到keel-xr-ui待办.md](doc/UI迁移到keel-xr-ui待办.md)
- VRCLS migration research: [doc/VRCLS调研与vrc-translate接入方案.md](doc/VRCLS调研与vrc-translate接入方案.md)
- Plugin guides:
  - [vrc-panel/README.md](vrc-panel/README.md)
  - [vrc-vrcft/README.md](vrc-vrcft/README.md)
  - [vrc-translate/README.md](vrc-translate/README.md)
  - [vrc-vrcls/README.md](vrc-vrcls/README.md)
- Upstream [keel-xr](../keel-xr): declarative UI, OpenVR runtime, windows / wheel and virtual keyboard IME.

## License

[MIT](LICENSE) © 2026 洛洛希雅Lolosia
