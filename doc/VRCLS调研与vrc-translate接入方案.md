# VRCLS 调研与 vrc-translate 接入方案

> 状态：调研与方案稿（待评审，尚未实施）
> 日期：2026-12-27
> 调研对象：https://github.com/VoiceLinkVR/VRCLS （`main` @ `5b489c4504a9a9b14460a609a9799df8e6eda1c0`，2026-06-25）
> 关联：`vrc-translate`（实时翻译）、`vrc-panel`（通用 overlay surface / OSC 通道）

## 0. 结论摘要

| 问题 | 结论 |
| --- | --- |
| VRCLS 能不能封装 | **不封包，按源码协议在 `vrc-translate` 内转写云端 API 客户端**。VRCLS 是朋友的付费服务，不麻烦对方改代码/出 SDK；仓库无 LICENSE 也不应复制/分发其源码或程序。2026-12-27 实测其云端 API 仍可用（guest 匿名试用、`/v2/api/func/webtranslate`、`/v2/api/account/usage`、`/v2/api/tts/engines` 均返回 200），协议与源码一致，可直接转写鉴权、翻译、音频一体识别翻译、TTS、拍照翻译等端点 |
| 推荐路线 | 在 `vrc-translate` 增加「VRCLS 云端」可选 provider（Stage 1 文本翻译 + 账号/额度 + UI 按 VRCLS 布局重做；Stage 2 音频一体 ASR+翻译；Stage 3 TTS/拍照翻译/增强），保留本地 whisper+DeepSeek 作为回退；实现独立的 `VrclsApiClient` 客户端层，不启动/不打包 `VRCLS.exe` |
| 与现有面板的关系 | 借鉴 VRCLS 的页面布局与机制（顶部状态条、左侧导航、卡片式设置、字幕卡片、账号/额度页、未保存提示、限流横幅），在现有 `vrc-translate/ui` Compose wasmJs 中重构 `App.kt`，不复制 WPF/XAML 代码 |

---

## 1. 调研方式与约束

- VRCLS 已克隆到本机临时目录做源码级阅读（完整浅克隆）。
- VRCLS 根目录**没有 `LICENSE` / `COPYING` 文件**：README 的「许可证」一节写明「本项目基于原 VRCLS 项目的许可证，具体条款待确认」；据补充信息，VRCLS 是朋友维护的付费服务，仓库久未更新，国内项目无 LICENSE 文件较常见。后续按**源码协议转写独立客户端**对接其云端 API 为主，不改动/不打包其代码，因此重点从「许可证是否允许再分发」转为「协议兼容、鉴权与计费/额度约定」。
- 在拿到明确授权前，本方案仍把它当作**只读参考资料**：不复制源码、不打包二进制、不引入其构建脚本；若未来要链接/分发，再登记根 `THIRD-PARTY-NOTICES.md`。
- 本仓红线不变：不读写 VRChat 进程内存、不注入游戏进程、不读取或解密 VRCX 凭据；日志与仓库不出现 token / 真实 API key / 内网地址。

---

## 2. VRCLS 调研

### 2.1 项目是什么

VRChat LinguaSync，C#/.NET 8 + WPF 重制版：

- 麦克风与系统/指定应用 loopback 音频捕获 → Silero VAD → 本地 Sherpa-ONNX 流式 ASR（仅麦克风）或后端 ASR（监听音频）；支持常开/按键/按住说话、双路独立阈值、VAD 校准。
- 多通道语言、最多三路目标语言；翻译支持开发者服务器、OpenAI 兼容接口、Google/Bing/Baidu/Yandex/DeepL/LibreTranslate（后几者经内置 Python `translators` 运行时）。
- 输出：主窗口字幕、VRChat OSC Chatbox、SteamVR 掌心/手背/头部字幕面板、TTS（服务端 Edge/Qwen/MOSS/OmniVoice 与本地 `System.Speech`、声音克隆预设）、拍照翻译。
- 还包含键鼠热键、关键词动作脚本、用户中心（官网授权登录/爱发电/匿名试用）、模型与翻译配置更新中心。
- 代码规模约 6.3 万行（55,328 行 C# + 7,651 行 XAML，120 个 C# 文件；不含 `ref/` 子模块），编排集中在 `MainViewModel`/`SettingsViewModel` 两个大文件。

### 2.2 结构、依赖与解耦程度

