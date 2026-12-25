# vrc-panel 悬浮 UI 抽象、输入与 OVR 调试模拟器方案

> 状态：已实施（2026-12-25）：vrc-panel 通用 surface/MVVM、粘滞子轮盘、OSC 路由表、vrc-translate 迁移、ovr-mock-plugin 均落地；验证记录见 `doc/项目记忆.md` 0.6。SteamVR 激光指针兼容（`inputMode=steamvr`）与低层指针的外部消费示例留待后续。
> 关联：`vrc-panel`、`vrc-translate`、`vrc-vrcft`、`doc/项目记忆.md`、上游需求 `keel/doc/出站HTTP-代理与原始WebSocket-API需求.md`。

## 0. 已确定的关键决策

1. **VRC Panel 不再弹出独立主窗口**：只有配置面板，且配置面板作为 Keel 控制面板的一部分（现有 Compose wasmJs 页面 + `keel-plugin-webview`）；操作面板（Dashboard / HMD / 轮盘 / 插件 surface）只在 VR 内由 OpenVR 悬浮窗呈现。
2. **只做粘滞子轮盘**，不做横向滑条模式。
3. **只保留 OpenVR 后端**：删除桌面预览窗口模式（`displayMode=window` / `vrcp_ui.cpp` 桌面窗口）；无 VR 时的调试由专用 `ovr-mock-plugin` 提供 mock OpenVR 运行时。
4. **悬浮 UI 采用 MVVM**：View = RML/RCSS 文档；ViewModel = 插件推送的标量变量与行列表；vrc-panel 负责 RmlUi 数据模型绑定、差异更新（dirty variable）与动作/指针事件回传，文档只加载一次，不靠整文档重载刷新数据。
5. **调试模式由配置决定**：新增配置项选择运行模式（如 `runtimeMode = "vr" | "desktop"`）；
   - `vr`：使用真实 SteamVR 的 `openvr_api.dll`；
   - `desktop`：使用 `ovr-mock-plugin` 提供的 mock OpenVR 运行时（桌面窗口 + 键鼠虚拟手柄）；
   - 与 VRChat 自身“桌面模式 / VR 模式”的切换思路一致；发行 exe 不含 `ovr-mock-plugin`，选择 `desktop` 时应给出明确错误提示。

## 1. 目标与范围

本方案覆盖：

1. `vrc-panel` 成为进程内唯一的 OpenVR 运行时宿主，向其他插件提供通用悬浮 UI（overlay surface）抽象层，包括高层 MVVM/RML API、输入/触摸/穿透控制，以及低层原始 OpenVR 指针的受控逃生口。
2. 轮盘与二级交互统一到手柄位置 + 单键点击的输入模型：主轮盘松手后二级子轮盘保持 active，确认改为按钮点按。
3. `vrc-translate` 强依赖 `vrc-panel`，移除自身的 OpenVR/悬浮窗实现与 OSC 端点配置，作为通用 overlay/OSC 能力的第一个消费者。
4. `vrc-panel` 统一 OSC 设置并提供 OSC 路由表，可将消息转发给其他外部进程。
5. 新增开发调试用 `ovr-mock-plugin`：不依赖真实 VR 设备，使用键鼠模拟手柄位置与按键，默认 FPS 风格操作；作为 `runPlugin` 加载，不进入单 exe 发行产物。

不在本方案范围内：

- 出站 HTTP 的代理、原始 WebSocket 帧与流式下载由上游 Keel API 实现，需求见 `keel/doc/出站HTTP-代理与原始WebSocket-API需求.md`；本项目暂不实现，待上游就绪后再迁移 `vrc-panel` / `vrc-translate` 的 WinHTTP 代码。
- SteamVR 激光指针兼容（`VROverlayInputMethod_Mouse`）作为后续可选，默认不依赖也不干扰 SteamVR 指针系统。

## 2. 总体架构

