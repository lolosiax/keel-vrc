# EasyVROverlayUIEngine 与 VRCLS 调研及兼容方案

> 状态：调研与方案稿（待评审，尚未实施）
> 日期：2026-12-27
> 调研对象：
> - https://github.com/lizhirui/EasyVROverlayUIEngine （`master` @ `8fb3debfadfe3168dd8b92246312b5dc81659cfc`，2026-11-29）
> - https://github.com/VoiceLinkVR/VRCLS （`main` @ `5b489c4504a9a9b14460a609a9799df8e6eda1c0`，2026-06-25）
> 关联：`vrc-panel`（OpenVR 悬浮 UI / RmlUi / WebView 镜像 / 轮盘 / 通用 surface）、`vrc-translate`（实时翻译）、`vrc-vrcft`（薄 C# 无头宿主先例）

## 0. 结论摘要

| 问题 | 结论 |
| --- | --- |
| EasyVROverlayUIEngine 有没有可参考的 | 有，且多处直接命中 `vrc-panel` 当前痛点。价值最高的是**按手限制的 SteamVR Action Set 优先级**（`ulRestrictedToDevice` + `nPriority = k_nActionSetOverlayGlobalPriorityMax`），可参考解决「左 X 轮盘与 VRChat 按键冲突、需要用户手动解绑」；其次是 Overlay 纹理 Mipmap 链、命中圆点/激光束/曲面与参考物体系、当前窗口与输入路由状态机、IME/layout 独立 Provider 设计 |
| 能否在 ABI 上强行兼容/吸收 | **不吸收其 C++ 源码、不写 C++ 窗口系统**。其 SDK 是 MSVC C++20 且无 C ABI，本身就不适合 K/N；整体移植十万行 C++ 控件库/Engine 会让维护、编译、调试、日志堆栈全部失控。改为参考其能力与行为规格，在 Kotlin 侧建 `vrc-ui` 声明式 UI 框架（Compose/JVM/JavaFX 风格抽象），C++ 只留渲染/OpenVR/输入/捕获等极薄适配层；EasyVRUI 的按手优先级、Mipmap、激光/命中、参考物、IME 状态机等按概念在 Kotlin 重写 |
| VRCLS 能不能封装 | **不封包，按源码协议在 `vrc-translate` 内转写云端 API 客户端**。VRCLS 是朋友的付费服务，不麻烦对方改代码/出 SDK；仓库无 LICENSE 也不应复制/分发其源码或程序。2026-12-27 实测其云端 API 仍可用（guest 匿名试用、`/v2/api/func/webtranslate`、`/v2/api/account/usage`、`/v2/api/tts/engines` 均返回 200），协议与源码一致，可直接转写鉴权、翻译、音频一体识别翻译、TTS、拍照翻译等端点 |
| 推荐路线 | EasyVROverlayUIEngine：**Kotlin-first 自建 `vrc-ui` 窗口系统 + 极薄 C++ 适配层**——`vrc-ui` 用 Kotlin 实现 Compose 风格窗口/控件/布局/事件/焦点/IME/动画/窗口管理与锚点；`vrcp_engine` 仅扩展 DisplayList(D2D/DirectWrite) 渲染、文本测量、OpenVR Overlay 与输入事件转发；按概念补齐 EasyVRUI 已证明的机制与桌面/文件/屏幕/键盘能力；现有第三方依赖先按 keel 规范迁出仓库改为构建期清单拉取，`vrc-ui` 替代 RmlUi 后从清单移除 RmlUi/FreeType。VRCLS：在 `vrc-translate` 增加「VRCLS 云端」可选 provider（Stage 1 文本翻译 + 账号/额度 + UI 按 VRCLS 布局重做；Stage 2 音频一体 ASR+翻译；Stage 3 TTS/拍照翻译），保留本地 whisper+DeepSeek 作为回退 |

---

## 1. 调研方式与约束

- 两仓库已克隆到本机临时目录做源码级阅读（`VRCLS` 完整浅克隆；`EasyVROverlayUIEngine` 因带 Rime 词典等大体积第三方依赖，使用 blobless + sparse 只检出 `docs/`、`engine/src/`、`engine/actions/`、`sdk/`）。
- 两仓库根目录都**没有 `LICENSE` / `COPYING` 文件**：
  - EasyVROverlayUIEngine：根目录仅 `.gitignore`、`app/`、`build.bat`、`docs/`、`engine/`、`install.bat`、`readme.md`、`sdk/`。
  - VRCLS：README 的「许可证」一节写明「本项目基于原 VRCLS 项目的许可证，具体条款待确认」；据补充信息，VRCLS 是朋友维护的付费服务，仓库久未更新，国内项目无 LICENSE 文件较常见。后续按**源码协议转写独立客户端**对接其云端 API 为主，不改动/不打包其代码，因此重点从「许可证是否允许再分发」转为「协议兼容、鉴权与计费/额度约定」。
- 在拿到明确授权前，本方案仍把两者当作**只读参考资料**：不复制源码、不打包二进制、不引入其构建脚本；若未来要链接/分发，再登记根 `THIRD-PARTY-NOTICES.md`。
- 本仓红线不变：不读写 VRChat 进程内存、不注入游戏进程、不读取或解密 VRCX 凭据。

---

## 2. EasyVROverlayUIEngine 调研

### 2.1 项目是什么

一套面向 SteamVR 的「独立进程公共 VR 界面引擎」：

