package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 下游插件覆盖某个轮盘主项的动态展示（label/description/icon）并注册它的外层子菜单。
 *
 * [id] 对应轮盘注册表项 id（如 `vrc-translate.open`）；未提供的字段保持注册表默认值。
 */
@PublicApi
@Serializable
data class VrcPanelWheelMenu(
    val id: String,
    val label: String = "",
    val description: String = "",
    val icon: String = "",
    val children: List<VrcPanelWheelChild> = emptyList(),
)