```text
┌──────────────────────────── keel-host（同进程多插件） ────────────────────────────┐
│                                                                                  │
│  Keel 控制面板（WebView2，通用壳）                                                  │
│   └─ VRC Panel 配置页面（Compose wasmJs）                                          │
│        ├─ 登录 / 2FA / 好友 / 换装 / OSC 路由表 / 运行模式等设置                      │
│        └─ 不提供桌面“操作面板”，操作面板只在 VR 悬浮窗中                             │
│                                                                                  │
│  vrc-panel 插件                                                                   │
│   ├─ Kotlin：VRChat API / OSC / 路由表 / 轮盘动作表 / overlay surface 管理          │
│   └─ vrcp_engine.dll（唯一 OpenVR 运行时持有者，只支持 OpenVR 后端）                 │
│        ├─ OpenVR 加载/初始化/退出、HMD/Overlay/Input 接口                          │
│        ├─ RmlUi + DX11 渲染器（本地 main / wheel / 扩展 surface）                   │
│        ├─ OverlaySurface 管理器（生命周期/变换/可见性/预览导出）                     │
│        └─ OverlayInputRouter（手柄位置、单键点击、指针/触摸、穿透）                   │
│                                                                                  │
│  vrc-translate 插件                                                               │
│   ├─ ovrt_engine.dll：WASAPI / VAD / whisper / LLM，不再初始化 OpenVR              │
│   └─ 向 vrc-panel 注册翻译 overlay surface，推送 ViewModel；强依赖 vrc-panel         │
│                                                                                  │
│  ovr-mock-plugin（仅开发环境 runPlugin）                                           │
│   └─ 提供 mock openvr_api.dll（最小 OpenVR ABI + 桌面预览窗口 + 键鼠虚拟手柄）       │
└──────────────────────────────────────────────────────────────────────────────────┘
```

## 3. vrc-panel 通用悬浮 UI 抽象层

### 3.1 单一 OpenVR 运行时与低层指针逃逸口

- `openvr_api.dll` 只由 `vrcp_engine.dll` 加载并初始化一次；插件不得再次加载或调用 `VR_InitInternal2`。
- 对需要直接调用 OpenVR 接口的高级插件，`vrc-panel` 暴露当前运行时会话的原始指针（手动声明契约/手动 cinterop，不走自动生成 DTO 序列化）：

```c
typedef struct vrcp_native_overlay_context {
    uint32_t abi_version;
    uint32_t generation;   /* 引擎每次启停递增；旧指针立即失效 */
    void* vr_system;       /* IVRSystem* */
    void* vr_overlay;      /* IVROverlay* */
    void* vr_input;        /* IVRInput* */
    void* d3d_device;      /* ID3D11Device*，可选 */
    void* d3d_context;     /* ID3D11DeviceContext*，可选，非线程安全 */
} vrcp_native_overlay_context;
```

约束：

- 插件可包含 `openvr.h` 读取 vtable 布局，但只能使用 vrc-panel 提供的接口指针，不得调用 `VR_ShutdownInternal` / 释放共享接口。
- 每次使用前校验 `abi_version` 与 `generation`；引擎重启后旧值返回错误。
- D3D11 immediate context 非线程安全，裸 D3D 访问必须经 vrc-panel 提供的锁或命令队列；默认推荐高层 surface API。
- Keel API 使用方式：
  - 高层 API（DTO、surface 操作、ViewModel）走 `@PublicApi` 自动生成（MIRROR 模式）；
  - 底层指针/句柄接口采用手写契约（`CONTRACT_FIRST` / `@PublicApiHandler`，或独立手动 cinterop 声明），避免裸指针进入自动序列化模型。

### 3.2 Overlay Surface 生命周期（C ABI 与 PublicApi）

vrc-panel 原生层新增 `OverlayManager` / `OverlaySurface`，统一管理 `VROverlay` 句柄、RmlUi context、D3D11 纹理、输入策略与预览导出；不再保留桌面 Win32 窗口后端。

C ABI 草图（`vrcp_engine.h`）：