- **Engine 进程**（`easyvrui_engine.exe`，可由 Windows 服务 `easyvrui_service.exe` 托管）负责 OpenVR 运行时连接、悬浮表面创建、空间定位、激光命中、焦点/当前窗口、键盘与 IME 路由、D3D11 绘图。
- **SDK**（`sdk/engine_interface`，C++20 静态库/DLL；另有 Python 绑定）在应用进程内维护窗口、控件树、布局、命中测试、事件分发与局部绘图指令缓冲。
- 多个应用共用一个 Engine 进程；应用与 Engine 之间通过本机命名管道发现 + TCP/TLS（固定 SPKI 指纹）+ HMAC 挑战鉴权，消息为「8 字节小端长度头 + UTF-8 JSON」。
- 自带 Desktop、屏幕查看器 `EasyVRScreen`、文件管理器、任务管理器、窗体设计器、标准 104 键虚拟键盘、拼音/英文/日文 IME（拼音与日文基于 Rime）。

### 2.2 关键实现（源码级）

| 主题 | 实现位置 | 要点 |
| --- | --- | --- |
| 按手动作优先级 | `engine/src/driver/steamvr/steamvr_input.cpp:31-41` | `UpdateActionState` 提交 1 个姿态集 + 左右手各 1 个交互集：`VRActiveActionSet_t{action_set, left/right source, ..., priority}`，该手处于有效命中/捕获时 `nPriority = vr::k_nActionSetOverlayGlobalPriorityMax`，否则为 0；姿态集保持普通优先级、不限制设备。`engine/src/core/engine_host.cpp:586` 每帧调用 `overlay_manager::update_input_priority()` |
| 交互动作集 | `engine/actions/actions.json` | 统一动作 `/actions/easyvrui/in/{trigger,grip,joystick,joystick_pressed,primary,secondary,...}`，覆盖 oculus_touch/quest/pico/vive/knuckles/cosmos/holographic/hpmotion 等 12 类控制器；按钮语义：`primary`=左 X / 右 A，`secondary`=左 Y / 右 B |
| 激光束与命中圆点 | `engine/src/driver/steamvr/overlay_manager.cpp:111-248, 1270-1332` | 每只手独立激光束 Overlay 与命中圆点 Overlay；圆点为程序生成径向贴图；交点沿曲面切平面放置，宽度按头显距离限幅；边缘外扩仅作光束预提示；有独立排序号 `LASER_SORT_ORDER`、`WINDOW_SORT_ORDER` |
| 表面创建与恢复 | `overlay_manager.cpp:297-347, 1400+` | `CreateOverlay`/`SetOverlayFlag(IsPremultiplied)`/`SetOverlayInputMethod`/`SetOverlayTextureBounds`/`SetOverlaySortOrder`/`SetOverlayWidthInMeters`/`SetOverlayCurvature`/`SetOverlayTexelAspect`/`SetOverlayTransformAbsolute`；失败有重试与延迟队列，GPU 设备换代时批量失效重建 |
| 渲染质量与增量重绘 | `engine/src/driver/graphics/graphics_renderer.cpp:679-697, 1181-1189, 1670-1725` | Direct2D 离屏绘制，缩放使用 `D2D1_INTERPOLATION_MODE_HIGH_QUALITY_CUBIC`；纹理带 Mip 链（`TEXTURE_MIP_LEVEL_COUNT`）并在每次提交时 `GenerateMips`；只在窗口 revision/表面变化/激光光标变化时重绘，否则复用上次纹理 |
| 窗口与参考物 | `docs/engine.md`、`docs/api/cpp.md`、`reference_object.h` | 参考物 `world/body/head/left/right`；位置单位米、XYZ 欧拉角（度，Rz×Ry×Rx）；`physical_scale=1` 时每逻辑像素 1mm；默认 `center` 启动定位（优先与来源窗口平行居中、沿法线前移），`none` 保留指定初始位姿 |
| 输入与焦点路由 | `engine/src/core/input_router.cpp` | Engine 维护全局「当前窗口」；激光按下选中窗口，先排空旧输入路径再切焦；任务队列区分 system/control/input/recovery，IME 未就绪时 `input` 任务让行；指针捕获期间坐标可越界并继续投递；同一手动作按命中/捕获窗口路由事件 |
| 文本输入 / IME | `engine/src/core/input_provider_manager.cpp`、`docs/engine.md:723-910` | 虚拟键盘 layout 与 IME 都是**独立应用进程**，以 `role=layout|ime` 注册到 Engine，创建 `auxiliary=true` 辅助表面；输入条显示语言/IME 名/切换按钮；每种语言记住上次 IME；实体键盘模式拦截实体键先送 IME，IME 提交最终文本；`show_input_ui(window, rect, enable_virtual_keyboard, enable_ime)` 按窗口输入区矩形自动贴附排列 |
| 进程与 IPC | `engine/src/driver/ipc/*`、`engine/src/driver/process/*`、`engine/src/driver/graphics/screen_capture.cpp` | 命名管道 `\\.\pipe\EasyVROverlayUIEngine.Bootstrap` 下发端口/凭据/公钥指纹；TCP+TLS（ECC P-256 自签、SPKI SHA-256 钉扎）+ HMAC-SHA256 挑战应答；服务托管时抓屏与键鼠注入走 Session 0 Helper，共享纹理用 `D3D11_RESOURCE_MISC_SHARED_NTHANDLE` + keyed mutex |
| SDK 协议 | `docs/engine.md:331-544` | `present` 提交窗口增量元数据 + 按节点缓存的绘图命令数组（fill/draw text/image/line/ellipse/path/rounded rect、push/pop clip 等）；后续只提交变化节点或只更新属性/位姿 |

### 2.3 与 vrc-panel 对照

