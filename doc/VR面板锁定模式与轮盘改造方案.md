# VR 面板锁定模式、WebView 布局接管与轮盘改造方案

> 状态：进行中（Phase 3 轮盘注册表 / 视觉 / 主菜单 / WebView 路由已实施；Phase 1、2 锁定会话与布局接管待实施）
> 日期：2026-12-26
> 关联：`vrc-panel`、`vrc-vrcft`、`vrc-translate`、`ovr-mock-plugin`、上游 `E:\Dev\Kotlin\keel\keel-plugin-webview`
> 参考设计：
> - `E:\Dev\Trae\lolosia\web\src\modules\site\pages\LandingPosterPage.vue`
> - `E:\Dev\Trae\lolosia\web\src\modules\site\styles\home-tokens.scss`
> - `E:\Dev\Trae\lolosia-live\web\index.html`

## 0. 背景与目标

当前状态与问题：

- 功能分散在 Keel WebView 控制面板（各插件 Compose wasm 页面）与 VR 悬浮窗（RmlUi 面板、轮盘、插件 surface），开关功能需要在桌面与 VR 之间切换。
- 已有初步方案：VR 悬浮窗默认镜像 Keel WebView 画面，把 OpenVR 鼠标/滚轮经 CDP 注入 WebView（已实现原型）。但桌面与 VR 同时操作同一份 WebView 会互相干扰，需要明确的“谁在用、谁锁定”模型。
- VR 内面板当前始终跟随头显摆在面前、没有锁定到世界位置，长时间遮挡视野；轮盘也没有打开主菜单的入口。
- 轮盘现在的按钮大多是“假”的/占位性质，功能项与实际插件页面没有形成统一入口。
- 轮盘 UI 只有深色大绿块和文字，缺少图标、层级、光影与风格；需要参考站点的薰衣草/玻璃/海报风视觉体系重做。
- 不同模式下（PC 桌面、VR、轮盘唤出）需要不同的主题、排版和路由入口，因此需要 `keel-webview` 支持壳布局/主题可插拔，由 `vrc-panel` 接管。

目标：

1. 建立 **PC / VR 互斥使用模型**：VR 激活时桌面 WebView 锁定为锁屏；桌面点击任意位置解锁后，VR 取消显示并进入非激活状态。
2. 锁屏显示内容由 `vrc-panel` 决定。
3. `keel-webview` 拆分“核心机制”与“可替换壳布局/主题”，`vrc-panel` 可按 PC / VR / 轮盘模式提供布局 profile 和路由入口。
4. 重做轮盘功能结构与视觉：保留右侧静音；其余入口收敛为「主菜单、社交、实时翻译、面捕设置、服装设置」，空余扇区留白待扩展。
5. VR 主菜单面板改为可召唤、非永久跟随遮挡的展示方式（具体定位与唤出方式见第 4 节）。
6. 补充 `keel-webview` 呈现会话/锁定/路由协议，以及页面侧呈现上下文（模式、主题 token、deep-link）。

## 1. 核心交互模型：VR 激活与桌面锁屏

### 1.1 状态定义

| 状态 | 桌面 WebView | VR 面板 | 输入归属 |
| --- | --- | --- | --- |
| `desktop`（默认） | 正常显示 PC 布局页面 | 不显示 / 非激活 | 桌面键鼠 → WebView 页面 |
| `vr-active` | 显示由 `vrc-panel` 提供的锁屏（“点击任意位置解锁”） | 激活并显示 VR 布局页面 | VR 激光指针 → WebView 页面；桌面输入只用于解锁 |
| `vr-inactive` | 正常 PC 布局 | 隐藏 / 取消显示 | 桌面键鼠 |

说明：

- VR 激活可以由以下入口触发：轮盘「主菜单」、SteamVR Dashboard → Add-ons → VRC Panel、其他显式“在 VR 中打开”入口。
- 进入 `vr-active` 后，桌面主 WebView 继续渲染 VR 布局页面（供镜像到 VR 悬浮窗读取），但其上覆盖锁屏视图，桌面键鼠只作用于锁屏。
- 桌面在锁屏上点击任意位置（或任意键，建议 Esc 也可解锁）→ 解锁：锁屏消失，WebView 切回 PC 布局；同时通知 `vrc-panel` 取消 VR 显示，VR 面板隐藏/进入非激活状态。
- 反向关闭：VR 侧主动关闭面板、SteamVR 退出、头显断开或会话结束时，`vrc-panel` 通知 `keel-webview` 解除锁定并回到 `desktop`，避免桌面停留在无法操作的锁屏。
- 锁屏不是“暂停”页面：页面状态与 iframe 保持，只是桌面不可交互；VR 侧仍正常操作同一份页面。