```c
#define VRCP_SURFACE_INPUT_NONE 0
#define VRCP_SURFACE_INPUT_POINTER 1
#define VRCP_SURFACE_INPUT_TOUCH 2
#define VRCP_SURFACE_INPUT_STEAMVR 3 /* 后续预留 */

typedef struct vrcp_surface_desc {
    char key[128];            /* 插件内唯一，如 "vrc-translate.main" */
    char title[192];
    int32_t width;            /* 像素 */
    int32_t height;
    int32_t visible;
    int32_t interactive;
    int32_t click_through;    /* 非 0 表示不参与命中测试/事件穿透 */
    int32_t input_mode;       /* VRCP_SURFACE_INPUT_* */
    double offset_x;          /* HMD 相对变换 */
    double offset_y;
    double distance;
    double scale;
    double opacity;
} vrcp_surface_desc;

VRCP_ENGINE_API int32_t vrcp_surface_create(const vrcp_surface_desc* desc);
VRCP_ENGINE_API int32_t vrcp_surface_destroy(const char* key);
VRCP_ENGINE_API int32_t vrcp_surface_set_document(const char* key, const char* rml, const char* rcss);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_begin(const char* key);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_scalar(const char* key, const char* name, int32_t kind, const char* text);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_row_begin(const char* key, const char* list_name);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_row_field(const char* key, const char* field, const char* value);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_end(const char* key);
VRCP_ENGINE_API int32_t vrcp_surface_resize(const char* key, int32_t width, int32_t height);
VRCP_ENGINE_API int32_t vrcp_surface_set_transform(const char* key, double offset_x, double offset_y, double distance, double scale, double opacity);
VRCP_ENGINE_API int32_t vrcp_surface_set_visible(const char* key, int32_t visible);
VRCP_ENGINE_API int32_t vrcp_surface_set_input(const char* key, int32_t input_mode, int32_t interactive, int32_t click_through);
VRCP_ENGINE_API int32_t vrcp_surface_simulate_touch(const char* key, float x, float y, int32_t state);
```

高层 `@PublicApi`（`vrc-panel-api`）：

```kotlin
@PublicApi
@Serializable
data class VrcPanelOverlaySurface(
    val key: String,
    val title: String = "",
    val widthPx: Int,
    val heightPx: Int,
    val rml: String = "",
    val rcss: String = "",
    val visible: Boolean = true,
    val interactive: Boolean = false,
    val clickThrough: Boolean = false,
    val inputMode: String = "none",
    val transform: VrcPanelOverlayTransform = VrcPanelOverlayTransform(),
)

@PublicApi
@Serializable
data class VrcPanelOverlayTransform(
    val offsetX: Double = 0.0,
    val offsetY: Double = -0.29,
    val distance: Double = 1.35,
    val scale: Double = 1.0,
    val opacity: Double = 0.85,
)
```

`VrcPanelPlugin` 暴露（方法数量按最终 KSP 约束收敛）：

- `suspend fun overlayCreate(spec: VrcPanelOverlaySurface): String`
- `suspend fun overlaySetViewModel(viewModel: VrcPanelOverlayViewModel): String`（见 3.4 MVVM）
- `suspend fun overlayUpdateSurface(spec: VrcPanelOverlaySurface): String`（resize/transform/可见性/输入策略）
- `suspend fun overlayRemove(key: String): String`

生命周期：

- 引擎停止或插件停用时自动销毁该插件全部 surface；surface key 按插件命名空间约定；
- 每个 surface 拥有独立 RmlUi context，复用 vrc-panel 的字体、DX11 设备与 `RenderInterface_DX11`；
- 支持 `resize`、HMD 相对 `transform`、实时 `opacity`、显隐与层级排序；
- `VRCP_OVERLAY_DUMP=1` 时为每个 surface 导出独立预览 BMP；
- 操作面板不再有桌面窗口版本，只有 OpenVR overlay；配置面板仍由 Keel WebView 页面承担。

### 3.3 输入模型、指针事件与穿透

`OverlayInputRouter` 统一处理输入，内置轮盘与插件 surface 共用：

- **输入来源**
  1. 自定义手柄输入（左/右手柄姿态、X 按键、Trigger、位移映射），不调用 `VROverlayInputMethod_Mouse`，因此不干扰 SteamVR 指针；
  2. 触摸/指针注入（`simulateTouch`、插件或内部电阻屏模式）；
  3. 后续可选 `STEAMVR_POINTER`：单 surface opt-in，通过 `VROverlayInputMethod_Mouse` + `VREvent_Mouse*` 接入，默认关闭。
- **交互模式**
  - `NONE`：纯展示、不接收输入；
  - `POINTER`：手柄位置/朝向映射 2D 指针，支持悬停、按下、抬起、点击，可隐藏指针只显示高亮焦点（TV 飞鼠）；
  - `TOUCH`：模拟电阻触摸屏，按下即触摸按下、移动即拖动、松开即抬起/点击，不要求显示光标；
  - 事件注入通过 RmlUi `ProcessMouseMove` / `ProcessMouseButtonDown` / `ProcessMouseButtonUp`，高亮样式用 RML/RCSS 的 `:hover` / active 状态控制。