| 能力 | EasyVROverlayUIEngine | 当前 vrc-panel |
| --- | --- | --- |
| 进程模型 | 独立 Engine 进程 + 多应用会话，Windows 服务托管 | Keel 单宿主进程内 `vrcp_engine.dll`；轮盘/表面与插件同进程 |
| 主 UI | 自研控件树 + 命令列表 + Direct2D 离屏渲染 | 默认镜像同进程 `keel-webview` 实时画面；回退 RmlUi(DX11 离屏)；插件面板 Compose wasmJs |
| 渲染细节 | 高质量三次插值缩放 + Mip 链 + `GenerateMips`；仅变化时重绘 | RmlUi DX11 离屏，按模型变化重绘；未建纹理 Mip 链 |
| 手柄冲突 | 按手限制 action set，命中/捕获时把该手优先级提到 Overlay 全局最大 | `vrcp_openvr.cpp:1846-1850` 用单个无限制 action set、优先级 0；因此要求用户先在 VRChat 解绑左 X |
| 指针交互 | 双手激光束 + 命中圆点 + 指针捕获 + 摇杆滚动 + 侧握六自由度移动/旋转 + 控制环 | Dashboard 镜像页接收鼠标事件；轮盘用左手柄位移/朝向；无激光束/命中圆点/世界内移动 |
| 文本输入 | 独立虚拟键盘 layout 与拼音/英文/日文 IME 进程 | 依赖桌面 WebView/系统输入法；VR 内无独立键盘与 IME |
| 屏幕/桌面 | 内置 Desktop Duplication 屏幕查看器（服务抓屏，可弯曲缩放） | 无（只有 WebView 页面镜像） |
| 多应用隔离/远程 | TLS 远程接入、鉴权、会话与应用管理、任务管理器 | Keel 自身插件体系与 `@PublicApi`，无远程 UI 协议 |

### 2.4 参考内容与实施优先级

按「短期快改 → Kotlin 体系补齐」排列：

**P0：按手 action 优先级，消除「必须解绑 VRChat 左 X」的约束**

- 参考 `steamvr_input.cpp:31-41`。把我们的 `UpdateActionState` 从「单个无限制 action set」改为：
  - 姿态/普通动作集保持无限制、优先级 0；
  - 交互动作集按 `ulRestrictedToDevice = left_source`（`GetInputSourceHandle("/user/hand/left")`）提交，手上正在使用轮盘/指向表面时把 `nPriority` 设为 `vr::k_nActionSetOverlayGlobalPriorityMax`，否则 0；
  - 读取动作时传对应 `ulRestrictedToDevice` 的 source handle。
- 注意与 EasyVRUI 的差异：它是在「已悬停/捕获窗口」之后才提优先级，因为其交互由扳机/侧握发起、悬停来自激光；我们的轮盘由左 X 自身发起，按下前不存在「悬停」。因此优先做真机验证两种策略：
  1. 轮盘开启/启用期间左手交互集常驻最高优先级，由轮盘自己接管静音动作（VRChat 不再收到 X）；
  2. 仅在轮盘已展开（X 按住后）提高优先级，用于阻止松开/后续按键漏给 VRChat。
- 风险：SteamVR 行动作路由对优先级生效时机需要真机确认；若常驻最高优先级会吞掉 VRChat 其它左 X 用途，需要提供设置开关或按需绑定。
- 验证点：SteamVR 真机开启 VRChat 时按/松左 X 只触发轮盘，VRChat 不切静音；同时检查 `openvr.log` 与触觉是否正常。

**P1：Overlay 纹理质量**

- 为轮盘、通用 surface、WebView 镜像纹理建立 Mip 链（`D3D11_RESOURCE_MISC_GENERATE_MIPS` 或手动 `GenerateMips`），减少 VR 内缩小显示时的闪烁/锯齿；需要对比显卡/SteamVR 采样设置，避免错误 `SetOverlayTexture` 后的 mip 首次未生成。
- 参考 `graphics_renderer.cpp:679-697, 1707-1708` 的「绘制到内部纹理 → 拷到提交纹理 → GenerateMips → 提交 Overlay」流程；RmlUi 后端若不可直接出 mip，可在提交前对 D3D11 纹理做一次 `CopySubresourceRegion` + `GenerateMips`。

**P1：世界内交互与表面定位**

- 若后续要支持非 HMD 锁定面板（如掌心/世界锚定字幕、翻译 surface 自由摆放），参考其参考物模型（`world/body/head/left/right`）、`center` 自动定位、`physical_scale` 与曲面参数（`SetOverlayCurvature`/`SetOverlayTexelAspect`）。
- 激光束 + 命中圆点 + 指针捕获可直接用于以后在 VR 内操作通用 surface/WebView 页；当前 Dashboard 镜像已有鼠标转发，可先不做。
- `input_router` 的「全局当前窗口」「切窗前排空旧输入路径」「输入区与 IME 就绪前让行」状态机，可参考整理我们轮盘/表面/Dashboard 的事件优先级与互斥关系。

**P1：Overlay 创建/恢复健壮性**

- 参考 `overlay_manager.cpp` 的失败重试、延迟队列、GPU 设备换代时批量失效重建纹理、排序号分离（窗口/激光/后板）。如 `vrcp_openvr.cpp` 目前已有重新初始化逻辑，可对照补齐「纹理提交失败后延迟重试」「SteamVR 重启后恢复表面」的边界。

**P2：IME/虚拟键盘与屏幕查看**

- 虚拟键盘 layout/候选/组合态、IME 会话状态机、焦点与输入路由都要建在我们的 Kotlin UI 系统里；Native 只做按键/触控转发、可选的系统 IME/TSF 适配与屏幕捕获（DXGI Desktop Duplication 共享纹理）等底层适配。

**战略结论更新（按用户维护性要求修正）**：