### 1.2 锁屏显示与 VR 画面的隔离（关键实现点）

现状与目标：真正的交互画面在 VR 端，桌面 WebView 仍留在原地但只显示锁屏；VR 端分辨率与桌面窗口尺寸**不一定一致**，不能假设二者共用同一个视口/截图。

技术方向（已确认）：

- 评估并使用 `CoreWebView2CompositionController`（windowless/composition 渲染），把真正的 Web UI 渲染目标与桌面窗口解耦，供 VR 镜像按独立分辨率取帧；桌面窗口继续存在，只承载锁屏。
- 若 CompositionController 无法直接导出可提交给 OpenVR 的 D3D 纹理，则采用等价的**双视图/双控制器**方案：
  1. **VR 主视图**：独立分辨率的交互页面（布局 profile = VR），是 VR 镜像的唯一来源，尺寸可按视频设置动态调整；
  2. **桌面锁屏视图**：原桌面窗口位置显示锁屏，消费桌面输入，发出 `unlock`。
- 锁屏视图内容（标题、插画/图标、状态、提示文案、主题 token、可选自定义 HTML/CSS）由 `vrc-panel` 提供；`vrc-panel` 未提供时由 `keel-webview` 提供默认锁屏。
- 锁屏视图需要吞掉点击/键盘/滚轮；**任意鼠标点击或任意键盘按键**都触发解锁且不穿透到下层页面。
- 解锁后锁屏视图隐藏/切回桌面布局并通知 `vrc-panel`；VR 会话取消显示并进入非激活。
- 桌面锁屏与 VR 主视图不要共享同一个 `CapturePreview` 输出：锁屏层绝不能出现在 VR 画面中。

### 1.3 锁屏内容（由 vrc-panel 决定）

`vrc-panel` 提供的锁屏至少可包含：

- 品牌/当前用户/当前模型与在线状态摘要；
- 当前 VR 会话状态（如正在使用哪个页面/插件、是否已连接 SteamVR）；
- 主提示：`VRC Panel 正在 VR 中使用`、`点击任意位置返回桌面控制`；
- 可选：当前可用的 VR 轮盘/返回提示、断开连接/异常时的降级文案；
- 视觉沿用薰衣草玻璃风（见第 5 节），与轮盘形成统一体系。

契约上 `vrc-panel` 提供锁屏资源与动态数据（模式、路由、连接状态），`keel-webview` 只负责展示、输入拦截与解锁握手。

### 1.4 触发与模式优先级

已确认：

- `vrc-panel` 作为模式决策方，`keel-webview` 作为状态执行方。
- `vrc-panel` 检测/接收事件：轮盘主菜单、SteamVR 面板打开、桌面锁屏解锁、SteamVR/头显断开、桌面 WebView 重新获得交互。
- 规则：`vr-active` 优先于 `desktop`；**鼠标点击或任意键盘按键**立即解锁并让 VR 进入非激活。
- 切换模式时**不重载 iframe**，只切换壳布局 profile + 锁屏视图；保留每模式路由与返回栈（详见第 2 节）。
- VR 端分辨率独立于桌面窗口：`presentation` 上下文需携带 VR 目标分辨率/宽高比，布局与视频设置随时可调。

## 2. keel-webview 壳布局/主题可插拔方案

### 2.1 分层

当前 `keel-webview` 把机制和呈现混在 `shell/index.html`、`shell/shell.css`、`shell/shell.js` 中，需要拆成：

- **核心机制（可复用、不可替换）**
  - WebView2 窗口/视图生命周期、资源虚拟主机；
  - 页面注册表、iframe 池与状态保持；
  - 外层信封与 RPC 多路复用（`pending`、`reply`、`shell.ready`、`shell.pages`、`shell.exit`）；
  - 路由状态：`activeRoute`、各模式返回栈、deep-link 参数；
  - 呈现会话与锁定状态：`desktop` / `vr-active`、锁屏视图、模式切换；
  - 呈现上下文：当前模式、主题 token、视口/镜像目标尺寸。
