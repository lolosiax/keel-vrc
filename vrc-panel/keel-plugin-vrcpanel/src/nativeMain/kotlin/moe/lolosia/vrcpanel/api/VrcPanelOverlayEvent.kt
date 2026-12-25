package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * vrc-panel 回传给 surface 所属插件的交互事件（Messenger channel `vrc-panel/overlay-event`，JSON 载荷）。
 *
 * @property type `action` / `touch` / `pointer` / `input`
 * @property key surface key
 * @property action RML `action(...)` 命令名或按键名
 * @property arg 命令参数
 * @property x 归一化 x（pointer/touch）
 * @property y 归一化 y（pointer/touch）
 * @property state touch 阶段：0=move / 1=down / 2=up；input 为按键按下状态
 */
@PublicApi
@Serializable
data class VrcPanelOverlayEvent(
    val type: String = "",
    val key: String = "",
    val action: String = "",
    val arg: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val state: Int = 0,
)
