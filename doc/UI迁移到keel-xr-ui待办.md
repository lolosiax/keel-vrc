# UI 迁移到 keel-xr-ui 待办与控件缺口

> 最后更新：2026-12-27
> 状态：**上游 `keel-xr` 已发布两份新版本：fe6f732（桌面宿主 `keel-plugin-xr-desktop`、外部窗口持久化与控件补齐）与 a293876（`Image` 节点 / KXDL v2 图片资源，复用 keel-image 解码）；本仓阶段 2 首轮迁移已落地（三个插件桌面页面、VR 外部窗口与 vrc-vrcft 模块图片接入），待交互验收与阶段 3 旧栈清理。**
> 关联：[AGENTS.md](../AGENTS.md)、[项目记忆.md](项目记忆.md)、上游 `E:\Dev\Kotlin\keel-xr\doc\keel-xr-ui-design.md` 与 `keel-xr-window-system-design.md`。

## 0. 已确认的决策

1. **彻底弃用 `keel-plugin-webview` 与 Compose wasmJs 页面**：现有 `vrc-panel` / `vrc-translate` / `vrc-vrcft` 的桌面配置面板不再扩展，全部改为 `keel-xr-ui`（Kotlin DSL + `UiRuntime` + `DisplayList`）页面；迁移完成前 `keel-plugin-webview` 只维持现状，不再新增页面或能力。
2. **主题跟随 `keel-xr-ui`**：使用 `VrcTheme` / `VrcColorSchemePresets`（Cloud Mica 浅色云母与可切换主题），删除 Compose Material 主题与旧配色；页面布局与信息结构可以沿用现有 Compose 页面（登录/2FA、状态、设置、换装预设、翻译设置与历史、VRCFT 主页/输出/模块库/设置）。
3. **桌面 + VR 分工**：
   - 桌面仍保留**主操作面板**，显示页面内容（桌面端是多插件页面导航：选择插件 → 显示该插件页面全部内容）。
   - VR 内打开的操作面板是**按插件独立的悬浮窗口**：每个插件只显示自己的页面，不显示桌面上的多插件多标签页；例如 `vrc-panel` 的窗口只显示好友位置 / 换装预设 / 自身设置，`vrc-translate` 窗口只显示翻译字幕或翻译页面，`vrc-vrcft` 窗口只显示 VRCFT 页面。
   - VR 窗口统一走 `keel-plugin-xr-ui` 的外部窗口（`KeelXrUiPlugin.registerWindow` + `WindowDeclaration` + `keel-xr/window-frame`），不再由 `vrc-panel` 自带 RmlUi 面板承载多插件页面。
4. **窗口可关闭并记忆几何**：
   - 用户可随时用窗口右上角关闭按钮关闭任意 VR 窗口（`WindowCapabilities.closable`，包括翻译字幕窗口）。
   - 关闭后记录上次关闭时的大小（逻辑尺寸/DPI/物理宽度）与位置（世界极坐标的位置、朝向/旋转、跟随/世界模式等），下次重新打开或下次启动恢复；关闭状态本身也应持久化，由用户通过轮盘/菜单重新打开，而不是强制自动弹回。
   - 当前上游 `keel-plugin-xr-ui` 明确把外部窗口持久化交给拥有者（`applyPersistedSettings` 注释「外部窗口由拥有者自己持久化」，`buildPersistedSettings` 跳过非宿主窗口），但 `WindowDeclaration` 没有初始位姿/旋转/不透明度字段，PublicApi 也没有读取/恢复几何的入口；需要上游补齐（见 §3.2）。

## 1. 现有页面与控件盘点

