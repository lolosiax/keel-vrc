package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 插件注册给 vrc-panel 的通用悬浮 UI surface。
 *
 * [key] 以「插件 id.名称」命名（如 `vrc-translate.main`），事件回传时按第一个点号前的前缀路由到所属插件。
 * [rml] / [rcss] 只加载一次；后续数据更新走 [VrcPanelOverlayViewModel]。
 * [inputMode] 取 `none` / `pointer` / `touch` / `steamvr`。
 */
@PublicApi
@Serializable
data class VrcPanelOverlaySurface(
    val key: String,
    val title: String = "",
    val widthPx: Int = 640,
    val heightPx: Int = 360,
    val rml: String = "",
    val rcss: String = "",
    val visible: Boolean = true,
    val interactive: Boolean = false,
    val clickThrough: Boolean = false,
    val inputMode: String = "none",
    val transform: VrcPanelOverlayTransform = VrcPanelOverlayTransform(),
)