- **穿透**
  - `clickThrough=true` 的 surface 不参与 hit-test，输入落到下层 surface；无命中时交还给 vrc-panel 自身轮盘或系统；
  - 后续可按区域/元素命中进一步细化。
- **事件**
  - RML 元素 `data-event-click="action('name','arg')"` 统一走 action 回调；
  - surface 开启 `emitPointerEvents` 时把 pointer/touch 坐标与阶段回传插件；
  - 预留按键事件（控制器 action / 键盘）回传；
  - 事件由 vrc-panel 经 Keel `Messenger.post(Message(target = ownerPluginId, channel = "vrc-panel/overlay-event", payload = ...))` 回传，插件在 `Plugin.onMessage` 处理。
- **触觉**
  - 提供统一 `vrcp_haptic_pulse(hand, duration_us)` 封装 `IVRSystem::TriggerHapticPulse`，供输入路由和后续交互使用；
  - 仅在高亮索引/状态实际变化时触发；无真实手柄时由 mock 后端以视觉/日志模拟。

### 3.4 MVVM 数据绑定（已确定）

高层 overlay 采用 MVVM，不再每次更新重载整份 RML 文档：

- **View**：插件注册 surface 时传入 RML + RCSS，vrc-panel 只加载一次；文档中使用 RML 数据绑定表达式（`{{ var }}`、`data-if`、`data-for`、`:hover` 等）与 `data-event-click="action('name','arg')"` 命令。
- **ViewModel**：插件推送 `VrcPanelOverlayViewModel`：
  - 标量变量：字符串 / 数字 / 布尔（如 `source`、`target`、`status`、`visible`、`hasError`）；
  - 行列表：通用行结构（`key`、`title`、`meta`、`value`、`state`、`action`、`arg` 等，具体字段可扩展），通过 `data-for="row : rows"` 绑定；
  - 每个 ViewModel 带 revision，vrc-panel 比较变化后只对变化的变量调用 `DirtyVariable`，避免无谓重绘。
- **绑定实现**：`DataModelConstructor::BindFunc` 为标量变量提供 getter/setter 读取 ViewModel 的 variant 表；通用行结构用 `RegisterStruct` + `RegisterArray` 绑定；未变化变量不触发 dirty。
- **命令/事件**：点击 action、pointer/touch、按键事件回传插件，由插件更新自己的 ViewModel 再推回，形成 MVVM 闭环。
- **surface 属性**：resize、transform、opacity、visibility、inputMode、clickThrough 属于 surface 元数据，通过 `overlayUpdateSurface` 独立更新，不进入 ViewModel。

## 4. 轮盘与二级交互方案

### 4.1 数据模型与动作表

- 将固定 8 扇区数组改为可扩展的 `WheelItem` 树（`label`、`action`、`arg`、`targetPlugin`、`children`）；
- RmlUi 数据模型使用 `std::vector<WheelItem>` + `data-for` 绑定，支持根层 8 项与子层 2~8 项；
- 动作派发：
  - 内置动作继续由 vrc-panel 的 `handleNativeAction` 处理；
  - 带 `targetPlugin` 的动作由 vrc-panel 经 `Messenger.post(target = pluginId, channel = "vrc-panel/wheel")` 派发，插件实现 `onMessage`；
  - 插件可通过新的 `@PublicApi` 注册/更新自己的轮盘项与标签；
- **只做粘滞子轮盘 `SUB_RING`**，不做横向滑条模式；不需要为滑条扩展纹理高度或新增提示手势。

### 4.2 状态机

```text
IDLE
 └─ X 按下 → ROOT_HOLD（显示主轮盘与光标，按住期间位移映射扇区）
      ├─ 移动到中心死区 → 高亮清空
      ├─ X 松开在 leaf → 执行动作 → IDLE
      └─ X 松开在 group → SUB_ACTIVE（子轮盘粘滞显示，主轮盘淡化/隐藏）

SUB_ACTIVE（粘滞子轮盘 SUB_RING）
 ├─ 手柄位置更新 → 光标/高亮跟随手柄位移（无需按住按钮）
 ├─ X 点按（按下→松开）→ 确认当前高亮子项 → 执行动作 → IDLE
 ├─ 中心区/空白区点击或取消 → 关闭子轮盘 → IDLE
 └─ 进入二级后的短暂冷却（约 120~150ms）内忽略点按，防止主轮盘松手边沿误触
```

