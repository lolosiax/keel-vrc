package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 插件推送给悬浮 surface 的完整 ViewModel 快照。
 *
 * [scalars] 支持固定变量：`title`、`subtitle`、`status`、`source`、`target`、`original`、`translated`、
 * `previous`、`note`、`error`，以及布尔变量 `hasError`、`hasContent`、`hasPrevious`、`rowsEmpty`
 * （布尔缺省时按字符串变量自动推导）。[rows] 绑定到 RML 变量 `rows`。
 */
@PublicApi
@Serializable
data class VrcPanelOverlayViewModel(
    val key: String,
    val scalars: Map<String, String> = emptyMap(),
    val rows: List<VrcPanelOverlayRow> = emptyList(),
    val revision: Long = 0,
)