- 三个工程，均为 `net8.0-windows`：
  - `01.VRCLS.Core`：模型、接口、事件、配置工具，仅依赖 `System.Text.Json`、`Serilog`。
  - `02.VRCLS.Services`：音频、VAD、识别、翻译、TTS、OSC、SteamVR、拍照、更新等实现。依赖 `NAudio`、`NAudio.WinForms`、`Microsoft.ML.OnnxRuntime 1.23.2`、`org.k2fsa.sherpa.onnx`、`System.Speech 10.0.2`、`VRCOscLib 1.6.0`、`OpusDotNet`、`NetSparkleUpdater`、`Serilog`；直接编译子模块 `ref/openvr/headers/openvr_api.cs`；翻译运行时子模块 `ref/translators`。
  - `03.VRCLS.UI`：WPF + `MaterialDesignThemes 5.3.0` + `CommunityToolkit.Mvvm`，版本号 `0.7.0.1006`。
- `Core/Interfaces` 切分清晰：`IAudioService`、`IVadService`、`IRecognitionService`、`ITranslationService`、`ITtsService`、`IOscService`、`ISteamVRService`、`IPhotoTranslationService`、`ICommandService`、`IHotkeyService`、`IBackendAuthService`、`IModelUpdateService`、`IAppUpdateService`、`ITranslationHotUpdateService`、`IModelPathResolver`。
- 无 WPF 运行证据：
  - `tests/VRCLS.ConsoleTest/Program.cs` 直接用 `AudioCaptureService`、`VadService`、`FastApiRecognitionService`、`AudioPipelineService` 跑完整「采集 → VAD → 识别」链路；
  - `tests/VRCLS.BackendSmoke/Program.cs` 直接构造 `ServerTranslationService`、`ServerTtsService`、`SystemSpeechTtsService`、`OscService` 冒烟登录/识别/翻译/OSC/TTS。
  - Services 里只有 `Input/HotkeyService.cs` 引用 `System.Windows.Forms`（全局热键），其余不依赖 WPF。
- 主要耦合在编排层：`03.VRCLS.UI/ViewModels/MainViewModel.cs` 6089 行，包含 `DispatcherTimer`、`System.Windows.*`、`ObservableCollection`、图片/剪贴板/窗口交互；`SettingsViewModel.cs` 9515 行；`App.xaml.cs` 1906 行负责 DI 装配与启动流程。音频管道构造在 `Services/Audio/AudioPipelineFactory.cs`（VAD/ASR 组合已服务化）。
- 发布：GitHub Releases 只有 tag（如 `v0.6.0-fix3`）**没有附件**，安装包托管在作者外部对象存储；`scripts/` 发布脚本与安装器不在本方案范围。

### 2.3 与当前 vrc-translate / vrc-panel 对照

| 能力 | VRCLS | 当前 vrc-translate |
| --- | --- | --- |
| 音频输入 | 麦克风 + 系统 loopback + Windows 10 2004+ 指定应用/进程 loopback（默认 VRChat）；双路独立触发与热键 | WASAPI 系统回环 + 麦克风非独占；无应用级隔离捕获 |
| VAD | Silero VAD ONNX，双路独立阈值/最短静音/最大片段，带校准窗口 | 能量 VAD 分段 |
| ASR | 本地 Sherpa-ONNX 流式（仅麦克风）+ 后端 FastAPI（中文可选 FireRed/SenseVoice） | whisper.cpp 本地（模型自动下载） |
| 翻译 | 多通道语言、最多 3 路目标语言、OpenAI 兼容 + 开发者服务器 + 多免费引擎（Python 运行时） | AUTODL DeepSeek（OpenAI 兼容），单目标语言 |
| 字幕显示 | 自带 SteamVR 掌心/手背/头部 overlay（OpenVR C# 绑定、SetOverlayRaw 位图） | 通过 vrc-panel 通用 overlay surface 显示，统一由 vrc-panel 管理 OpenVR |
| Chatbox | 直接 OSC 发送、模板混合 OSC 状态 | 经 vrc-panel `sendChatbox` / OSC 路由 |
| TTS | 服务端多音色 + 声音克隆 + 本地系统 TTS，输出设备/语速/打断策略 | 无 |
| 拍照翻译 | 监听 VRChat 照片并翻译（文字/图片结果） | 无 |
| 其他 | 热键、VAD 校准、关键词动作脚本、用户中心/更新中心 | 设置面板、轮盘动态项、surface 事件 |

### 2.4 接入结论：按源码协议在 vrc-translate 内自写客户端