- **壳布局 Provider（可插拔，默认内置）**
  - 默认 Provider：现有侧边栏 + 顶栏布局与深色主题（向后兼容兜底）；
  - `vrc-panel` Provider：提供 PC / VR / 锁屏布局 profile、主题 token、导航与入口渲染、轮盘入口到页面的导航映射；
  - Provider 只渲染壳（导航、标题栏、页面容器摆位、主题、过渡），不创建页面 iframe、不自行处理 RPC。
- **页面（插件 Compose wasm，机制不变）**
  - 仍通过 iframe 加载 `https://keel.local/ui/<plugin>/...`，RPC 仍走原有外层信封；
  - 可选接入“呈现上下文”，响应模式与 theme token 调整自身 MaterialTheme/布局。

### 2.2 Provider 接口概念

核心向 Provider 暴露最小契约（具体命名实现时确定）：

- 读取：`getPages()`、`getActiveRoute()`、`getPresentation()`（模式/主题/视口）、`getLockState()`
- 操作：`navigate({ pluginId, pageId, params, mode })`、`setProfile(...)`、`notifyUnlocked()`、`showLock(params)`
- 事件：`routechange`、`pageschanged`、`presentationchange`、`lock/unlock`
- 核心提供由自己管理的页面挂载点，Provider 仅摆放/显隐；页面 iframe、RPC、资源映射始终归核心。

Provider 资源随插件包提供（如插件资源内的 `layout/` 目录，由核心读入内存表，不落盘）；Provider 运行在 `keel.local` 壳页面上下文内，视为受信插件；加载失败/停用自动回退默认 Provider。

### 2.3 路由管理

路由唯一真源放在 `keel-webview` 核心：

- 路由模型：`{ pluginId, pageId, params, mode }`，例如 `vrc-panel/main?tab=outfits`、`vrc-translate/main?focus=model`。
- `vrc-panel` 负责决策（轮盘项 → 目标路由），调用 `navigate`；核心校验页面存在、切 iframe、维护每模式返回栈，并把路由参数发给页面。
- Provider 决定该路由的外观（侧栏、单页全屏、轮盘精简壳等），不改变 iframe 身份与缓存。
- 需要保留当前行为：iframe 按页面常驻，切路由仅切显隐，不重载 Compose wasm。
- 轮盘选中的目标路由应支持直达具体插件页面/功能锚点：如「社交」→ `vrc-panel/main?tab=friends`，「服装设置」→ `vrc-panel/main?tab=outfits`，「实时翻译」→ `vrc-translate/main`，「面捕设置」→ `vrc-vrcft/main?page=settings`。

### 2.4 页面内部主题/模式适配

仅替换外壳改不了 Compose 页面内部配色和排版。需要：

- `keel-webview` 核心在路由/模式变化时向 iframe 广播 `presentation` 消息（模式、theme token、密度、字号、是否激光指针/触摸、路由参数）；
- `keel-ui` 的 wasm 客户端统一接收并提供给页面，页面自愿接入（不接入的页面保持原样）；
- `vrc-panel` / `vrc-vrcft` / `vrc-translate` 页面逐步适配 VR 大字号/大热区/低密度与 deep-link 初始页面。

## 3. 轮盘功能改造

### 3.1 扇区定义

沿用 8 扇区几何（0=右，逆时针每 45° 一个）。默认注册表顺序（未排满时自动排入空位；用户可在配置中增删/排序/选择显示项）：

| 扇区 | 方位 | 标签 | 行为 | 备注 |
| --- | --- | --- | --- | --- |
| 0 | 右 | 静音 | 保留现有 OSC 静音逻辑 | 固定保留（默认项） |
| 1 | 右上 | 主菜单 | 打开 SteamVR 世界内主菜单（active 窗口，走 SteamVR 激光指针） | 新增 |
| 2 | 上 | 社交 | 路由到 VRC Panel 好友/社交页 | 新增入口 |
| 3 | 左上 | 实时翻译 | 路由到 `vrc-translate/main` | 新增入口 |
| 4 | 左 | 面捕设置 | 路由到 `vrc-vrcft/main` 设置页 | 新增入口 |
| 5 | 左下 | 服装设置 | 路由到 VRC Panel 换装预设页 | 新增入口 |
| 6 | 下 | （留空） | 不显示/不可选/不触发高亮与触觉 | 自动排布留空 |
| 7 | 右下 | （留空） | 不显示/不可选/不触发高亮与触觉 | 自动排布留空 |

> 顺序与方位可按配置调整；核心是右侧静音保留，其余默认收敛为 5 个功能入口 + 自动保留的空位。

