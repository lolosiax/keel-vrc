package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 下游插件注册到 VRC Panel 轮盘「扩展」扇区的菜单项。
 *
 * [key] 必须以「插件 id.名称」命名（如 `vrc-vrcft.toggle`）；选中时 VRC Panel 按第一个点号前的前缀
 * 把 [VrcPanelWheelEvent] 经 Messenger channel `vrc-panel/wheel-event` 回传给所属插件。
 * 同一个 [key] 重复注册视为更新（用于同步开关状态标签）；扩展项最多 8 个。
 */
@PublicApi
@Serializable
data class VrcPanelWheelEntry(
    val key: String,
    val label: String,
    val action: String = "invoke",
    val arg: String = "",
)