- 用户明确：**不麻烦朋友改代码/做接口**；按 VRCLS 现有源代码里的 API 协议与行为**转写实现**到 `vrc-translate`；如果朋友愿意继续维护，他会自行处理版本变化。
- 因此不打包 VRCLS、不托管 .NET/WPF、不启动 `VRCLS.exe`；实现一个独立的 VRCLS 云端 API 客户端层，并放入 `vrc-translate` 作为可选 provider（用户已确认接入位置选 `vrc-translate`）。
- **API 可用性实测（2026-12-27，未保存任何 token）**：

| 探测 | 结果 |
| --- | --- |
| `GET /v2/auth/me`（无 token） | `401`，`{"detail":"Not authenticated"}`，服务在线 |
| `POST /v2/auth/guest`（无 body） | `200`，返回 `access_token`（约 523 字符）、`refresh_token: ""`、`token_type: "bearer"`、`user{id,user_uuid,username,email,...}` |
| `GET /v2/auth/me`（guest token） | `200`，返回用户资料字段（实测为 testuser 测试账号） |
| `GET /v2/api/account/usage`（guest token） | `200`，`plan_name:"Free"`、`pricing_mode:"free"`、`daily_limit:1000`、`today_remaining_daily:1000`、`limit_rule:"plan_id=free;1000/day;10/minute"` |
| `POST /v2/api/func/webtranslate`（guest token，`你好，世界`，`zh`→`en` + `ja`） | `200`，`{"text":"你好，世界","translatedText":"Hello, World","translatedText2":"ハロー、ワールド","translatedText3":""}` |
| `GET /v2/api/tts/engines`（guest token） | `200`，`audio_transport:{legacy_compat:true,opus_streaming_supported:true,opus_encoding:"length_prefixed_opus"}`；实测 `edge`、`omnivoice` 启用，`qwen`、`moss` 当时 `enabled:false`（可能随服务端配置变动） |

结论：**这套 API 目前仍能工作**，鉴权、额度、翻译、TTS 目录均与源码行为一致。免费/试用账号有每日与每分钟限制，正式使用需考虑付费账号的登录与额度展示。

### 2.5 VRCLS 云端 API 协议速查（按源码转写）

#### 2.5.1 地址与鉴权

- 默认服务根：`https://www.voicelinkvr.top`（旧版兼容根 `https://whisper.boyqiu001.cn:7070`，`UseLegacyBackendApi=false` 时不用）。服务根规范化：去掉末尾 `/v2/api`、`/v2/auth`、`/v1/api`、`/v1/manageapi`、`/v1/ui`、`/api` 等后缀；默认 API base 为 `{root}/v2/api/`，Auth base 为 `{root}/v2/auth/`，Account base 为 `{root}/v2/api/account/`（源码 `01.VRCLS.Core/Helpers/BackendUrlHelper.cs`）。
- 受保护请求统一 `Authorization: Bearer <access_token>`。无自定义客户端版本头；遇到 `401` 先刷新 token 并重放**一次**原请求；仍 401 则视为登录失效。
- 状态码约定：`401` 未登录/过期；`430` 自定义限流或配额耗尽（响应体通常为文本/JSON，可展示）；`426` 或响应头 `X-Client-Upgrade-Required: true` 表示需要升级客户端（TTS，另有 `X-Client-Upgrade-Code`、`X-Client-Upgrade-Display`）；其余 HTTP 错误优先从 JSON 的 `detail`/`message`/`error` 提取可读原因。
- Token 模型：`access_token`、`refresh_token`、`expires_in`（秒）、`token_type: bearer`、`user`；token 有效期按 `expires_in` 计算，提前刷新；`refresh_token` 仅网站授权登录有，匿名试用为空。

| 动作 | 方法与路径 | 请求 | 响应要点 |
| --- | --- | --- | --- |
| 匿名试用 | `POST /v2/auth/guest` | 无 body | 200 返回 `access_token`/`refresh_token`/`token_type`/`user`；有配额和限流 |
| 发起官网授权（设备码流程） | `POST /v2/auth/device/start` | JSON `{client_name:"VRCLS Desktop", scope:"vrcls.client"}` | `device_code`、`user_code`、`verification_uri`、`verification_uri_complete`、`expires_in`、`interval` |
| 轮询设备码 | `POST /v2/auth/device/token` | JSON `{device_code}` | `status`（`pending`/`approved`/`denied`/`expired`/`completed`），`approved` 时带 `access_token`/`refresh_token`/`expires_in`/`user`，可带 `poll_interval` |
| 刷新 token | `POST /v2/auth/refresh` | JSON `{refresh_token}` | 新 `access_token`/`refresh_token`/`expires_in` |
| 当前用户 | `GET /v2/auth/me` | Bearer | `id`、`user_uuid`、`username`、`legacy_username`、`email`、`email_verified`、`is_admin`、`identity_version`、`migration_required` |
| 账户用量/额度 | `GET /v2/api/account/usage` | Bearer | `meta{billing_timezone,billing_day_local_window,date_semantics}`、`plan_name/plan_price/plan_ref/pricing_mode`、`is_active/is_expired/expiration_utc/remaining_seconds`、`daily_limit/remaining_daily/today_remaining_daily`、`addon_resource_balance` 等、`daily_stats[]`（按日明细） |
| 退出 | `POST /v2/auth/logout` | Bearer + 可选 JSON `{refresh_token}` | 清理服务端会话；本地同时退回匿名试用 |

