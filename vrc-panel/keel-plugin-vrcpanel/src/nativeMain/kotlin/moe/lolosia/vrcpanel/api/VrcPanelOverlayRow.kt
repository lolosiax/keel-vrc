package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** 通用行列表项；RML 用 `data-for="row : rows"` 绑定，按钮用 `row.action` / `row.arg`。 */
@PublicApi
@Serializable
data class VrcPanelOverlayRow(
    val key: String = "",
    val title: String = "",
    val meta: String = "",
    val value: String = "",
    val state: String = "",
    val action: String = "",
    val arg: String = "",
)
