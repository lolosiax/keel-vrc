package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 经由 VRC Panel 的 OSC 通道发送的一条消息。
 *
 * [address] 以 `/` 开头时按完整 OSC 地址发送，否则自动补 `/avatar/parameters/` 前缀。
 */
@PublicApi
@Serializable
data class VrcPanelOscMessage(
    val address: String,
    val kind: VrcPanelOscKind = VrcPanelOscKind.BOOL,
    val boolValue: Boolean = false,
    val intValue: Int = 0,
    val floatValue: Float = 0f,
    val stringValue: String = "",
)