官网授权界面需展示 `verification_uri_complete`（或 `verification_uri` + `user_code`）与剩余时间，并按 `interval`（2~30 秒）轮询；成功后保存 `refresh_token`，用于重启恢复。

#### 2.5.2 文本翻译

- `POST /v2/api/func/webtranslate`，`Content-Type: application/json`：

```json
{
  "text": "你好，世界",
  "sourceLanguage": "zh",
  "targetLanguage": "en",
  "targetLanguage2": "ja",
  "targetLanguage3": "fr"
}
```

- `targetLanguage2/3` 可省略；最多 3 路目标语言；响应：

```json
{
  "text": "你好，世界",
  "translatedText": "Hello, World",
  "translatedText2": "ハロー、ワールド",
  "translatedText3": ""
}
```

- 服务端会按文本长度/请求次数扣减资源；`430` 表示触发每日额度或每分钟限流；`401` 触发刷新重试。
- VRCLS 另有“OpenAI 兼容翻译”分支（`OpenAiTranslationService`：POST `{baseUrl}/chat/completions`，使用 `model`/`messages`，带 `temperature`/`max_tokens` 等），它不经过 VRCLS 后端，面板里可配置 Base URL/模型/Key/预设模板；`vrc-translate` 已有类似的 DeepSeek 链路，可作为独立 provider 保留。

#### 2.5.3 语音识别 + 翻译（音频一体接口）

- 有目标语言时：`POST /v2/api/func/multitranslateToOtherLanguage`；仅识别不翻译时：`POST /v2/api/whisper/multitranscription`；均为 `multipart/form-data`：
  - `file`：`audio/opus`，文件名为 `audio.opus`。内容是**逐帧封装**的 Opus：16 kHz、单声道、20 ms 一帧（320 采样），每帧前加 **4 字节大端无符号长度**，再接该帧 Opus 数据（源码 `02.VRCLS.Services/Audio/OpusCodecService.cs`）。
  - `sourceLanguage`：如 `zh`/`ja`/`en`（客户端把 `auto` 规范为 `zh`）。
  - `engine`：仅中文识别时发送；默认 `firered`，可选 `sensevoice` 等（配置 `MicChineseAsrEngine`/`DesktopChineseAsrEngine`）。
  - `targetLanguage`、`targetLanguage2`（可选）、`targetLanguage3`（可选）。
  - `emojiOutput`：`"true"`/`"false"`（对应配置 `FilterEmoji`，过滤 Emoji 时为 `true`）。
- 响应 JSON 与 `webtranslate` 相同：`{text, translatedText, translatedText2, translatedText3}`。
- 调用时机由客户端 VAD 决定：一段语音结束后发一次请求；本地/远端 `whisper.cpp` 或 Sherpa 仍由我们决定是否保留。

#### 2.5.4 TTS（含声音克隆）

- `GET /v2/api/tts/engines`（Bearer）返回目录与传输协商：

```json
{
  "audio_transport": {
    "legacy_compat": true,
    "opus_streaming_supported": true,
    "opus_encoding": "length_prefixed_opus",
    "upgrade_required_when_legacy_compat_false": true
  },
  "engines": {
    "edge": {"enabled": true, "speech_path": "/v2/api/tts/edge", "supports_clone": false, "supports_opus": true},
    "qwen": {"enabled": false, "service_enabled": true, "speech_enabled": false, "clone_enabled": true,
             "speech_path": "/v2/api/tts/qwen", "clone_path": "/v2/api/clone/qwen", "supports_clone": true},
    "moss": {"enabled": false, "speech_path": "/v2/api/tts/moss", "clone_path": "/v2/api/clone/moss",
             "voices_path": "/v2/api/tts/moss/voices"},
    "omnivoice": {"enabled": true, "speech_path": "/v2/api/tts/omnivoice", "clone_path": "/v2/api/clone/omnivoice",
                  "languages_path": "/v2/api/tts/omnivoice/languages"}
  }
}
```