- **不整体吸收/移植 EasyVRUI 的 C++ 源码，也不在 C++ 里继续堆窗口系统**。C/C++ 在本仓只承担底层适配（OpenVR、D3D11/D2D 渲染、DirectWrite 字体、键鼠/音频/捕获等边界）；窗口、控件、布局、事件、焦点、滚动、IME 组合、动画、窗口管理与应用逻辑全部用 Kotlin 实现。
- 参考对象调整为：**Kotlin 自建 Compose/JVM/JavaFX 风格 UI 抽象层**，EasyVRUI 作为行为规格与机制参考（按手 action 优先级、激光命中/指针捕获、参考物与自动定位、Overlay Mipmap、当前窗口与输入路由状态机、虚拟键盘/IME Provider、Desktop/FileManager/Screen 的交互体验）。可以对照其源码理解语义，但不把其 C++ 控件库/Engine 纳入构建。
- **现状纠正（仓库规范）**：`keel/AGENTS.md` 与 `keel/doc/thirdparty-licensing.md` 明确要求**仓库不 vendor 上游源码**：仓库只保存 manifest、`.def`、wrapper、patch、许可文本；构建时按固定 URL + SHA-256 下载到 gitignore 缓存，再编译/解压；`vrc-panel/AGENTS.md` 和本仓根 `AGENTS.md` 第 4 节也已约定第三方不入库。当前本仓**遗留违规**把 RmlUi/FreeType/nlohmann/whisper 二进制/OpenVR 头文件直接提交进了 Git，应优先整改（清单与方案见 2.5.4）。Gitee 的 C++ 55.4% 正是这些被入库的第三方文件撑起来的，本仓第一方 C++ 约 8k 行；整改出库后语言占比自然恢复。等 `vrc-ui` 替代 RmlUi 后，只需从第三方清单里移除 RmlUi/FreeType 依赖（不再下载），而不是在仓库里删 68 万行。
- `P0/P1` 的 OpenVR 按手优先级与 Mipmap 是 native 适配层内的短期小改，可立即做。

### 2.5 实现选型：Kotlin-first UI 框架 + 极薄 C++ 适配层

**目标**：以 Kotlin 为唯一业务/UI 逻辑语言，做出类似 Compose 的声明式窗口与控件抽象；可在 JVM/wasm 上跑 Mock 测试，K/N 插件与 VR 原生通过薄桥接；日志/异常/堆栈全部走 Keel 的 Kotlin 侧体系。

#### 2.5.1 分层

```text
插件层（Kotlin/Native，复用 vrc-ui DSL）
  vrc-panel / vrc-translate / vrc-vrcft / 未来窗口型插件
        │  Kotlin 调用（@PublicApi / 共享模块）
vrc-ui Kotlin 框架（commonMain，纯 Kotlin，可在 JVM 单测）
  Runtime: UiApp / UiWindow / UiNode / Modifier / State / recomposition
  Layout: Column/Row/Box/Stack/Grid/Constraints/measure/place
  Widgets: Text/Button/TextField/Checkbox/Switch/Slider/ComboBox/Scroll/
           LazyColumn/Grid/Tabs/Menu/Dialog/Toast/Progress/Image/ScreenView
  Input: pointer/scroll/drag/gesture/focus/Tab/键盘/文本编辑与选区/IME 组合态
  Window: WindowManager、World/Head/Body/Left/Right 锚点、6DOF 移动旋转、
          z-order/模态/可见性/过渡动画、物理缩放与曲面参数
  Theme/Animation/FrameClock/Logger
        │  DisplayList（扁平绘制指令）+ 输入事件（C ABI / 序列化）
vrc-panel/native（C++，仅底层适配，保持小体量）
  OpenVR: 初始化/Overlay 创建与提交/位姿/可见性/输入事件/触觉/action 优先级
  Renderer: D3D11 + Direct2D + DirectWrite 执行 DisplayList、文本测量、Mipmap
  InputAdapter: 键鼠/手柄/Overlay 鼠标事件、可选 TSF/IME、屏幕捕获适配
```

- **`vrc-ui` 共享 Kotlin 模块（建议新建，登记到根 AGENTS）**：`commonMain` 纯 Kotlin（不依赖 Compose 运行时，因为 Compose 运行时在 K/N mingwX64 并不可靠；自建轻量 Compose 风格 DSL/保留树/状态失效重绘）。`nativeMain` 只负责把 DisplayList/事件与 Keel 宿主连接；`jvmTest` 用 `MockUiBackend` 记录绘制指令、注入指针/键盘事件做布局与交互单测。
- **显示列表而不是 C++ 控件树**：Kotlin 完成测量、布局、命中、焦点、滚动、文本编辑、IME 组合、动画插值，最终生成一帧 `DisplayList`（圆角矩形/边框/文本 run/图片/裁剪/线条/路径等）交给 native；native 不保存任何控件状态，只负责把指令画进 D3D11 纹理并提交 Overlay。可等价参考 EasyVRUI `present` 的“增量/命令列表”思想，但命令由 Kotlin 产生、Native 只执行。
- **文本与输入**：文本测量/字体回退/绘制通过少量 C ABI（`measureText` / `drawText`）调用 DirectWrite/Direct2D；文本编辑、选区、光标、剪贴板、Tab 焦点、虚拟键盘布局与候选/组合状态在 Kotlin。系统 IME 如需 TSF/Rime，只作为可替换的底层适配器（给 Kotlin 返回预编辑/候选事件），不在 C++ 实现 UI。屏幕查看器的 DXGI 桌面捕获作为一个小的 C++ 适配器提供共享纹理，窗口与工具栏仍由 Kotlin UI 画。
- **接入方式**：`vrc-panel` 继续持有 `vrcp_engine.dll` 与 OpenVR；在 `vrcp_engine.h` 新增/扩展窗口型 C ABI（例如 `vrcp_ui_window_create/update/submit_display_list/...`、`vrcp_ui_event_callback`、`vrcp_surface_set_display_list`）；`vrc-ui` 作为 Kotlin 共享模块被插件依赖，底层通过 `vrc-panel-api` 或 cinterop 调 `vrcp_engine`。建议所有需要 VR 窗口的插件都只写 Kotlin DSL，不直接写 C++。
- **WebView/Compose 的关系**：桌面配置面板继续 Compose wasmJs + `keel-plugin-webview`；VR 内默认镜像保留。Compose 页面不迁入 C++，需要进 VR 的高频页面用 `vrc-ui` 重写；未来可以在 Kotlin 侧把 WebView 帧当图片绘制到 `vrc-ui` 窗口里（类似软件光标/图片节点），而不是去改 EasyVRUI。
- **现有 RmlUi 的处置**：先把已入库的 `vrc-panel/native/third_party/{rmlui,freetype}` 等按规范迁出仓库、改为构建时下载缓存（见 2.5.4）；轮盘与现有 surface 过渡期继续从 `.cache/thirdparty` 构建。`vrc-ui` 验收后把翻译字幕、通用 surface、回退面板迁走，最后从第三方清单中移除 RmlUi/FreeType 条目，不再下载；OpenVR 头文件同样改为清单拉取，仓库只留薄渲染适配层。