| 插件 | 现有页面与主要控件 | 当前实现 |
| --- | --- | --- |
| `vrc-panel` 桌面 | `login`/2FA（文本框、密码框、按钮组）、运行状态（多行标签/值、状态着色）、模型与换装（预设名称输入框、保存/应用/删除按钮、参数回显列表）、设置（单选按钮组模拟分段选择、复选框、滑块、多个数字/文本输入框、动态 OSC 路由行：4 输入框 + 2 方向按钮 + 复选框 + 删除 + 添加、恢复/保存/还原按钮） | Compose wasmJs `vrc-panel/ui/.../App.kt`（936 行） + `keel-plugin-webview` 壳 |
| `vrc-panel` VR | 通用面板（标题、账号、好友位置/换装预设两个内页标签、刷新、行卡片含标题/描述/好友列表 + 主次按钮、空态/加载态、提示与页脚）；旧轮盘、toast、HMD 只读窗 | 原生 `vrcp_engine` + RmlUi `native/ui/panel.rml` / `wheel.rml` + WebView 镜像主画面（legacy） |
| `vrc-translate` 桌面 | Header（状态点、打开终端、启停按钮）、4 个状态卡、设置面板（开关、5 个滑块、3 组 Choice 分段选择、多行文本输入框与密码输入框）、右侧实时历史记录卡（频道徽标、时间/语言、原文/译文、错误） | Compose wasmJs `vrc-translate/ui/.../App.kt`（585 行） + `keel-plugin-webview` |
| `vrc-translate` VR | 字幕悬浮窗（标题、副标题、状态、原文、译文、上一条、错误、底部统计） | 已迁移为 `keel-xr-ui` 外部窗口（`TranslationSubtitleScreen`），当前 `closable=false`，无几何持久化 |
| `vrc-vrcft` 桌面 | 左侧图标导航栏 + 标题栏；主页（模块卡片含 **base64 图片**、警告卡、OSC/模型状态卡、只读开关）、输出（复制日志按钮、等宽字体日志滚动列表）、官方模块库（工具条、左模块列表 + 右详情两栏、安装/更新/卸载/评分按钮、5 星评分、详情字段）、追踪设置（SettingsCard 列表、开关 + 保存按钮、状态文本）；支持把 `.zip` 拖入窗口上传 | Compose wasmJs `vrc-vrcft/ui/.../`（共 11 个文件约 1700 行） + `keel-plugin-webview` |
| `vrc-vrcft` VR | 仅轮盘项，无独立页面窗口 | 本轮已迁移轮盘槽位到系统轮盘；VR 页面未做 |

所有 Compose 页面依赖的 Material3/Foundation 能力集中在：纵向滚动 `verticalScroll`、`Column`/`Row`/`Box`/`weight`、`OutlinedTextField`（含密码、单行、label）、`Button`/`OutlinedButton`、`Checkbox`/`Switch`/`Slider`、`Image`（ImageBitmap + `ContentScale.Crop`）、`Canvas` 自绘矢量图标（9 个 FluentGlyph）、等宽字体、`TextOverflow.Ellipsis`/`maxLines`、文字居中、剪贴板、拖拽文件。

## 2. 目标架构

- **页面只写一份**：每个插件在 `keel-xr-ui` commonMain 定义自己的 `UiScreen` / ViewModel 与状态刷新，桌面主面板与 VR 窗口复用同一份页面构建代码，主题统一取 `VrcTheme`。
- **桌面主面板宿主**：需要一个「桌面端 Keel 插件/宿主」加载各插件 `@UiApi` 页面并渲染 `keel-xr-ui` DisplayList（替代 `keel-plugin-webview` 的角色）：窗口管理、鼠标/键盘/IME、滚动条、剪贴板、文件拖放、页面切换、与插件通信。建议上游在 `keel-xr` 提供（桌面后端 + Keel 插件壳），不要在本仓重复造第二套桌面渲染器。
- **VR 窗口**：每个插件注册自己的外部窗口，独立 key（如 `vrc-panel.main`、`vrc-translate.main`、`vrc-vrcft.main`），`ownerPluginId` 为插件 id；窗口内容由插件通过 `keel-xr/window-frame` 提交；轮盘槽位（或应用内按钮）负责打开/切到对应窗口内页；宿主负责窗口边框、关闭按钮、拖动/缩放/DPI/设置。
- **关闭与恢复**：宿主提供外部窗口几何与关闭状态的持久化/恢复；插件使用稳定 key 注册即可自动恢复上次大小/位置；插件可按需选择「首次默认打开」「用户关闭后保持关闭，由轮盘/菜单重开」，重开时沿用上次几何。

