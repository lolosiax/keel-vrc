package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/**
 * 轮盘注册表快照：内置项 + 下游插件经 `registerWheelEntry` 注册的项，供设置面板自由排布与选择。
 *
 * @property items 按建议顺序排列的注册表项
 */
@Serializable
data class VrcPanelWheelRegistry(
    val items: List<Item> = emptyList(),
) {
    /**
     * @property id 注册表项唯一 id（如 `vrc-panel.mute`、`vrc-translate.toggle`）
     * @property label 轮盘主标签
     * @property description 轮盘描述文本
     * @property icon 默认图标名（内置图标集或 bootstrap-icon 名）
     * @property defaultVisible 未配置排布时是否默认显示在轮盘上
     */
    @Serializable
    data class Item(
        val id: String = "",
        val label: String = "",
        val description: String = "",
        val icon: String = "",
        val defaultVisible: Boolean = false,
    )
}