- 合成：`POST` 目录中的 `speech_path`（回退 `/v2/api/tts/{provider}` 或 `/v2/api/func/tts`），`Content-Type: application/json`：
  - 通用字段：`input`、`voice`、`language`（可选）、`speed`（0.5~2.0）、`volume`（可选）、`response_format`（v2 默认请求 `"opus"`）、`stream`（可选）。
  - Qwen：`chunk_size`、`instruct`、`temperature`（可选）。
  - MOSS：`language`、`stream:true`、`sample_mode`、`do_sample`、`seed`、`voice_clone_max_text_tokens`、`voice_clone_inter_chunk_pause_seconds`、`trim_long_silence`、`max_silence_seconds`、`silence_threshold`。
  - OmniVoice：`language`、`stream:true`、`num_step`、`guidance_scale`、`t_shift`、`denoise`、`preprocess_prompt`、`postprocess_output`、`layer_penalty_factor`、`position_temperature`、`class_temperature`。
- 响应：二进制音频流。若响应头 `X-Audio-Encoding: length_prefixed_opus`（或 `Content-Type` 含 `opus`）按与识别上传相同的逐帧长度前缀 Opus 流处理；字节头可带 `X-Audio-Sample-Rate`（默认 24000）、`X-Audio-Channels`（默认 1）、`X-Audio-Frame-Ms`（默认 20）。否则按普通 `wav/mp3/...` 音频流处理（`response_format` 非 `opus` 或旧版客户端）。
- 声音克隆：`POST clone_path`，`multipart/form-data`：
  - Qwen：`input`、`ref_text`、`language`、`response_format`、`chunk_size`、`append_silence=false`、`volume`、可选 `instruct`、`ref_audio`（Opus 长度前缀封装，`ref_audio_encoding=length_prefixed_opus`、`ref_audio_sample_rate=24000`、`ref_audio_frame_ms=20`，参考音频 3~60 秒）。
  - MOSS：`input`、`language`、`response_format`、`stream=true`、`sample_mode`/`do_sample`/`seed`、`voice_clone_*`、`trim_long_silence`/`max_silence_seconds`/`silence_threshold`、`volume`、`prompt_audio` 原始音频文件。
  - OmniVoice：`input`、`language`、`response_format`、`stream=true`、`speed`、`num_step`/`guidance_scale`/`t_shift`/`denoise`/`preprocess_prompt`/`postprocess_output`/`layer_penalty_factor`/`position_temperature`/`class_temperature`、`volume`、可选 `ref_text`、`ref_audio` 原始音频文件。
- 音色/语言目录：目录里给出的 `voices_path` / `languages_path` 为后续可扩展端点（当前实测目录未展开列表，先以 catalog 和默认音色为主）。

#### 2.5.5 拍照翻译

- `POST /v2/api/func/photoTranslate`，`multipart/form-data`：`file`（图片，保持原始扩展名/MIME）、`sourceLanguage=auto`、`targetLanguage`、`targetLanguage2`（无则 `none`）、`targetLanguage3`（无则 `none`）、`mode`/`displayMode`/`resultMode`（同值：`text` 或 `image`）、`engine`（`text` 用 `gemma`，`image` 用 `paddleocr`）。
- 响应 JSON 字段名有兼容回退，核心取：`text`/`originalText`、`translatedText`、`translatedText2`、`translatedText3`、`detectedSourceLanguage`，以及图片结果字段（`translatedImagePath`/`translatedImageUrl`/`translatedImageBase64`/`image` 等）；图片结果可能是 Base64、URL 或相对路径，需要下载/保存到本地后再显示。

#### 2.5.6 静态更新内容（可选后续）

- 模型清单：`GET {UpdateServerUrl}manifests/models/list.json`（默认 `UpdateServerUrl=https://cloudflarestorage.boyqiu001.top/`），响应 `{models:[{name,type,version,downloadUrl,fileSize,checksum,installPath,archiveRoot,required}]}`，类型有 `vad` / `sherpa` / `sensevoice` 等。
- 翻译配置热更新：`GET {UpdateServerUrl}manifests/translations/profile.json`，响应 `{hasUpdate,version,downloadUrl,checksum,profile{translationServer,translateService,sourceLanguage,targetTranslationLanguage*,openai_config,openaiPresetTemplates,...},translators{version,downloadUrl,checksum}}`。`vrc-translate` 本地已有 whisper 模型下载与配置面板，这一块不急于接。