#### 2.5.2 为什么这样比「吸收 C++ 引擎」更适合本仓

- **可维护/可调试**：UI 状态、布局、焦点、输入、IME、窗口管理全部在 Kotlin，能打日志、用断点、看堆栈、写单测；C++ 只剩几百到几千行适配代码，不需要任何人去读 3 万行 Engine 或 341 文件 SDK。
- **编译速度/依赖**：不引入 EasyVRUI 的 asio/openvr/json/magic_enum/Rime 等 C++ 构建与 3~5k 文件资源；第三方一律走清单下载缓存（不入库），`vrc-ui` 成熟后 RmlUi/FreeType 直接从清单移除，native 编译进一步缩小。
- **API 稳定可控**：`vrc-ui` 的 Kotlin DSL/状态模型归我们所有，Keel 插件 API 不稳定也没关系；不需要追上游 20 个 commit 的 C++ 变化。
- **测试与迭代**：UI 框架在 JVM 跑 Mock，无 VR 即可做布局/交互/golden 测试；真机只验证渲染/输入适配；现有 `ovr-mock-plugin` 与 `VRCP_OVERLAY_DUMP` 继续用于预览。
- **能力不缩水**：EasyVRUI 的关键能力和机制（控件种类、激光/命中/滚动、6DOF 窗口移动旋转、参考物、虚拟键盘/IME、屏幕查看器、Desktop/文件/任务管理器）按清单在 Kotlin 框架 + 少量适配器逐个补齐，列表见 2.4 与后续阶段计划。

#### 2.5.3 最小 PoC 与阶段

1. **PoC（先验证抽象成立）**：`vrc-ui` commonMain 实现基础 Runtime/Layout + `Text/Button/TextField/LazyColumn` + 一扇窗口；`vrcp_engine` 加 `DisplayList` 渲染（D2D/DirectWrite + Mipmap）与 Overlay 输入事件回传；用 `vrc-ui` 重写「翻译字幕 surface」一个窗口，JVM 单测 + `keelRun`/mock 预览 + SteamVR 真机验证中文输入与激光点击。
2. **Stage B**：补齐表单控件（Checkbox/Switch/Slider/ComboBox/Tabs/Dialog/Toast/Image/ScreenView）、窗口管理器（Head/World/Hand/Body 锚点、移动/旋转/缩放/模态/焦点/虚拟键盘），接入 Desktop（Ctrl+Pause 启动器）、文件管理、任务管理、EasyVRScreen 等价窗口。
3. **Stage C**：迁移剩余 RmlUi surface/回退面板与轮盘（或保留轮盘为旧实现），从 `tools/thirdparty` 清单移除 RmlUi/FreeType 依赖；统一插件窗口注册 API 与主题。
4. **可选参考**：仅在时间压力下，可把 EasyVRUI 现有程序作为用户可选的外部工具运行，作为体验参照/过渡，不进入我们的构建与核心架构。

### 2.6 代码量与提交数对比

「只有 20 个 commit」不代表代码量小，这个项目是典型的大批量提交，且仓库里带了大量第三方资源。实测（本机稀疏检出 + `git ls-tree`）：

| 项目 | 规模 | 说明 |
| --- | --- | --- |
| EasyVROverlayUIEngine 仓库 | 5184 个文件 | 其中 `app/ime` 3385 个（含 Rime 及其词库/模型等第三方资源）、`engine/third_party` 660 个；真正自研源码约 1100 个文件 |
| EasyVROverlayUIEngine `engine/src` | 163 文件 / **29133 行** C++ | 仅 Engine 核心已超过整个 `keel-vrc` 的自研量；含服务托管、输入路由、IME Provider 管理、Overlay/激光、D3D11/D2D 渲染、TLS IPC 等 |
| EasyVROverlayUIEngine SDK / App | `sdk/engine_interface` 341 文件、`sdk/api` 312 文件、`app` 非 IME 自研源码约 200+ 文件 | SDK 是完整控件库（label/button/listbox/listview/grid/treeview/tab/menu/toolbar/slider/screen/splitter…），App 含 Desktop、文件管理器、任务管理器、窗体设计器、屏幕查看器、虚拟键盘与 3 套 IME；按文件规模估算自研总量在**十万行量级**，与 `keel + keel-vrc` 同量级甚至偏大 |
| 本仓 `keel-vrc` 自研 | 约 **2.35 万行**（约 120 个源码文件） | 不含当前违规入库的第三方：`vrc-panel/native/third_party/{rmlui,freetype}`（1952 文件 / 681,106 行）、`vrc-panel/native/include/openvr/openvr.h`（6404 行）、`vrc-translate/native/third_party/nlohmann/json.hpp`（24,765 行）、`vrc-translate/native/whisper/`（13 个预编译二进制） |
| `keel` 宿主/框架 | 约 **8.3 万行**（约 1100 个源码文件） | 不含 `keel-thirdparty`、WebView2 SDK 头文件（约 6.1 万行） |
| VRCLS | 约 **6.3 万行**（55,328 行 C# + 7,651 行 XAML，120 个 C# 文件） | 不含 `ref/` 子模块；编排集中在 `MainViewModel`/`SettingsViewModel` 两个大文件 |

