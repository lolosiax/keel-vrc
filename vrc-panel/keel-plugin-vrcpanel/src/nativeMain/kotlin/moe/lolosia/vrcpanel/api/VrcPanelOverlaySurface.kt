package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi
import moe.lolosia.keelxr.api.OverlaySurfaceDescriptor

/**
 * 插件注册给 vrc-panel 的通用悬浮 UI surface。
 *
 * 窗口身份、尺寸、输入模式与变换复用上游 `keel-xr-api` 的 [OverlaySurfaceDescriptor]；
 * [descriptor] 的 `key` 以「插件 id.名称」命名（如 `vrc-translate.main`），事件回传时按第一个点号前的前缀路由到所属插件。
 * [rml] / [rcss] 只加载一次；后续数据更新走 [VrcPanelOverlayViewModel]。
 */
@PublicApi
@Serializable
data class VrcPanelOverlaySurface(
    val descriptor: OverlaySurfaceDescriptor,
    val rml: String = "",
    val rcss: String = "",
)
