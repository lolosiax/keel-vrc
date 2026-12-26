package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** 在线好友位置列表（只读快照）。 */
@PublicApi
@Serializable
data class VrcPanelOnlineFriends(
    val friends: List<VrcPanelFriendLocation> = emptyList(),
)