结论：EasyVROverlayUIEngine 的自研代码量**比 `keel-vrc` 大不少，和 `keel + keel-vrc` 加起来大致同一量级**，全部是 C++。它的价值在于把「窗口系统需要哪些能力/行为」完整验证了一遍，供我们按 Kotlin-first 方案逐项参考实现；我们不再移植其 C++ 控件库与 Engine。Gitee 统计的 C++ 占比高，主要是因为本仓遗留违规把 RmlUi/FreeType、nlohmann、OpenVR 头文件和 whisper 预编译文件提交进了 Git；按 keel 规范迁出为构建期下载后，C++ 占比会回到以第一方约 8k 行适配代码 + 少量外部依赖为主的状态，再配合 `vrc-ui` 替代 RmlUi 进一步瘦身。VRCLS 自研量约为 `keel-vrc` 的 2.5 倍，我们只按其协议转写云端客户端，不吸收其 WPF 代码。

### 2.5.4 现有第三方入库违规项与整改（优先级高于新功能）

#### 违规清单（`git ls-files` 实测）

| 路径 | 内容 | 规模 | 现状 / 规范要求 |
| --- | --- | --- | --- |
| `vrc-panel/native/third_party/rmlui/` | RmlUi 6.3 完整源码 | 1183 文件 | 不应入库；应下载到 `.cache/thirdparty/rmlui/6.3` |
| `vrc-panel/native/third_party/freetype/` | FreeType 2.15.0 完整源码 | 768 文件 | 不应入库；应下载到 `.cache/thirdparty/freetype/2.15.0` |
| `vrc-panel/native/include/openvr/openvr.h` | Valve OpenVR 头文件 | 1 文件 / 6404 行 | 第三方头文件，应随清单下载校验（或由依赖管理生成） |
| `vrc-translate/native/third_party/nlohmann/json.hpp` | nlohmann/json 单头文件 | 1 文件 / 24,765 行 | 不应入库；下载固定 release 单头到缓存 |
| `vrc-translate/native/whisper/` | whisper.cpp 预编译 `whisper-cli.exe` + 12 个 DLL | 13 个二进制 | 不应入库；按固定 release URL + SHA-256 下载到缓存，再复制进插件资源 |

- 对照：`keel/doc/thirdparty-licensing.md` §0/§2.1「仓库不 vendor 上游源码：只保存 manifest、`.def`、wrapper、patch 与许可文本；构建时按 URL + sha256 下载校验」；`vrc-panel/native/third_party/README.md` 里写的「随 DLL 静态链接的第三方源码」与本仓规范冲突，应改为引用清单与缓存路径。
- 当前 `THIRD-PARTY-NOTICES.md` 只登记了 VRCFT 与 .NET，遗漏了 RmlUi（MIT）、FreeType（FTL/GPLv2）、nlohmann/json（MIT）、OpenVR（BSD-3-Clause，需核对 SPDX）、whisper.cpp（MIT）；最终 `.keel`/单 exe 分包也应带对应 `licenses/` 与声明。

#### 整改步骤（2026-12-27 已执行，见 doc/项目记忆.md）

1. **建清单与拉取脚本**：按 `tools/thirdparty/vrcft.json` + `fetch-vrcft.ps1` 的模式，在 `tools/thirdparty/` 增加：
   - `rmlui.json`（6.3 源码包 URL + SHA-256 + 校验/解压规则）、`freetype.json`（VER-2-15-0）、`nlohmann-json.json`（单头 URL + SHA-256）、`openvr.json`（固定 tag 头文件 URL + SHA-256，或完整 headers 包）、`whisper-windows.json`（固定 release zip URL + SHA-256）；
   - 对应 `fetch-*.ps1` 或统一 `fetch.ps1 -Name <lib>`，产物落到 `.cache/thirdparty/<lib>/<version>/`（已在 `.gitignore`）。
2. **改构建接线**：
   - `vrc-panel/native/CMakeLists.txt` 改为引用 `.cache/thirdparty/rmlui/6.3`、`.cache/thirdparty/freetype/2.15.0` 与缓存里的 OpenVR 头文件；Gradle 的 `nativeConfigure` 依赖拉取任务，并在缺少缓存时给出清晰提示/自动拉取；
   - `vrc-translate/native/CMakeLists.txt` include 缓存里的 `nlohmann`；`keel-plugin-vrc-translate` 的资源复制任务改从 `.cache/thirdparty/whisper/<version>` 取二进制，不再从源码树 `vrc-translate/native/whisper` 取；
   - 保留本地离线模式（若缓存存在直接使用，不强制联网）。
3. **出库**：`git rm -r` 移除上述已入库第三方文件/目录，更新 `vrc-panel/native/third_party/README.md` 为「第三方依赖清单说明」，将 RmlUi/FreeType/nlohmann/OpenVR/whisper 写入根 `THIRD-PARTY-NOTICES.md`（许可文本随产物/缓存保存）；提交后确认 Gitee 语言统计回落到真实比例。
4. **防回归**：在检查脚本/CI 里加一条「禁止 `third_party/`、`whisper/` 二进制或第三方大文件被 `git add`」的简单校验；后续任何新第三方只走 `tools/thirdparty` 清单。
5. **后续收益**：`vrc-ui` 上线替代 RmlUi 后，直接从清单删除 RmlUi/FreeType（不下载、不编译），native 只保留薄适配与必要的系统库链接。

