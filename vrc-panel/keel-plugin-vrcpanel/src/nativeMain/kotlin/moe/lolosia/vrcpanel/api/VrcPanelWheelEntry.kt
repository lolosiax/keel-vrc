package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 下游插件注册到 VRC Panel 轮盘注册表的菜单项。
 *
 * [key] 必须以「插件 id.名称」命名（如 `vrc-vrcft.toggle`）；选中时 VRC Panel 按第一个点号前的前缀
 * 把 [VrcPanelWheelEvent] 经 Messenger channel `vrc-panel/wheel-event` 回传给所属插件。
 * 同一个 [key] 重复注册视为更新（用于同步开关状态标签）；注册项默认不占轮盘扇区，
 * 由用户在 VRC Panel 设置里勾选排布后显示在空闲扇区。
 *
 * @property description 轮盘扇区里的描述文本（留空不显示）
 * @property icon 图标名（bootstrap-icon 名或内置图标名，如 `bi-mic-mute`）或 32 位 TGA 绝对路径
 * @property order 建议排序值，数值小的优先排布；相同值按注册顺序
 */
@PublicApi
@Serializable
data class VrcPanelWheelEntry(
    val key: String,
    val label: String,
    val action: String = "invoke",
    val arg: String = "",
    val description: String = "",
    val icon: String = "",
    val order: Int = 100,
)