## 3. keel-xr-ui 控件与上游能力缺口

> 结论：**当前无法完成迁移**。缺口分为桌面运行时、外部窗口持久化、基础控件三类；以下条目完成前只维护现状，不改 UI 实现。

### 3.1 运行时与宿主（高优先级，阻塞全部桌面迁移）

| 缺口 | 说明 | 需要上游提供 |
| --- | --- | --- |
| 桌面窗口后端 | `keel-xr-ui` 目前只有 OpenVR 后端（`keel-xr-openvr`）与 JVM 预览工具 `keel-xr-ui-preview`，没有可供插件常驻使用的桌面窗口运行时 | `keel-xr-desktop`（Win32 + D3D11/D2D/DirectWrite 执行 DisplayList）或经评审的统一桌面后端 |
| 桌面主面板宿主（替代 webview 壳） | 现有 `keel-plugin-webview` 负责打开窗口、承载插件页面、提供 WebView2；webview 废弃后没有桌面页面宿主 | 桌面主面板 Keel 插件/壳：发现插件 `@UiApi` 页面、渲染 `keel-xr-ui` 页面、多插件页面导航、窗口图标/标题/关闭、与 Keel 配置页机制兼容 |
| `@UiApi` ↔ `keel-xr-ui` 绑定桥 | 现有插件页面通过 `keel-ui` 的 `@UiApi` RPC（`VrcPanelUiApi` 等）取数据；`keel-xr-ui` 是纯 UI 核心，没有 RPC/ViewModel 桥接 | 上游提供 `keel-ui` 分发器 → 页面 ViewModel/状态绑定标准层（或明确各插件自带 ViewModel 的约定），避免同一份协议写两套 |
| 系统能力 | 桌面端缺少剪贴板、文件选择、拖放、打开外部链接、字体/等宽字体、系统 IME 与键盘快捷键 | 在桌面后端与宿主层提供并暴露给 `keel-xr-ui` / 插件 |

### 3.2 外部窗口生命周期与持久化（高优先级，阻塞「关闭并记忆」）

现状核对（`keel-plugin-xr-ui` 的 `KeelXrUiPlugin.kt`、`keel-xr-api`）：

- 外部窗口支持 `WindowCapabilities.closable` 与 `WindowEffect.Close`，关闭后 `windowManager` 删除条目、`externalWindows` 删除并注销原生窗口；`WindowEventType.CLOSED` 会携带完整 `WindowStateSnapshot` 投递给 `ownerPluginId`。
- 但 `XrUiPluginSettings.windows` 只保存宿主自己的窗口（`buildPersistedSettings` 显式跳过非宿主 `ownerPluginId`），`applyPersistedSettings` 只恢复配置里的宿主窗口。
- `WindowDeclaration` 只有 `placement`/`follow`/`logicalSizePx`/`dpi`/`widthMetersAtDpi1`/`opacity` 等默认值，没有初始世界位置（`azimuthDeg`/`radiusMeters`/`heightMeters`）、局部旋转（yaw/pitch/roll）、LOD 覆盖；PublicApi 也没有 `setWindowPose/setWindowGeometry/getWindowState` 等外部控制入口。
- `ExternalWindow` 关闭后条目从宿主移除，插件重新 `registerWindow` 只能得到宿主默认位姿（`WindowPose(radiusMeters = follow.distance)`），无法恢复上次关闭前的位置/大小。

需要上游补齐（建议由宿主统一管理，插件只需稳定 key）：

