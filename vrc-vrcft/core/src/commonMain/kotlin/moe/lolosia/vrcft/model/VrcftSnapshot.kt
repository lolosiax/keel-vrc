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
)
