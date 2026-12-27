package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 轮盘主项的外层子菜单项。
 *
 * [offset] 为相对主项正对槽位的外层槽位偏移：0 = 正对默认动作，±1..±7 两侧，±8 对面。
 * [kind] 0 = 单次点击（松开执行并立即关闭轮盘），1 = 多次点击（松开触发并保持打开）。
 * 默认 [action] = `wheel-entry` 时，选中会通过 `vrc-panel/wheel-event` 把 [arg] 作为 key 回传给插件。
 */
@PublicApi
@Serializable
data class VrcPanelWheelChild(
    val offset: Int,
    val label: String,
    val description: String = "",
    val icon: String = "",
    val action: String = "wheel-entry",
    val arg: String = "",
    val kind: Int = 0,
)