| 缺口 | 说明 |
| --- | --- |
| 外部窗口状态持久化 | `XrUiPluginSettings.windows`（或独立外部窗口 section）按 key 保存外部窗口的 `azimuth/radius/height/局部旋转/logicalWidthDp/logicalHeightDp/dpi/widthMetersAtDpi1/opacity/placement/follow/lodOverride`，以及用户是否已关闭（`closed` 标志） |
| 注册时恢复几何 | `registerWindow` / `updateWindow` 支持传入或自动恢复上次保存的完整状态；或提供 `KeelXrUiPlugin.getWindowState(key)` 与 `updateWindowGeometry(...)` PublicApi 让拥有者保存/恢复 |
| 关闭语义 | 用户点击关闭后：宿主保留几何记录并标记关闭；插件再次注册同 key 或调用「打开」PublicApi 时恢复上次大小/位置并显示；插件重启/宿主重启后不强制弹回被用户关闭的窗口 |
| 聚合/实时状态查询 | 除 `WindowEvent` 外提供 `getWindowState(key)` 或 `windowStates()`，便于插件在关闭前/周期性落盘，以及恢复时校验（`WindowEvent` 的 `state` 已含 `worldTransform`、`logicalSize`、`dpi` 等字段，可直接复用） |

备注：`vrc-panel` 的 toast 旧窗口与翻译字幕窗口都属于外部窗口；toast 若改由宿主内建提示（Snack/Notification）更合适，可一并提上游。

### 3.3 keel-xr-ui 控件/排版缺口（按现有页面逐项核对）

现状 `UiNode` 只有：`Column/Row/Box/FlowRow/Scroll/Spacer`、`Text`（单行或自动换行）、`Button/IconButton`、`TextField`（placeholder、单行、onSubmit）、`Checkbox/Switch/Slider/Chip`、`Badge/Progress/Divider/Card/ListItem`；`DrawCommand` 只有 `RoundRect/Text/Line/Circle/PushClip/PopClip`。

