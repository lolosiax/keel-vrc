package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 当前已登录 VRChat 用户的只读资料快照（来自 `/auth/user`，未登录时字段为空）。
 *
 * 只读接口：下游插件不得通过 VRC Panel 修改用户资料。
 */
@PublicApi
@Serializable
data class VrcPanelUserProfile(
    val id: String = "",
    val displayName: String = "",
    val status: String = "",
    val statusDescription: String = "",
    val bio: String = "",
    val currentAvatar: String = "",
    val currentAvatarImageUrl: String = "",
    val currentAvatarTags: List<String> = emptyList(),
    val platform: String = "",
)
