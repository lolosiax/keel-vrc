package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 在线好友的只读位置快照（来自好友缓存与 Pipeline 增量事件）。
 *
 * [location] 是 VRChat 原始 location 字符串（如 `wrld_xxx:12345~private(usr_xxx)`）；
 * [worldName] 是已缓存的 world 名称，未取到时退回 [worldId]。
 */
@PublicApi
@Serializable
data class VrcPanelFriendLocation(
    val id: String = "",
    val displayName: String = "",
    val location: String = "",
    val worldId: String = "",
    val worldName: String = "",
    val instanceId: String = "",
    val platform: String = "",
    val state: String = "",
    val travelingToLocation: String = "",
)