---

## 3. VRCLS 调研

### 3.1 项目是什么

VRChat LinguaSync，C#/.NET 8 + WPF 重制版：

- 麦克风与系统/指定应用 loopback 音频捕获 → Silero VAD → 本地 Sherpa-ONNX 流式 ASR（仅麦克风）或后端 ASR（监听音频）；支持常开/按键/按住说话、双路独立阈值、VAD 校准。
- 多通道语言、最多三路目标语言；翻译支持开发者服务器、OpenAI 兼容接口、Google/Bing/Baidu/Yandex/DeepL/LibreTranslate（后几者经内置 Python `translators` 运行时）。
- 输出：主窗口字幕、VRChat OSC Chatbox、SteamVR 掌心/手背/头部字幕面板、TTS（服务端 Edge/Qwen/MOSS/OmniVoice 与本地 `System.Speech`、声音克隆预设）、拍照翻译。
- 还包含键鼠热键、关键词动作脚本、用户中心（官网授权登录/爱发电/匿名试用）、模型与翻译配置更新中心。

### 3.2 结构、依赖与解耦程度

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

### 3.3 与当前 vrc-translate / vrc-panel 对照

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

### 3.4 接入结论：按源码协议在 vrc-translate 内自写客户端

- 用户明确：**不麻烦朋友改代码/做接口**；按 VRCLS 现有源代码里的 API 协议与行为**转写实现**到 `vrc-translate`；如果朋友愿意继续维护，他会自行处理版本变化。
- 因此不打包 VRCLS、不托管 .NET/WPF、不启动 `VRCLS.exe`；实现一个独立的 VRCLS 云端 API 客户端层，并放入 `vrc-translate` 作为可选 provider（用户已确认接入位置选 1）。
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

### 3.5 VRCLS 云端 API 协议速查（按源码转写）

#### 3.5.1 地址与鉴权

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

#### 3.5.2 文本翻译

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
- VRCLS 另有“OpenAI 兼容翻译”分支（`OpenAiTranslationService`：POST `{baseUrl}/chat/completions`，使用 `model`/`messages`，带 `temperature`/`max_tokens` 等），它不经过 VRCLS 后端，面里可配置 Base URL/模型/Key/预设模板；`vrc-translate` 已有类似的 DeepSeek 链路，可作为独立 provider 保留。

#### 3.5.3 语音识别 + 翻译（音频一体接口）

- 有目标语言时：`POST /v2/api/func/multitranslateToOtherLanguage`；仅识别不翻译时：`POST /v2/api/whisper/multitranscription`；均为 `multipart/form-data`：
  - `file`：`audio/opus`，文件名为 `audio.opus`。内容是**逐帧封装**的 Opus：16 kHz、单声道、20 ms 一帧（320 采样），每帧前加 **4 字节大端无符号长度**，再接该帧 Opus 数据（源码 `02.VRCLS.Services/Audio/OpusCodecService.cs`）。
  - `sourceLanguage`：如 `zh`/`ja`/`en`（客户端把 `auto` 规范为 `zh`）。
  - `engine`：仅中文识别时发送；默认 `firered`，可选 `sensevoice` 等（配置 `MicChineseAsrEngine`/`DesktopChineseAsrEngine`）。
  - `targetLanguage`、`targetLanguage2`（可选）、`targetLanguage3`（可选）。
  - `emojiOutput`：`"true"`/`"false"`（对应配置 `FilterEmoji`，过滤 Emoji 时为 `true`）。
- 响应 JSON 与 `webtranslate` 相同：`{text, translatedText, translatedText2, translatedText3}`。
- 调用时机由客户端 VAD 决定：一段语音结束后发一次请求；本地/远端 `whisper.cpp` 或 Sherpa 仍由我们决定是否保留。

#### 3.5.4 TTS（含声音克隆）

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

#### 3.5.5 拍照翻译

- `POST /v2/api/func/photoTranslate`，`multipart/form-data`：`file`（图片，保持原始扩展名/MIME）、`sourceLanguage=auto`、`targetLanguage`、`targetLanguage2`（无则 `none`）、`targetLanguage3`（无则 `none`）、`mode`/`displayMode`/`resultMode`（同值：`text` 或 `image`）、`engine`（`text` 用 `gemma`，`image` 用 `paddleocr`）。
- 响应 JSON 字段名有兼容回退，核心取：`text`/`originalText`、`translatedText`、`translatedText2`、`translatedText3`、`detectedSourceLanguage`，以及图片结果字段（`translatedImagePath`/`translatedImageUrl`/`translatedImageBase64`/`image` 等）；图片结果可能是 Base64、URL 或相对路径，需要下载/保存到本地后再显示。

#### 3.5.6 静态更新内容（可选后续）

- 模型清单：`GET {UpdateServerUrl}manifests/models/list.json`（默认 `UpdateServerUrl=https://cloudflarestorage.boyqiu001.top/`），响应 `{models:[{name,type,version,downloadUrl,fileSize,checksum,installPath,archiveRoot,required}]}`，类型有 `vad` / `sherpa` / `sensevoice` 等。
- 翻译配置热更新：`GET {UpdateServerUrl}manifests/translations/profile.json`，响应 `{hasUpdate,version,downloadUrl,checksum,profile{translationServer,translateService,sourceLanguage,targetTranslationLanguage*,openai_config,openaiPresetTemplates,...},translators{version,downloadUrl,checksum}}`。`vrc-translate` 本地已有 whisper 模型下载与配置面板，这一块不急于接。

### 3.6 放进 vrc-translate 的实施方案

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
   - Token 存储：放 Keel 插件配置；日志只打状态不打 token；面板里提供「退出登录/切匿名」；默认匿名试用，登录后显示账号套餐与额度。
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

### 3.7 抄 VRCLS 的 UI 与机制（Compose wasmJs 重构方向）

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