- 二级子轮盘圆心取主轮盘松手时的光标像素位置（边界夹紧，避免超出 512×512 纹理）；
- 主轮盘可降低透明度保留为背景；子轮盘样式沿用现有 `wheel.rcss` 色系，但使用更亮的中心/高亮描边表示当前层级；
- 仍使用单一 X 动作（`OpenWheel`），不新增按键绑定；`ovr-mock-plugin` 用 R/Alt 键模拟同一状态；
- 滑条模式已取消，不再实现滑条高亮/震动切换逻辑。

## 5. vrc-translate 接入通用 overlay 与强依赖 vrc-panel

### 5.1 迁移内容

- `ovrt_engine` 移除 OpenVR 加载/初始化、`ovrt_overlay.cpp`、D3D11/GDI 绘制与 OpenVR 头文件依赖；
- 增加状态/视图回调 C ABI（如 `ovrt_engine_set_view_callback`），在转写/翻译状态或历史变化时节流通知插件；
- `vrc-translate` 插件在 `onEnable` 向 vrc-panel 注册 `vrc-translate.main` surface：
  - 传入翻译用 RML/RCSS 文档（View）；
  - 通过 `overlaySetViewModel` 推送原文/译文/状态/历史行（ViewModel，遵循 MVVM）；
  - 位置/距离/缩放/透明度通过 surface transform 下发；
  - 需要交互时注册 action 处理。
- `TranslationSettings` 删除 `openvrDll`、`overlayOffsetX/Y/Distance/Scale/Opacity`、`oscHost/oscPort`；保留业务开关（系统/麦克风采集、目标语言、是否输出聊天框等）。

### 5.2 强依赖与单 exe

- `plugin.json`：`requires: ["vrc-panel"]`；
- `keelRun` 默认加载同仓 vrc-panel（`runPluginFile`），`keelPrepareRun` 依赖其 `keelPackage`；
- `OvrTranslate.exe`：`executable { include(project(":vrc-panel:keel-plugin-vrcpanel")) }`，与 console/webview 一起内嵌；不内嵌 `ovr-mock-plugin`；
- 插件代码直接使用 `context.vrcPanelPlugin`，移除可选探测与原生 UDP/OSC 回退；
- VRC Panel 主窗口不再单独弹出：单 exe 内嵌 vrc-panel 时，其配置面板仍由 Keel WebView 承载，VR 操作面板走 OpenVR overlay；若 VR 未启动/配置为桌面调试模式，则由 mock OpenVR 运行时呈现悬浮窗。

## 6. OSC 统一与路由表

- OSC 端点（`oscHost / oscPort / oscListenPort`）统一由 vrc-panel 设置控制；
- `TranslationSettings` 与 `ovrt_config` 删除 `oscHost/oscPort`，原生层删除 `OscSendChatbox` / `ovrt_osc_send_chatbox`；`vrc-translate` 只保留“是否把译文发到聊天框”的业务开关，发送固定走 `vrcPanelPlugin.sendChatbox`；
- `VrcPanelSettings` 新增 `oscRoutes: List<VrcPanelOscRoute>`：

```kotlin
@Serializable
data class VrcPanelOscRoute(
    val id: String,
    val name: String = "",
    val enabled: Boolean = true,
    val direction: String = "outbound", // outbound / inbound
    val addressPrefix: String = "",     // 空=全部；或 /chatbox/、/avatar/parameters/
    val host: String = "127.0.0.1",
    val port: Int = 9001,
)
```

- `OscService.sendBatch` 扩展为多目标发送：每条消息发往 VRChat 主目标 + 所有匹配地址前缀且启用的 outbound 路由；主目标失败按现有逻辑报错，路由失败记录状态不阻断主发送；
- `sendOscMessages` / `sendChatbox` 自动经过路由表；
- 第二期可实现 inbound 转发：接收循环把原始 UDP 包按前缀转发到 inbound 路由，注意防环（不回本机监听端口、同一包只转一次）；
- vrc-panel 配置面板增加路由表编辑区域，保存后热更新或重启 `OscService`。

## 7. 上游 HTTP 需求

`vrc-panel` 的 VRChat API/Pipeline 与 `vrc-translate` 的 LLM 请求/模型下载对应的 `ctx.http` 能力需求已单独提交到 keel 仓库：`keel/doc/出站HTTP-代理与原始WebSocket-API需求.md`。上游落地前，两者暂保留现有 WinHTTP 实现。

