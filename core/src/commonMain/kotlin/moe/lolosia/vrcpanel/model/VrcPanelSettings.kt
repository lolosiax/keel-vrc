package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/**
 * 持久化在 `config/plugins/vrc-panel.yaml` 的全部设置。
 *
 * @property overlayEnabled OpenVR 模式下是否显示 HMD 跟随悬浮窗（Dashboard 入口始终创建且可交互）
 * @property displayMode 呈现模式：`window` 桌面预览窗口（临时替代 OpenVR），`openvr` SteamVR 悬浮窗（后续）
 * @property windowWidth 桌面预览窗口逻辑宽度（dp）
 * @property windowHeight 桌面预览窗口逻辑高度（dp）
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
 */
@Serializable
data class VrcPanelSettings(
    val overlayEnabled: Boolean = true,
    val wheelEnabled: Boolean = true,
    val displayMode: String = "window",
    val windowWidth: Int = 1120,
    val windowHeight: Int = 760,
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
)