### 2.6 放进 vrc-translate 的实施方案

**总体结构**：保留现有本地链路作为离线/回退 provider，新增「VRCLS 云端」provider；设置里按通道选择引擎，不在两套管线同时写聊天框。

1. **数据模型（`vrc-translate/core/.../model/`）**
   - `TranslationSettings` 增加：
     - `engineMode` / `translationProvider`：`local`（现有 whisper+DeepSeek）/ `vrcls`（VRCLS 云端）；
     - `vrcls` 配置：`baseUrl`（默认 `https://www.voicelinkvr.top`）、`authMode`（`guest` / `website`）、token 持久化字段、`sourceLanguage`、`targetLanguages: List<String>`（最多 3 个，沿用 `targetLanguage2/3` 思路）、`asrEngine`（中文 `firered`/`sensevoice`）、`filterEmoji`；
     - 通用：`systemEnabled/micEnabled` 之外的触发模式（常开/切换/按住说话）、热键、VAD 参数（阈值/最短静音/最长片段）、`chatboxTemplate`（默认 `{translatedText}\n{translatedText2}\n{translatedText3}\n{text}`）、`tts` 配置（provider/voice/speed/volume/输出设备/开关）、`photoTranslation` 开关与照片目录；
   - `EngineStatus`：`authState`（未登录/匿名/已登录/过期/错误）、`account`（plan/额度/到期/今日剩余）、`provider`、`networkBusy`、`rateLimitedUntil`；`HistoryItem` 扩展 `translated2`、`translated3`、`channel`（mic/desktop/manual/photo）、`statusTag`（新段/已用/限流等）。
2. **API 客户端（优先级最高）**
   - 新增 `VrclsApiClient`（建议放在 `native/src/ovrt_net.cpp` 复用现有 WinHTTP + `proxy` 配置，或新增独立网络模块，K/N 通过 C ABI 调用）：
     - `authGuest()`、`startDeviceLogin()`、`pollDeviceToken()`、`refreshToken()`、`fetchMe()`、`fetchUsage()`、`logout()`；
     - `translateText(text, source, targets)`；
     - `recognizeTranslate(audioPcm16kMono, source, targets, engine, emojiOutput)`（内部做 Opus 20ms 帧编码 + 4 字节大端长度封装）；
     - `getTtsEngines()`、`ttsSynthesize(...)`（流式/非流式）、`cloneVoice(...)`；
     - `photoTranslate(file, targets, mode)`。
   - 错误统一映射：`401` 自动刷新一次；`430` → 展示「今日额度/频率已达限制」并带重试冷却；`426`/升级头 → 提示服务端要求升级客户端；网络异常保留离线回退。
   - Token 存储：放 Keel 插件配置；日志只打状态不打 token；面板里提供「退出登录/切匿名」；默认匿名试用，登录后显示账号套餐与额度。凭据不写入仓库与默认配置值。
3. **管线接入（渐进）**
   - **阶段 1（文本翻译）**：保持本机采集 + VAD + whisper.cpp 转写；转写文本改走 `webtranslate`（支持 3 目标语言）；或保留 DeepSeek 作为 `local` provider。聊天框模板同时支持多路译文与原文；surface 显示多路译文。风险最低、当天可验证。
   - **阶段 2（音频一体 ASR+翻译）**：VAD 切分后的 PCM 直接走 `multitranslateToOtherLanguage`（16k mono Opus 封装；无目标语言走 `multitranscription`），省掉本地 whisper/DeepSeek 网络往返，行为最接近 VRCLS。需在 native 层引入 libopus（编码 + 后续解码 TTS），或先只做阶段 1。
   - **阶段 3（TTS）**：读取 `tts/engines` 选择可用 provider（优先 `edge`、`omnivoice` 实测可用；`qwen/moss` 视服务端开关），请求 `response_format=opus` 并解码 `length_prefixed_opus` 流，经 WASAPI 输出；先支持语速/音量/输出设备/打断策略，声音克隆预设后置。
   - **阶段 4（拍照翻译/增强）**：监听 VRChat 照片目录（可配置）→ `photoTranslate`；保存/显示文字与图片结果到 surface；VAD 校准（置信度条/阈值调整）、Silero VAD、指定应用 loopback、手动输入框、关键词动作按收益排期。
