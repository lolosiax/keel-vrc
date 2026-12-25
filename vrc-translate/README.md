# vrc-translate

> keel-vrc 总仓中的 `vrc-translate/` 插件；系列说明见 [../README.md](../README.md)。

**基于 OpenVR 运行时的实时翻译系统**

启动后注入 OpenVR 悬浮窗：实时监听系统音频输出，通过 ASR 识别出日语还是英语，发送给 AUTODL 上的 DeepSeek 翻译为中文，显示在该悬浮窗上；同时以非独占方式侦听麦克风，翻译后使用 OSC 协议输出到 VRChat 聊天框。

## 我们要做什么

### 链路一：系统音频 → 悬浮窗

1. **注入悬浮窗**：程序启动后，在 OpenVR 运行时中注入一个悬浮窗。
2. **监听系统音频输出**：实时捕获系统正在播放的音频输出。
3. **ASR 识别语种**：对音频做语音识别，识别出说话内容是日语还是英语。
4. **调用 DeepSeek 翻译**：把识别出的文本发送给部署在 AUTODL 上的 DeepSeek，翻译为中文。
5. **显示翻译结果**：把中文译文实时显示在 OpenVR 悬浮窗上。

### 链路二：麦克风 → VRChat 聊天框

1. **侦听麦克风（非独占）**：监听麦克风输入，不独占麦克风设备，不影响 VRChat 等其他程序同时使用。
2. **识别并翻译**：对麦克风语音做识别与翻译。
3. **OSC 输出**：通过 OSC 协议把翻译结果输出到 VRChat 聊天框。

## 项目形态（规划）

参照 `keel`、`lolosia-keel-plugins` 与 `kigers-live-helper`：

- 原生层：OpenVR 悬浮窗注入与显示、系统音频输出监听、麦克风非独占采集。
- 翻译层：ASR 语种识别 + 调用 AUTODL 上的 DeepSeek 翻译为中文。
- 输出层：OpenVR 悬浮窗显示中文译文；OSC 输出到 VRChat 聊天框。
- 工程组织按 keel 体系（原生核心 + keel 插件 + 控制面板）规划。

## 当前状态

- 链路一与链路二均已实现：
  - `native/`：`ovrt_engine.dll`（WASAPI 系统音频回环 + 麦克风非独占采集、能量 VAD 分段、whisper.cpp 转写、AUTODL DeepSeek 翻译、OpenVR 悬浮窗渲染、VRChat OSC 输出）与 `ovrt_webview.dll`（WebView2 控制面板外壳）。
  - `core/` / `ui/`：共享设置与状态模型、Compose wasmJs 控制面板。
  - `keel-plugin-vrc-translate/`：keel 插件，负责资源物化、配置持久化、引擎与面板生命周期、ASR 模型自动下载。
- 默认大模型配置取自 AUTODL 上的 `DeepSeek-V4.1-Flash-1017`，默认显式 HTTP 代理为 `http://127.0.0.1:7890`（可在面板中修改或留空直连）。
- whisper 运行器随插件打包；`ggml-base.bin` 首次启动时自动下载到插件数据目录的 `whisper/` 下。
- 构建单文件可执行程序：`.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelExecutableMingwX64`，产物在 `vrc-translate/keel-plugin-vrc-translate/build/keel/mingwX64/OvrTranslate.exe`。