| 缺口 | 需要它的页面 | 说明/期望形态 |
| --- | --- | --- |
| 密码输入框 | `vrc-panel` 登录密码、`vrc-translate` API Key | `TextField` 增加 `password: Boolean`（显示掩码、可选显示切换、禁止复制） |
| 输入框标签/校验/多行 | 全部设置/登录页 | `TextField` 增加 `label`、`errorText`、`maxLength`、`multiline`（日志/URL/长路径）、数字输入模式；当前只有 placeholder |
| 文本排版增强 | 全部 | `Text` 增加 `maxLines`、`overflow`（Ellipsis）、`textAlign`（居中/右对齐）、`lineHeight`、字重/等宽字体族（日志）、可选中复制（可选）、工具提示（可选） |
| 图片与图像资源 | `vrc-vrcft` 模块卡片（base64 PNG，按比例裁剪）、可选头像 | `UiNode.Image` + 图像提供者（字节/Base64/文件路径/资源 id）、`fit`/`crop`、圆角裁剪、缓存；K/N 侧提供图像解码或由宿主解码后传入纹理/像素缓冲 |
| 矢量图标 | `vrc-vrcft` 导航/卡片/按钮图标（9 个自绘 FluentGlyph）、通用列表图标 | `Icon` 节点（内置矢量图标库扩展）或自定义 path/glyph 注册；`IconButton`/`Button`/`ListItem`/导航项支持图标参数；当前 `IconButton` 的 `glyph` 走宿主内置轮盘图标集合，未覆盖业务图标 |
| 按钮内容与列表项 | `vrc-vrcft` 复制日志等带图标的按钮；好友/预设/模块列表行带多个动作按钮 | `Button` 支持可选前导图标/自定义内容；`ListItem` 支持前导图标/头像、trailing 插槽（按钮组/开关）而不只是字符串；或确认用 Row/Column 组合即可并补齐 clickable 区域 |
| 可点击文本/行内链接 | VRCFT 警告块「前往设置 / 从官方模块库安装」、链接样式文本 | 提供 `clickable` Modifier 或 `Text(onClick=...)`/`Link` 节点（含键盘焦点/按下态） |
| 布局对齐与约束 | 全部 | `Column` 的 `horizontalAlignment`、`Box` 的 `contentAlignment`/对齐修饰符、`Row` 的 `horizontalArrangement`（SpaceBetween 等）；当前仅有 `Row.verticalCenter`；`Modifier.weight` 在 `Scroll`/`Card` 等嵌套容器中的行为需明确并补测试；两张固定宽度分栏（模块库 300dp 左栏 + 右详情）需要固定宽度/剩余宽度约束 |
| 可滚动区域与长列表 | `vrc-panel` 好友/参数、`vrc-translate` 历史、`vrc-vrcft` 日志/模块列表 | 滚动条/滚动指示；桌面鼠标滚轮/拖动与 VR 射线滚动一致；可选虚拟化列表（LazyColumn）用于 700+ 好友、长日志、翻译历史；滚动位置按 key 保持 |
| 动态表单行与重排 | `vrc-panel` OSC 路由（多输入 + 方向切换 + 启用 + 删除）、轮盘排布上移/下移 | 用现有 Row/FlowRow 组合可行，但需确认窄窗下换行/最小宽度约束；提供可复用的分组卡片/列表编辑范式与稳定 key |
| 分段选择/单选/下拉 | `vrc-panel` 运行模式、显示模式、2FA 方法按钮组；`vrc-translate` ChoiceRow；`vrc-vrcft` 页面导航 | 可用 `Chip`/`Button` 近似，但缺少 `SegmentedControl`/`RadioGroup`/`Tabs`；至少补齐 `Tabs`（页内标签）与 `NavigationRail`/侧边导航（带图标、选中态、徽标）供 VRCFT 与桌面主面板使用 |
| 进度与状态指示 | `vrc-vrcft` provisioning 进度、状态卡状态点 | 不确定进度/加载指示（spinner 或 indeterminate progress）；`Progress` 支持文本/标签；状态点可组合 Box/Circle，但建议确认 Circle/圆角装饰能力 |
| 评分/交互稀疏控件 | `vrc-vrcft` 模块详情 5 星评分 | 可为 `Text`/`IconButton` 组合，需可点击图标/文本与禁用态；或提供 `Rating` 组件 |
| 对话框/提示 | 需要确认删除预设/注销等二次确认；全局提示/toast | 模态 `AlertDialog`/确认框、窗口内提示条或宿主 Snackbar/Toast（替换 `vrc-panel` 旧 toast 与翻译窗口状态） |
| 剪贴板与拖放 | `vrc-vrcft` 复制日志、拖入 `.zip` 安装模块 | 宿主/后端提供剪贴板写入与文件拖放事件（桌面）；VR 内文件选择策略需确认（可选保留桌面端拖放，VR 内提供「从模块库安装」） |
| 主题/语义色 | 全部 | `VrcTheme` 已提供预设；需保留业务语义色（成功/错误/警告/信息）供状态卡、徽章、按钮使用；迁移时删除 Compose Material 主题 |
| 多窗口/页内路由 | `vrc-vrcft` 4 页、桌面主面板多插件导航、VR 单插件多内页 | `UiScreen` 目前是单页结构；需要标准的多页容器/导航状态、页切换动画可选、返回栈；页面标题由宿主窗口边框提供时不重复绘制 |
| 输入法/焦点细节 | 桌面与 VR 文本输入 | 已有焦点/IME 基础能力；需补齐密码框安全处理、Tab 顺序、选中/复制粘贴、粘贴长文本、输入法候选定位（桌面） |

### 3.4 已验证的现有能力（迁移时可复用）

- `UiRuntime`/`UiScope` 的 `Column/Row/Box/FlowRow/Scroll/Card`、`Text`、`Button/IconButton`、`TextField`（单行/提交）、`Checkbox/Switch/Slider/Chip`、`Badge/Progress/Divider/ListItem`。
- `VrcTheme` + 7 套配色预设与种子派生、`MicaStyle` 圆角/间距/字号常量。
- `UiRuntime` 滚动（按 key）、焦点与键盘事件、`UiLint` 检查；`DisplayListCodec` 编解码与 `keel-xr/window-frame` 外部窗口提交链路（vrc-translate 字幕窗口已跑通）。
- 宿主外部窗口注册/内容提交/输入转发/关闭（`WindowCapabilities.closable` + `WindowEvent.CLOSED`）已有基础实现；系统轮盘槽位与子菜单已接通（三个插件已迁移声明与事件）。

