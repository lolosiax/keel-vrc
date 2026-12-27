# vrc-translate

> keel-vrc 总仓中的 `vrc-translate/` 插件；系列说明见 [../README.md](../README.md)。

**基于 vrc-panel 悬浮 UI 与 OSC 通道的实时翻译系统**

启动后向同进程 `vrc-panel` 注册通用 overlay surface 显示译文：实时监听系统音频输出，通过 ASR 识别出日语还是英语，发送给 AUTODL 上的 DeepSeek 翻译为中文；同时以非独占方式侦听麦克风，翻译后经 `vrc-panel` 的 OSC 通道输出到 VRChat 聊天框。本插件强依赖 `vrc-panel`（`requires = ["vrc-panel"]`），自身不再加载 OpenVR、不直接发 UDP。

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

- 原生层：系统音频输出监听、麦克风非独占采集、ASR/翻译管线（`ovrt_engine.dll`，不初始化 OpenVR）。
- 翻译层：ASR 语种识别 + 调用 AUTODL 上的 DeepSeek 翻译为中文。
- 输出层：向 `vrc-panel` 注册 MVVM 通用 overlay surface 显示译文；聊天框经 `vrc-panel` 的 OSC 路由表发送。
- 工程组织按 keel 体系（原生核心 + keel 插件 + 控制面板）规划。

## 当前状态

- 链路一与链路二均已实现：
  - `native/`：`ovrt_engine.dll`（WASAPI 系统音频回环 + 麦克风非独占采集、能量 VAD 分段、whisper.cpp 转写、AUTODL DeepSeek 翻译）；不加载 `openvr_api.dll`、不做 OpenVR 渲染、不内置 OSC 发送；只通过 `ovrt_engine_set_chatbox_callback` 把聊天框译文交给插件。控制面板由通用 `keel-plugin-webview` 托管。
  - `core/` / `ui/`：共享设置与状态模型、Compose wasmJs 控制面板（只保留业务开关/语种/LLM 配置，不再含 OSC 端点与悬浮窗几何参数）。
  - `keel-plugin-vrc-translate/`：keel 插件，负责资源物化、配置持久化、引擎与面板生命周期、ASR 模型自动下载、向 `vrc-panel` 注册 `vrc-translate.main` surface 并每 300ms 推送 ViewModel、处理 `vrc-panel/overlay-event` 事件；向 VRC Panel 轮盘注册表注册动态项 `vrc-translate.toggle`（默认不占扇区，用户可在设置中勾选显示）（标签 `翻译：开/关`），通过 channel `vrc-panel/wheel-event` 的 `VrcPanelWheelEvent` 切换引擎启停并同步标签。
- 聊天框 OSC：强依赖 `vrc-panel`，经 `vrcPanelPlugin.sendChatbox(...)` 复用其 OSC 通道（含路由表）；原生层无 UDP 回退。
- 默认大模型端点为 AUTODL 上的 `DeepSeek-V4.1-Flash-1017`，API Key 不写入仓库也不设默认值，请在控制面板（API Key 密码框）或插件配置中填写；默认显式 HTTP 代理为 `http://127.0.0.1:7890`（可在面板中修改或留空直连）。
- whisper 运行器（whisper.cpp b5907）由 `tools/thirdparty/manifest.json` + `fetch.ps1` 按 SHA-256 拉取到 `.cache/thirdparty/whisper-windows/b5907/` 后再复制进插件资源打包，仓库不提交其二进制；`ggml-base.bin` 首次启动时自动下载到插件数据目录的 `whisper/` 下。第三方依赖与许可见根 [THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md)。
- 构建单文件可执行程序：`.\gradlew.bat :vrc-translate:keel-plugin-vrc-translate:keelExecutableMingwX64`，产物在 `vrc-translate/keel-plugin-vrc-translate/build/keel/mingwX64/OvrTranslate.exe`；单 exe 内嵌 `vrc-panel`，不含 `ovr-mock-plugin`。
- 开发联调：`keelRun` 自动先打包并同进程加载同仓 `vrc-panel` 与 sibling `../keel-xr` 的 `ovr-mock-plugin`（可用 `-Pkeel.xr.dir=<path>` 覆盖）；把 `vrc-panel` 运行模式设为「桌面调试模式（ovr-mock）」即可无 VR 调试。