4. **字幕与轮盘/聊天框**
   - surface 的行数据用多行/多列展示 `original + translation1/2/3`；聊天框沿用 vrc-panel `sendChatbox`，模板与节流与 VRCLS 一致（`SendChatboxThrottled` 思路）；
   - 轮盘注册 `vrc-translate.toggle`（已有）外可加 `vrc-translate.provider`（多点击切换本地/云端）、`vrc-translate.tts`、`vrc-translate.photo`，状态用 `updateWheelMenu` + `showToast` 同步。
5. **并发/成本控制**
   - 本地/云端 provider 二选一，避免双份请求；云端请求去重（同段文本不重复翻译）；限流 430 后指数退避；token 过期提前刷新；guest 与登录态切换时重置连接状态。

### 2.7 借鉴 VRCLS 的 UI 与机制（Compose wasmJs 重构方向）

VRCLS 的 WPF 界面比 `vrc-translate` 现有单页表单明显更完整，建议借鉴**布局与机制**而非直接抄 XAML/资源。参考源码：`03.VRCLS.UI/Views/MainWindow.xaml`、`SettingsView.xaml`、`SettingsTabs/*.xaml`、`ViewModels/MainViewModel.cs`、`SettingsViewModel.cs`。

**主导航与首页（`MainWindow.xaml`）**：

- 顶部状态条：连接状态圆点（绿/黄/红，带提示）、麦克风/监听音频快捷开关图标、语言下拉菜单、设置齿轮入口；右侧显示版本与退出/收起按钮。
- 实时字幕列表：每条卡片左侧来源色条（麦克风/监听/拍照/手动）、状态标签、最多 3 路译文 + 原文（按开关过滤显示）、点击整行复制字段、自动滚动到最新；空态/首次使用引导 overlay（高亮锚点分步说明麦克风、监听、语言、设置、字幕区、手动输入）。
- 底部手动输入框：粘贴/清空按钮 + 发送翻译按钮 + 回车提交。
- 限流/额度提示条：`430` / 登录失败 / 客户端升级提示以可关闭横幅显示，不打断主流程。
- 窗口属性：无边框、可置顶（Overlay pinned）、透明度/背景透明度可调、多语言资源切换。

**设置页（`SettingsView.xaml` + `SettingsTabs/`）**：

- 左侧 Material Navigation Rail 页签（图标 + 文本，延迟加载内容）：用户中心 / 语音识别 / 翻译 / TTS / VR 集成 / 语音控制 / 外观 / 更新；主内容区统一 `Padding + MaxWidth`，每页大标题 + 一句说明。
- 卡片式分节：每张卡片有标题、描述、控件（下拉、开关、文本框、按钮），并在行内给提示；例如识别页拆成「麦克风识别」「监听音频识别」两张卡，分别配置设备、自动启动、触发模式（常开/切换/按住说话）、热键/按住键、VAD 阈值/静音时长/最长片段。
- 翻译页：全局翻译引擎（麦克风/监听各自选择）+ 使用区域；语言通道按源语言到最多 3 个目标语言配置；OpenAI 兼容参数（Base URL、Key、模型、temperature、max tokens、system prompt、额外 body、预设模板）直接展开；顶部有「有未保存修改」提示条。
- TTS 页：服务商/音色/语言、试听、语速/音量/输出设备/打断策略、声音克隆预设管理入口。
- VR 集成页：字幕锚点（掌心/手背/头部/手）、大小/字体缩放/非文字透明度/位置旋转偏移/光标轴反转等（我们对应 surface 的 offset/scale/opacity/显示过滤）。
- 账号/用户中心：官网授权登录（设备码/二维码链接）、匿名试用切换、账户状态/套餐/到期/剩余额度/每日明细；若不想复刻付费运营，可只保留「登录、额度、退出」。
- 外观/更新：窗口透明度、语言、日志查看、版本/更新入口。
- 状态机制：面板保存前标记 dirty，保存后立即推给引擎并 toast；不支持的选项禁用并显示原因（例如应用音频捕获需 Win10 2004+）；输入校验 + 测试按钮（测试连接/试听/校准）。

**落到 `vrc-translate/ui/.../App.kt` 的改法（建议）**：