## 4. 本仓实施待办

### 阶段 0：冻结与准备（已完成）
- [x] 轮盘槽位、子菜单与事件迁移到 `keel-xr-ui` 系统轮盘。
- [x] 翻译字幕窗口首窗迁移到 `keel-xr-ui` 外部窗口。
- [x] 盘点并记录缺失控件/上游依赖（本文档）。
- [x] 迁移实施前：停止新增 Compose wasmJs / WebView 页面与功能；现有 webview 仅维持可运行状态。

### 阶段 1：上游补齐（已完成，上游 fe6f732 已发布 mavenLocal）
- [x] `keel-xr-ui` 桌面后端 + 桌面主面板 Keel 宿主：新增 `keel-plugin-xr-desktop`（`keel-xr-desktop`）与其 API `moe.lolosia.keel:keel-plugin-xr-desktop-api`，`DesktopHostProtocol`（`keel-xr/desktop-frame` / `desktop-input` / `desktop-page-event`）支持多插件页面导航。
- [x] 外部窗口几何/关闭状态持久化：宿主按稳定 key 自动保存/恢复 `WindowStateSnapshot` 与 `closed` 标志；新增 `isWindowClosed`/`getWindowState`/`setWindowGeometry`/`setWindowPose` 等 PublicApi。
- [x] 控件补齐：密码/多行/校验输入框、Text 排版（maxLines/overflow/对齐/等宽/链接）、`IconRegistry` 图标、`Tabs`/`SegmentedControl`/`NavigationRail`/`Rating`/`Spinner`/`Snackbar`/`AlertDialog`、`Modifier.clickable`、布局对齐/权重等；剪贴板与文件拖放由桌面宿主 API 提供。
- [x] `Image` 节点与 KXDL v2 图片资源（a293876）：`UiImageSource.Base64/Bytes/DataUri`、`imageBase64/imageBytes/imageDataUri`、`ImageFit.Cover/Contain/Fill`、`DisplayList.images`（复用 `keel-image` 解码，桌面/OpenVR/预览三后端支持绘制）。
- [x] 上游重新发布 mavenLocal 工件与宿主 `.keel`（默认关闭示例轮盘槽位、显式 runtime 配置）。
- 仍未提供（不阻塞首轮迁移）：滚动条/虚拟化长列表、桌面文件选择器、VR 内文件拖放。

### 阶段 2：迁移页面与窗口（首轮已完成）
- [x] 每个插件用 `keel-xr-ui` `UiScreen` + `UiRuntime` 直接消费现有服务/状态，桌面页面由 `keel-xr-desktop` 承载；旧 `@UiApi` 与 Compose 页面暂保留作 fallback，阶段 3 删除。
- [x] `vrc-translate`：
  - 桌面页面 `TranslationDesktopScreen`（页头、四状态卡、采集/输出与语种、LLM、ASR/运行时、实时历史两栏），去除旧悬浮窗几何参数；桌面宿主缺失时仍可用旧 webview 页面。
  - VR 字幕窗口 `closable=true`，关闭状态与几何由宿主持久化；轮盘子项新增「字幕窗口」重开；桌面「显示翻译悬浮窗」重新打开也会恢复窗口；旧 surface 在无 `keel-xr-ui` 宿主时回退。
- [x] `vrc-panel`：
  - 桌面页面 `VrcPanelDesktopScreen`：运行状态、VRChat 登录/2FA、模型与换装预设、运行/轮盘/OSC 路由/代理设置（草稿编辑、保存/还原）。
  - VR 独立窗口 `VrcPanelVrScreen`（key `vrc-panel.main`，`closable=true`，可调整大小）：内页仅好友位置/换装预设；轮盘「主菜单/社交/服装设置」经 `open-window`/`open-route` 打开并切换内页；窗口关闭后保持关闭，轮盘再次选择重开并恢复几何。