### 3.2 行为与注册表约定

- **注册表机制**：轮盘项来自注册表（内置项 + 插件注册项），每项至少包含：
  - `id` / 所属插件、排序与启用状态；
  - 图标：自定义图标资源或 `bootstrap-icon` 名称（内置 `bi-mic-mute` / `bi-grid` / `bi-people` / `bi-translate` / `bi-emoji-smile` / `bi-bag`，已提供同名 `.tga`；也可在设置里覆盖为图标名或 32 位 TGA 路径）；
  - 标签 + 一段描述文本；
  - 动作：内置动作（静音）、路由目标（插件页面 + 参数）或插件回调；
  - 预留扩展：自定义绘制入口（由插件自行接管绘制，后续实现）。
- **自动排布 + 用户配置**：未排满时按默认顺序/优先级自动塞入空位；设置中保存用户排布 `wheelLayout`（顺序、启用/隐藏、选中显示项）与 `wheelIcons`（按项覆盖图标），保存后立即推给轮盘，不重启引擎。
- 除静音外，其余功能项不再直接执行 RmlUi 本地假动作，而是走路由（当前实现为 `webview.command` → 壳 `shell.navigate`）+ `ShowDashboard`；`主菜单` 额外负责激活 VR 会话与 `vr-active` 布局（VR 会话上下线联动待 Phase 1/2）。
- 空扇区不参与高亮/确认/震动，视觉上留白；后续新增只需补注册表项。
- 原轮盘里「预设 1/2、换装群组、刷新、扩展群组」等旧项/旧假动作本轮移除；原下游 `registerWheelEntry` 改为注册表来源之一（可带描述/图标/顺序，默认不占用扇区，由用户在设置里勾选显示），选中仍经 `vrc-panel/wheel-event` 回传。
- 轮盘选中某个入口后进入对应页面/主菜单，后续与 `vr-active` 状态、桌面锁屏联动。

## 4. VR 主菜单面板显示方式

已确认：

- 主菜单是 **SteamVR 激光指针操作的 active 窗口**，落在世界里、会遮挡游戏画面；采用 SteamVR Dashboard/active overlay 路线（`ShowDashboard` 或等价可交互 overlay），复用 SteamVR 激光指针，不另做自绘射线（自绘指针留给后续小菜单）。
- **新主菜单取代现有 HMD 跟随只读悬浮窗**：不再保留“永久跟随头显始终遮挡”的默认 HMD 面板；`overlay_enabled` 相关旧悬浮窗退出默认路径/由主菜单取代。
- 以后 HMD 跟随类只保留“功能很少的临时小菜单”，这类小菜单才适合自绘指针（后续阶段）。
- 轮盘「主菜单」入口负责打开/召回主菜单并激活 VR 会话（`vr-active`）。
- 关闭/隐藏主菜单（手柄返回/关闭按钮/再次选主菜单等）后 VR 面板进入非激活，桌面若仍锁屏按第 1 节规则解除；SteamVR 断开/解锁也同步隐藏并释放镜像活跃状态。
- 面板关闭、SteamVR 断开、解锁返回桌面时，要同步隐藏 VR 面板并释放镜像活跃状态。
- 视频设置（VR 渲染分辨率/纹理尺寸等）像游戏画质设置一样可随时调整，不要求重启，也不要求与桌面窗口尺寸一致。

## 5. 轮盘与锁屏视觉重设计

### 5.1 参考风格分析

参考 `LandingPosterPage.vue` + `home-tokens.scss` + `lolosia-live/web/index.html`：

- 主色：薰衣草紫 / 冰蓝 / 柔粉渐变（`#cdb8ff` → `#8fb6ff` → `#ffc7ea`），白色与淡紫纸面底（`#fff9fd` / `#fff7fb` / `#f1e7fa` / `#e3d6f0`）；
- 墨色：深紫 `#2d1b3a`、辅助紫灰 `#7d6a88`、主紫 `#d2b1db` / `#a480ab`、点缀金 `#f2d7a6` / 蓝 `#7fa8e0`；
- 玻璃卡片：42%~68% 白透明底、白色描边、柔和大阴影；大圆角（18px+）；
- 排版：海报式层级——大标题/编号（01/02、斜体英文小字/眉题）、胶囊标签、细线分隔、底栏 ticker；中文与英文小写组合；
- 质感：柔光/光晕、浅色噪点/半调、渐变描边、贴纸/图标插画、微动效（淡入、位移动画、进度条）；
- 整体是明亮、轻盈、编辑感/海报感的紫白玻璃风，而不是当前轮盘的深青底 + 绿色大块纯文字。

