package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** VRC Panel 轮盘扩展项被选中后回传给所属插件的事件（Messenger channel `vrc-panel/wheel-event`，JSON 载荷）。 */
@PublicApi
@Serializable
data class VrcPanelWheelEvent(
    val key: String = "",
    val action: String = "",
    val arg: String = "",
)