1. 从单页左右两栏改为「顶部状态条 + 左侧导航 + 右侧页面」的 Web 风格布局；页面拆分为 `HomePage` / `RecognitionPage` / `TranslationPage` / `AccountPage` / `TtsPage` / `VrPage` 独立 Composable，共享 `SettingsDraft` 状态与 dirty 标记。
2. 首页复用现有 `HistoryPanel` 但改为 VRCLS 风格卡片（来源色条、状态 tag、多译文、复制），增加手动输入框与连接/额度横幅。
3. 设置页沿用当前 Material3 主题，按上述卡片分节重排；敏感字段 `PasswordVisualTransformation`；新增「未保存」提示与「保存/还原」按钮，不再依赖 250ms 自动保存（或保留自动保存但显示已保存时间）。
4. 先做 Stage 1 所需页面（账号/翻译 provider/首页多译文），TTS/拍照/VR 参数在后续阶段逐页补齐。

### 2.8 风险与验证

- **协议漂移**：这是转写私有 API，朋友更新后端可能导致字段/路径/鉴权变化；用集中式 `VrclsApiClient` + 可配置 base URL + 降级提示；每次服务端升级后只需改客户端层。`tts/engines` 的 `legacy_compat`/`X-Client-Upgrade-*`/`426` 要做兼容处理。
- **费用与隐私**：云端 ASR/翻译/TTS/拍照会消耗付费额度，音频/文本/图片发送到第三方；设置中必须有明确开关与额度提示，不能静默扣费；日志不记录 token、不记录长文本内容。
- **凭据安全**：token 仅存插件配置，默认配置不得含真实 API key/token；日志只输出状态；面板不显示/不导出明文 token。
- **并发与重复**：本地/云端 provider 互斥；聊天框节流；`430` 后冷却，避免重试风暴。
- **验证计划**：
  1. 协议客户端单元/冒烟：guest→翻译→usage→refresh/401 流程（可用测试账号；不把真实 token 写入日志/仓库）。
  2. `keelRun` 冒烟：启用云端 provider 翻译一条文本，检查 surface/history/chatbox（经 vrc-panel `sendChatbox`）与 430 提示；停用云端后回退本地 whisper+DeepSeek。
  3. 真机（SteamVR）：多语言字幕 surface 显示、轮盘切换 provider、TTS 输出设备播放（阶段 3）。
  4. UI：WebView2 页面 RPC 验证导航/保存/账号登录链接打开，窄屏/宽屏布局不溢出。

### 2.9 任务清单（建议顺序）

1. **[vrc-translate] Stage 1 落地（VRCLS 文本协议客户端）**：新增 `VrclsApiClient`（guest/设备码/refresh/me/usage + `webtranslate`）+ 设置里的 provider/账号/三目标语言/模板字段 + `App.kt` 导航与首页/翻译/账号页面；先打通 guest→`webtranslate`→surface/chatbox，保留本地链路回退。
2. **[vrc-translate] Stage 2（音频一体 ASR+翻译）**：native 加 libopus 编码接 `multitranslateToOtherLanguage`/`multitranscription`；按需 VAD 参数/校准页与双路触发。
3. **[vrc-translate] Stage 3（TTS）**：TTS catalog/Opus 解码播放、输出设备/语速/音量/打断策略；之后声音克隆预设。
4. **[vrc-translate] Stage 4（拍照翻译/增强）**：照片目录监听 + `photoTranslate`；之后 Silero VAD、应用级 loopback、手动输入框、关键词动作等按收益排期。
5. **[参考归档] 在 `vrc-panel/doc/项目记忆.md` 记录**：VRCLS 协议速查入口、鉴权/限流/额度约定与阶段决策。

### 2.10 待评审/待确认

1. 首版登录模式：是否同时支持匿名试用 + 官网设备码登录/退出（推荐默认匿名试用、账号页提供设备码授权与额度显示），还是仅匿名试用？
2. Stage 1 的 UI 重构范围：只重做首页/翻译页/账号页，还是同时按 VRCLS 风格把全部设置页（语音识别/TTS/VR 集成/外观/更新）一次重排？建议先做 Stage 1 必需的首页、翻译、账号三页。
3. 音频一体 ASR+翻译（Stage 2）是否需要在 Stage 1 同时引入 libopus，还是先用「本地 whisper 文本 → `webtranslate`」上线？
4. TTS 默认服务商：优先 `edge` / `omnivoice`（实测启用），还是等 `qwen`/`moss` 服务端开关稳定后再支持声音克隆？
5. 额度/付费提示与隐私告知文案：是否需要在首次启用 VRCLS provider 时展示云端上传（音频/文本/图片）与额度扣费确认？
6. 自定义服务根 `baseUrl` 是否开放给用户配置（便于服务端迁移/自建兼容后端），默认填 `https://www.voicelinkvr.top`？