## 8. 调试模拟器 `ovr-mock-plugin`

### 8.1 目标与约束

- 无 VR 设备时调试 vrc-panel / vrc-translate 及后续依赖 vrc-panel overlay 抽象的插件；
- 仅作为开发环境的 `runPlugin`（本地 `runPluginFile` 或开发依赖）加载，**不进入任何对外发布的 `.keel` 依赖与单 exe 的 `executable { include(...) }`**；
- 不要求修改 SteamVR，也不依赖已安装的 OpenVR 运行时；
- 使用哪个运行时由配置决定：`runtimeMode = "vr"` 使用真实 SteamVR，`runtimeMode = "desktop"` 使用本模拟器提供的 mock OpenVR 运行时（配置位于 vrc-panel 配置面板/配置文件中）。

### 8.2 形态：最小 Mock OpenVR 运行时 DLL

`ovr-mock-plugin` 内嵌一个自己的最小 `openvr_api.dll` 实现（mock runtime）+ 桌面预览窗口 + 虚拟手柄逻辑；`runtimeMode=desktop` 时 vrc-panel 的 `vrcp_config.openvr_dll` 指向该 DLL。

选择该形态的原因：

- vrc-panel 与 vrc-translate 继续走真实的 OpenVR 调用路径（加载器检查、overlay 创建、RmlUi/DX11 纹理提交、输入 action、触觉调用），调试覆盖度高；
- vrc-panel 已删除桌面窗口后端，mock 运行时正好补上“桌面无 VR 时查看与操作悬浮窗”的能力；
- mock 代码不进入 vrc-panel 正式 `.keel` 或单 exe；
- 只需要实现项目实际用到的 OpenVR 子集，不追求完整运行时。

需要覆盖的 OpenVR 子集：

- 导出符号：`VR_IsRuntimeInstalled`、`VR_IsHmdPresent`、`VR_InitInternal2`、`VR_ShutdownInternal`、`VR_GetGenericInterface`、`VR_GetVRInitErrorAsEnglishDescription`；
- `IVRSystem`：`GetDeviceToAbsoluteTrackingPose`、`GetTrackedDeviceIndexForControllerRole`、`PollNextEvent`、`TriggerHapticPulse` 等；
- `IVROverlay`：`CreateOverlay`、`DestroyOverlay`、`FindOverlay`、`SetOverlayTexture`、`SetOverlayWidthInMeters`、`SetOverlayAlpha`、`SetOverlayTransformAbsolute`、`SetOverlayTransformTrackedDeviceRelative`、`ShowOverlay`、`HideOverlay`、`SetOverlayInputMethod`、`SetOverlayFlag`、`PollNextOverlayEvent`、`GetOverlayErrorNameFromEnum` 等；
- `IVRInput`（轮盘动作）：`SetActionManifestPath`、`GetActionSetHandle`、`GetActionHandle`、`UpdateActionState`、`GetDigitalActionData`、`GetAnalogActionData`（如需）等；
- 接口版本号与仓库内 `openvr.h` 保持一致；未知接口/方法返回安全错误值。

预览窗口：

- 普通桌面 Win32 窗口接收并显示当前可见 overlay 纹理（按宽高比缩放显示），用于查看 panel / wheel / translate 等 surface；
- 忽略真实 HMD 位姿，按 overlay 的宽度/透明度近似展示；多个 overlay 按创建顺序/层级显示或通过热键切换；
- 状态栏/标题显示虚拟手柄状态（X 键、位移归一化值、当前高亮/选中、触觉指示）；
- 支持截图或保存最新纹理用于回归调试（复用 `overlay-*-preview.bmp` 思路）。

### 8.3 默认键鼠操作（FPS 风格）

- **按住 R 或 Alt**：模拟左手柄 X 键按下；
  - 主轮盘：展开并按住选择；鼠标相对移动模拟手柄在空间中移动（从按下点开始的相对位移，按可配置灵敏度映射到米，例如 512px 对应 0.30m 或按轮盘最大半径调校）；
  - 松开 R/Alt：模拟 X 抬起（主轮盘叶子执行/群组进入粘滞子轮盘）；
  - 子轮盘 active 时：**点按 R 或 Alt**（按下后松开）模拟按钮点按确认；
  - 鼠标在按住期间捕获并隐藏光标（FPS 风格），松开恢复；Esc 或右键取消当前轮盘/子轮盘；