### 5.2 轮盘改造方向

- 构图：圆形转盘，增加柔光外环/玻璃底盘/放射刻度或细弧线，中心是玻璃材质 hub（显示当前模式/选中项或品牌标志）。
- 扇区：从 148×52 的纯文字胶囊改为「图标 + 主标签 + 描述/英文小字」的玻璃卡片/花瓣；选中态使用薰衣草→冰蓝渐变填充、白色高亮描边、外发光与轻微放大/位移，未选中态低对比半透明玻璃。
- 图标：每项支持自定义图标资源或 `bootstrap-icon` 名称；默认项（静音、主菜单、社交、实时翻译、面捕设置、服装设置）使用统一线性/面性图标规范。
- 空扇区留白或极淡占位；后续可通过注册表新增。
- 子轮盘沿用同一套玻璃层叠与连线，与主轮盘层级区分；光标改为柔光圆点/彗星拖尾感。
- 动画与反馈：选中切换的柔和高亮过渡、震动保留；展开/收起淡入缩放；VR 中确保对比度与可读性（浅色玻璃下使用深紫墨色文字/图标，避免大面积纯白刺眼）。
- 实现约束：RmlUi/RCSS 能力有限（模糊/backdrop-filter/复杂阴影/渐变支持需验证），建议：
  - 用预渲染 PNG 资源（外环光晕、玻璃底盘、扇区贴图、图标集）叠加 RCSS 圆角/透明/布局/过渡；
  - 图标统一线性/面性图标规范，可离线生成 PNG 图集；
  - 保留现有 8 扇区命中几何（角度/半径/槽位映射）不变，避免改动输入状态机；只改视觉与素材；
  - 轮盘纹理尺寸可由视频设置动态调整（例如 512/768/1024，按性能与清晰度选择），不需要固定死；
  - 同步更新 `ovr-mock` 预览与 `VRCP_OVERLAY_DUMP` 导出图检查。

### 5.3 锁屏视觉

- 使用同一套紫白玻璃风：淡紫纸面渐变背景 + 柔光光斑 + 半调/细纹、玻璃状态卡、当前 VR 页面/用户的摘要、主提示按钮感区域“点击任意位置解锁”、底部细栏信息；
- 与轮盘共享 token（颜色/圆角/字体层级），让桌面锁屏、VR 面板、轮盘形成统一视觉语言；
- 内容与动态数据由 `vrc-panel` 提供，可展示当前 VR 路由/插件、登录/模型/连接状态。

## 6. 待办清单（分阶段）

### Phase 0：规范与评审

- [ ] 评审本方案，确定第 4 节主菜单交互方案 A/B 与面板定位规则。
- [ ] 确认锁屏多视图方案（secondary WebView / 原生窗口 / CDP clip）并定契约。
- [ ] 确认轮盘扇区方位表与旧扩展机制处置方式。

### Phase 1：keel-webview 拆分与锁定会话

- [ ] 抽离核心机制与默认布局 Provider；现有页面加载/RPC/多页面 iframe 保持行为不变。
- [ ] 评估并接入 `CoreWebView2CompositionController`（VR 独立渲染目标）；必要时用双控制器/离屏渲染等价实现，保证锁屏不进入 VR 画面且分辨率独立。
- [ ] 增加呈现会话状态（`desktop` / `vr-active`）、锁屏视图、解锁事件与输入吞掉逻辑（鼠标点击或任意键盘按键解锁）。
- [ ] 增加路由存储/`navigate`/每模式返回栈/deep-link 参数与 `presentation` 广播（含 VR 目标分辨率）。
- [ ] 增加 Provider 注册/切换/失败回退，支持 `vrc-panel` 资源加载。
- [ ] 为 `vrc-panel` 定义锁屏内容提供接口与默认兜底锁屏。
- [ ] VR 画面纹理/分辨率视频设置（可运行时调整）。

### Phase 2：vrc-panel 接管布局与模式

- [ ] 注册 `vrc-panel` 布局 Provider：PC / VR / 锁屏 profile 与薰衣草玻璃主题 token。
- [ ] 接入 VR 激活触发（轮盘主菜单、SteamVR Dashboard 入口）与桌面解锁握手。
- [ ] 解锁时取消 VR 显示并使 VR 面板进入非激活；反向关闭/断开时自动解除桌面锁屏。
- [ ] 路由映射：社交 / 实时翻译 / 面捕设置 / 服装设置直达对应插件页面与锚点。

