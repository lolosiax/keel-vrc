package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** 悬浮 UI surface 相对 HMD 的变换与整体样式。 */
@PublicApi
@Serializable
data class VrcPanelOverlayTransform(
    val offsetX: Double = 0.0,
    val offsetY: Double = -0.29,
    val distance: Double = 1.35,
    val scale: Double = 1.0,
    val opacity: Double = 0.85,
)