- [x] `vrc-vrcft`：
  - 桌面/VR 共用 `VrcftDesktopScreen`（左侧导航 + 主页/输出/官方模块库/追踪设置）；桌面支持 `.zip` 拖放与剪贴板复制日志，模块评分/安装/卸载/刷新、官方链接。
  - VR 独立窗口 key `vrc-vrcft.main`（`closable=true`）；轮盘切换面捕时若窗口已关闭会重开（后续可按需补独立「打开设置窗口」子项）。
  - 模块卡片已用 `imageBase64` 展示宿主导出的 base64 模块图片（名称匹配失败且单模块单图片时按顺序配对），无图片时回退图标占位。
- [x] 已用 `keelRun` 冒烟验证：三个桌面页面依次注册/选中；`vrc-panel.main`/`vrc-vrcft.main` 外部窗口注册；关闭状态持久化后重启不自动弹回；mock 轮盘选择 `vrc-panel.social` 可重开已被关闭的窗口并持久化 `closed=false`。
- [ ] 交互验收（需在可用桌面/SteamVR 环境人工核对）：桌面页面视觉布局、输入/IME/滚轮/粘贴、路径与拖动、VR 窗口边框/关闭按钮/缩放/轮盘内页切换。
- [ ] 旧设置项清理：`settings` 中 `overlayWidth/Height/offset/distance/scale/opacity/dashboardView/fontPath/wheelLayout/wheelIcons` 等字段仍被旧 RML/webview 使用，待阶段 3 一并移除。

### 阶段 3：清理旧栈（未开始，依赖单一 OpenVR 初始化者切换）
- [ ] 删除 `vrc-panel/ui`、`vrc-translate/ui`、`vrc-vrcft/ui` 的 Compose wasmJs 代码与依赖、`copyUi` 资源任务。
- [ ] 删除三个插件对 `keel-plugin-webview` 的 `runPlugin`/`include` 引用和文档/脚本中的 webview 说明；`keelRun` 默认加载 `keel-plugin-xr-desktop`。
- [ ] 删除 `vrc-panel` 的 RmlUi 面板/轮盘/通用 surface（`vrcp_engine` 的 RmlUi、`native/ui/`、`vrcp_wheel_*`、WebView 镜像主画面），迁移完 toast 到宿主提示或 `keel-xr-ui` 窗口。
- [ ] 清理 `tools/thirdparty` 中的 `rmlui` / `freetype` 条目与 CMake 依赖；更新 `THIRD-PARTY-NOTICES.md`、`AGENTS.md`、各插件 `AGENTS.md`/`README.md`、`doc/项目记忆.md`。
- [ ] 单 exe 最终内嵌 `keel-plugin-xr-desktop`，并在完成单一 OpenVR 初始化者切换后内嵌 `keel-plugin-xr-ui`；移除 `keel-plugin-webview` 依赖。

## 5. 已确认设计（原待确认项）

1. **桌面主面板形态**：桌面保留单一主面板（侧栏/页面导航列出所有插件页面，选中后显示该插件完整页面）；VR 各自独立窗口只显示本插件页面。已按此实现。
2. **窗口关闭后的重开入口**：关闭后保持关闭并持久化；通过该插件轮盘槽位或桌面主面板重新打开并恢复上次大小/位置。已按此实现（`vrc-vrcft` 当前在轮盘切换面捕时重开）。
3. **桌面主面板宿主归属**：由上游 `keel-xr` 提供 `keel-plugin-xr-desktop`，本仓不再造第二套桌面渲染器。已按此实现。
4. **VRCFT 模块库拖放**：桌面端保留 `.zip` 拖放；VR 端不做文件拖放，只保留官方模块库在线安装（本仓当前 VrcftDesktopScreen 两处复用，VR 内拖放待上游文件选择能力）。已按此实现。