### 3.8 风险与验证

- **协议漂移**：这是转写私有 API，朋友更新后端可能导致字段/路径/鉴权变化；用集中式 `VrclsApiClient` + 可配置 base URL + 降级提示；每次服务端升级后只需改客户端层。`tts/engines` 的 `legacy_compat`/`X-Client-Upgrade-*`/`426` 要做兼容处理。
- **费用与隐私**：云端 ASR/翻译/TTS/拍照会消耗付费额度，音频/文本/图片发送到第三方；设置中必须有明确开关与额度提示，不能静默扣费；日志不记录 token、不记录长文本内容。
- **并发与重复**：本地/云端 provider 互斥；聊天框节流；`430` 后冷却，避免重试风暴。
- **验证计划**：
  1. 协议客户端单元/冒烟：guest→翻译→usage→refresh/401 流程（可用测试账号；不把真实 token 写入日志/仓库）。
  2. `keelRun` 冒烟：启用云端 provider 翻译一条文本，检查 surface/history/chatbox（经 vrc-panel `sendChatbox`）与 430 提示；停用云端后回退本地 whisper+DeepSeek。
  3. 真机（SteamVR）：多语言字幕 surface 显示、轮盘切换 provider、TTS 输出设备播放（阶段 3）。
  4. UI：WebView2 页面 RPC 验证导航/保存/账号登录链接打开，窄屏/宽屏布局不溢出。

---

## 4. 立即可做的小任务（建议先做）

0. **[规范整改] 第三方依赖出库（见 2.5.4）**：在 `tools/thirdparty/` 建 RmlUi/FreeType/nlohmann/OpenVR/whisper 的固定版本清单 + SHA-256 + 拉取脚本；CMake/资源复制改读 `.cache/thirdparty`；`git rm` 出库并补齐 `THIRD-PARTY-NOTICES.md`；加防回归检查。
1. **[vrc-ui] Kotlin UI 框架 MVP**：新建 `vrc-ui` 共享模块（KMP commonMain，不引 C++/Compose 运行时），先实现 Runtime（UiNode/Modifier/State 失效重绘）、基础布局（Column/Row/Box/Constraints）、基础控件（Text/Button/TextField/LazyColumn）、DisplayList 模型、MockUiBackend 与 JVM 单测；DSL 采用 Compose 风格（`Window { Column { ... } }`）。
2. **[vrc-panel/native] 极薄 DisplayList 渲染适配 PoC**：在 `vrcp_engine` 增加窗口型 C ABI（`vrcp_ui_window_*`、提交 DisplayList、`measureText`、输入事件回调）；用 D3D11 + Direct2D/DirectWrite 执行矩形/圆角/文本/图片/裁剪与 Mipmap，接 OpenVR Overlay 与激光/鼠标/键盘事件；不写任何控件/布局逻辑。
3. **[vrc-ui + vrc-panel] 端到端替换一个窗口**：用 Kotlin `vrc-ui` 重写「翻译字幕 surface」窗口（文本/滚动/复制），走 JVM Mock 单测 + `ovr-mock-plugin`/`keelRun` 预览 + SteamVR 真机中文输入与点击验证；证明新体系可行后再扩控件。
4. **[vrc-panel] 短期可并行的小改动**：按手 action 优先级（`vrcp_openvr.cpp:1844-1854` 附近，改为 `VRActiveSet` 左右手限制 + `k_nActionSetOverlayGlobalPriorityMax`，真机验证左 X 无需在 VRChat 解绑）；Overlay 纹理 Mipmap 作为渲染适配一部分顺手做。
5. **[vrc-translate] Stage 1 落地（VRCLS 协议客户端）**：新增 `VrclsApiClient` + 设置里的 provider/账号/三目标语言/模板字段 + `App.kt` 导航与首页/翻译/账号页面；先打通 guest→`webtranslate`→surface/chatbox，保留本地链路回退。
6. **[vrc-translate] Stage 2/3**：native 加 libopus 编码接音频一体 `multitranslateToOtherLanguage`/`multitranscription`；按需 VAD 参数/校准页与双路触发；之后 TTS catalog/Opus 解码播放 → 拍照翻译 → Silero VAD/应用级 loopback/声音克隆预设。
7. **[参考归档] 在 `vrc-panel/doc/项目记忆.md` 记录**：`vrc-ui` 抽象/DisplayList C ABI/构建约定，以及 EasyVRUI 行为参考清单与 VRCLS 协议速查入口。

## 5. 待评审/待确认

1. `vrc-ui` 首版控件优先级：先做 `Text/Button/TextField/Checkbox/Switch/Slider/ComboBox/Scroll/LazyColumn/Dialog` 这些高频表单与列表，还是先按窗口型应用（字幕/任务/文件/桌面）反推？建议按「字幕 → 设置表单 → 文件/任务/桌面」顺序。
2. `vrc-ui` 与现有 `vrc-panel-api` 的关系：窗口创建/DisplayList 提交是否统一放进 `vrc-panel` 的 `@PublicApi`（各插件用 Kotlin DSL 后只发数据），还是独立 `vrc-ui` 契约工件/插件？需确保其他插件无需自己写 C++/cinterop。
3. 文本输入与 IME 首版范围：先做内置英文+拼音虚拟键盘（Kotlin 词库/候选），还是直接适配 Windows TSF 实体键盘？日文/多语言输入后置。
4. 阶段优先级：先投入 `vrc-ui` PoC（推荐，窗口系统是后续所有 VR 功能地基），还是先做 VRCLS Stage 1（文本翻译 + UI 重构）？两者可并行，但需定主次。
5. 是否保留「把 EasyVRUI 安装为可选外部工具」作为过渡体验（不进入构建/核心依赖）？建议不作为默认依赖。
