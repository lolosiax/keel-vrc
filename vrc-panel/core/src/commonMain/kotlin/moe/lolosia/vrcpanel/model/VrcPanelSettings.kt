package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/**
 * 持久化在 `config/plugins/vrc-panel.yaml` 的全部设置。
 *
 * @property runtimeMode 运行模式：`vr` 使用真实 SteamVR 的 openvr_api.dll；`desktop` 使用 ovr-mock-plugin 的 mock 运行时
 * @property overlayEnabled 是否显示旧版 HMD 跟随只读悬浮窗；默认关闭，主菜单改用 SteamVR Dashboard 世界内窗口
 * @property fontPath 自定义字体文件路径；留空自动查找系统 CJK 字体
 * @property oscHost VRChat OSC 目标地址（VRChat 默认监听 9000）
 * @property oscPort VRChat OSC 输入端口
 * @property oscListenPort VRChat OSC 出站（回显）端口
 * @property proxyHost API / Pipeline 使用的 HTTP 代理主机
 * @property proxyPort 代理端口；<=0 表示直连（可能走 IPv6），默认填本机 IPv4 系统代理端口
 * @property autoReplayPreset 收到 `/avatar/change` 后自动重放该模型上次使用的预设
 * @property overlayOffsetX 悬浮窗在头显坐标系中的左右偏移（米，正数向右）
 * @property overlayOffsetY 悬浮窗在头显坐标系中的上下偏移（米，正数向上）
 * @property overlayDistance 悬浮窗到头显的距离（米）
 * @property overlayScale 悬浮窗缩放倍率（1.0 = 基准尺寸）
 * @property overlayOpacity 悬浮窗整体不透明度（0.1 ~ 1.0）
 * @property wheelEnabled OpenVR 模式下启用左 X 径向轮盘（需先在 SteamVR 中把 VRChat 的左 X 静音解绑）
 * @property dashboardView VR 悬浮窗画面来源：`webview`（默认）显示 Keel WebView 控制面板画面，`native` 使用内置 RmlUi 面板
 * @property wheelLayout 轮盘扇区里的注册表项 id 顺序（0=右，逆时针）；空列表表示按默认可见项自动排布
 * @property wheelIcons 按注册表项 id 覆盖图标：内置图标名（如 `mute` / `bi-mic-mute`）或 32 位 TGA 绝对路径
 * @property wheelBoundaryStrength 主菜单 / 子菜单边界坡强度倍率（1 = 无坡，越大跨层越费力；临时调试项）
 * @property oscRoutes OSC 转发路由表
 */
@Serializable
data class VrcPanelSettings(
    val runtimeMode: String = "vr",
    val overlayEnabled: Boolean = false,
    val wheelEnabled: Boolean = true,
    val dashboardView: String = "webview",
    val wheelLayout: List<String> = emptyList(),
    val wheelIcons: Map<String, String> = emptyMap(),
    val wheelBoundaryStrength: Int = 8,
    val fontPath: String = "",
    val oscHost: String = "127.0.0.1",
    val oscPort: Int = 9000,
    val oscListenPort: Int = 9001,
    val proxyHost: String = "127.0.0.1",
    val proxyPort: Int = 7890,
    val autoReplayPreset: Boolean = true,
    val overlayOffsetX: Double = 0.0,
    val overlayOffsetY: Double = -0.29,
    val overlayDistance: Double = 1.35,
    val overlayScale: Double = 1.0,
    val overlayOpacity: Double = 0.85,
    val oscRoutes: List<VrcPanelOscRoute> = emptyList(),
)