### Phase 3：轮盘功能与 UI

- [x] 建立轮盘注册表模型（id/图标/描述/路由或动作）与用户配置（增删/排序/选择显示项、图标覆盖）；未排满自动排布（`VrcPanelSettings.wheelLayout/wheelIcons`、`VrcPanelWheelRegistry`、`vrcp_wheel_set_slots`）。自定义绘制回调仍预留未做。
- [x] 调整 `vrcp_panel.cpp` 根层定义：静音保留；主菜单/社交/实时翻译/面捕设置/服装设置；空位自动忽略高亮/点击/震动（已移除旧子轮盘与假动作）。
- [x] `registerWheelEntry` 改为注册表来源，扩展项带描述/图标/顺序，默认不显示由用户勾选。
- [x] 主菜单走 SteamVR active 窗口（`vrcp_engine_show_dashboard` → `IVROverlay::ShowDashboard`，复用激光指针）；`overlayEnabled` 默认改为 `false`，旧 HMD 跟随退出默认路径。
- [x] 轮盘视觉重写：薰衣草紫/冰蓝/柔粉玻璃卡片、hub、柔光外环、渐变选中态、图标 `.tga`（`native/ui/icons/`）；`wheel.rml/rcss` 已更新。纹理分辨率视频设置动态调整待做。
- [ ] 锁屏页面/主题资源实现与 vrc-panel 动态数据对接（Phase 1/2 联动）。
- [x] mock 预览与 `VRCP_OVERLAY_DUMP` 视觉核对（`overlay-wheel-preview.bmp` / `overlay-wheel-root-preview.bmp`）；真机 SteamVR 可读性与激光指针验证待用户确认。
- [x] `keel-plugin-webview` 新增 `webview.command`（`navigate`）→ 壳 `shell.navigate` 切页，轮盘路由项可直达插件页面；尚未做每模式返回栈与 deep-link 锚点。

### Phase 4：面板定位与页面适配

- [ ] 主菜单面板实现世界锁定/召唤/收起，取消永久 HMD 跟随遮挡（或明确保留开关）。
- [ ] `keel-ui` 呈现上下文接入，各插件 Compose 页支持 VR 密度/主题与 deep-link 初始页。
- [ ] 回归测试：PC 解锁/VR 激活互切、iframe 状态不丢、RPC 正常、Provider 停用回退默认壳。

## 7. 已确认决策

1. **主菜单交互**：SteamVR 激光指针 active 窗口，落在世界里并遮挡游戏；不采用自绘指针（自绘指针留给后续小菜单）。
2. **HMD 悬浮窗**：新主菜单取代现有 HMD 跟随只读悬浮窗；后续 HMD 只保留功能很少的临时小菜单，适合自绘指针。
3. **锁屏/VR 渲染隔离**：评估 `CoreWebView2CompositionController`，桌面 WebView 留在原地显示锁屏，真正画面在 VR 端且分辨率独立于桌面窗口。
4. **解锁输入**：任意鼠标点击或任意键盘按键解锁。
5. **轮盘来源**：注册表 + 未排满自动排布 + 用户配置可自由增删/排序/选择显示项。
6. **轮盘项字段**：自定义图标或 `bootstrap-icon` + 描述文本；预留插件自定义绘制入口（后续实现）。
7. **分辨率**：纹理/VR 分辨率可动态调整，提供类似游戏画质的视频设置，随时可调。

## 8. 仍需在实现中确认的细节

1. `CoreWebView2CompositionController` 取帧到 OpenVR 的具体链路（直接共享纹理 vs WGC/离屏窗口 CapturePreview），以及不同显卡/SteamVR 下的稳定性。
2. 锁屏视图资源形态：`vrc-panel` 提供 HTML/CSS 片段、第二 WebView 页面，还是原生窗口。
3. 主菜单由 SteamVR Dashboard `ShowDashboard` 承载时的世界位置记忆/重开行为，以及关闭时机。
4. 视频设置的具体选项（VR 镜像分辨率倍率/上限、轮盘纹理尺寸、镜像帧率）与默认值。
5. 轮盘项用户排布的存储结构与配置 UI 形态。
6. 旧 `registerWheelEntry` 兼容策略与下游 toggle 入口迁移到设置页的节奏。