- **指针/触摸模式**：
  - 鼠标绝对位置映射到目标 surface 的归一化坐标；
  - 鼠标左键按下/松开模拟触摸按下/抬起/点击；按住拖动模拟触摸拖动；
  - R/Alt 仍模拟手柄 X 键，不依赖 SteamVR 指针；
- **触觉反馈**：mock runtime 收到 `TriggerHapticPulse` 时在预览窗口状态栏闪烁/打印日志，便于验证输入反馈；
- **热键说明**：预览窗口或插件面板显示默认键位，敏感度可配置（配置文件或设置项）。

### 8.4 插件结构与加载方式

建议目录（具体命名可按系列约定调整）：

```text
ovr-mock-plugin/                      # 开发调试用 Keel 插件（不发布/不进 exe）
├── native/                           # mock openvr_api.dll（OpenVR ABI 子集 + 预览窗口 + 键鼠虚拟手柄）
├── keel-plugin-ovr-mock/             # Keel 插件：物化 mock DLL，暴露运行时路径/状态
└── README.md
```

- 插件 `onEnable` 把 `openvr_api.dll` 物化到缓存目录，并通过可选 `@PublicApi`（或开发配置）提供路径与状态；
- vrc-panel / vrc-translate 开发构建在 `keelRun` 中通过 `runPluginFile` 加载 `ovr-mock-plugin`；是否使用它由 vrc-panel 的 `runtimeMode` 配置决定（`vr` 时真实 SteamVR，`desktop` 时 mock 运行时），`executable { include(...) }` 不包含它；
- 发行 exe 未加载 mock 插件时，`runtimeMode=desktop` 应在配置面板/日志中明确提示“桌面调试模式需要 ovr-mock-plugin”。

### 8.5 分阶段实施

1. **Phase 1**：mock OpenVR DLL 最小版 + 桌面预览窗口 + R/Alt 与鼠标相对位移；覆盖 panel/wheel 现有流程；
2. **Phase 2**：支持多 overlay surface（翻译悬浮窗）、粘滞子轮盘、触觉回显、`runtimeMode` 配置切换；
3. **Phase 3**：指针/触摸模式、`simulateTouch`、穿透测试、灵敏度配置与脚本化输入（可选）。

验收：

- `runtimeMode=vr` 时有 SteamVR 走真实 OpenVR；无 SteamVR 时配置面板显示错误，不自动回退桌面窗口；
- `runtimeMode=desktop` 且加载 `ovr-mock-plugin` 时，桌面预览窗口显示 vrc-panel 悬浮窗与轮盘；
- 按住 R/Alt + 鼠标移动可选区并触发动作（静音、预设等），松手进入子轮盘，点按 R/Alt 确认；
- `vrc-translate` 翻译悬浮窗通过同一 mock 后端渲染并可被键鼠操作；
- 不加载 mock 插件时正式产物与现有行为一致。

## 9. 实施顺序与验收

1. **D + E 收口**：`requires=["vrc-panel"]`、单 exe 内嵌、移除 translate 自身 OSC 设置与原生回退；vrc-panel OSC 路由表与配置 UI；同时删除 vrc-panel 桌面窗口模式/displayMode 相关设置与代码，统一 OpenVR 后端。
2. **ovr-mock-plugin Phase 1**：先解决无 VR 调试轮盘与面板；由 `runtimeMode` 配置切换。
3. **输入抽象与轮盘重构**：`OverlayInputRouter` + `WheelItem` 树，粘滞子轮盘 + 点按确认。
4. **vrc-panel 通用 overlay surface（MVVM）**：RML/RCSS View、ViewModel 标量+行列表绑定、resize/transform/可见性、action/pointer 事件、预览导出；vrc-translate 接入并删除自身 OpenVR 实现。
5. **底层能力补齐**：手动契约的原始指针会话、pointer/touch 模式、触摸模拟、穿透、可选 SteamVR 指针模式。

## 10. 实施时待细化项

- 子轮盘项数上限与过密时的排版策略（子项较多时如何缩小字体/半径）。
- 通用行列表字段集合（首版可先覆盖翻译历史与轮盘/面板常见字段，按插件需求扩展）。
- mock 预览窗口对多个 overlay 的布局策略（平铺、当前显示、热键切换）。
