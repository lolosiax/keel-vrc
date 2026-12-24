package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** 控制面板展示的运行快照。 */
@Serializable
data class VrcftSnapshot(
    val enabled: Boolean = false,
    /** VRC Panel 的 @PublicApi 是否可用（vrc-panel 未启用时为 false）。 */
    val panelAvailable: Boolean = false,
    /** 当前 VRChat 模型 id（来自 VRC Panel 的 `/avatar/change`）。 */
    val avatarId: String = "",
    val status: String = "",
    val lastError: String = "",
    /** 内嵌 VRCFaceTracking 进程是否在运行。 */
    val runtimeRunning: Boolean = false,
    /** 内嵌 VRCFaceTracking 进程 PID（未运行时为 0）。 */
    val runtimePid: Int = 0,
    /** VRCFT OSC 接收端口是否已成功监听。 */
    val listening: Boolean = false,
    /** 实际监听的 UDP 端口（由插件自动分配）。 */
    val listenPort: Int = 0,
    /** 启动以来收到的数据包数（含 bundle 与单条消息）。 */
    val packetsReceived: Long = 0,
    /** 距离上一个数据包的毫秒数；-1 表示尚未收到任何数据。 */
    val lastPacketAgeMs: Long = -1,
    /** 已见过的不同参数数量。 */
    val parameterCount: Int = 0,
    /** 已解析的参数消息总数。 */
    val parametersReceived: Long = 0,
    /** 已经由 VRC Panel OSC 通道成功发出的参数消息总数。 */
    val parametersForwarded: Long = 0,
    /** 最近更新的参数摘要（形如 `EyeLidLeft=0.42`），最新的在最后。 */
    val recentParameters: List<String> = emptyList(),
)
