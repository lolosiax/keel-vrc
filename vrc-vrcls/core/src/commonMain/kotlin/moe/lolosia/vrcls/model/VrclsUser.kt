package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** VoiceLinkVR 当前登录用户；访客试用的 `username` 为 `guest`。 */
@Serializable
data class VrclsUser(
    val id: String = "",
    val userUuid: String = "",
    val username: String = "",
    val email: String = "",
    val isAdmin: Boolean = false,
) {
    val isGuest: Boolean
        get() = username.equals("guest", ignoreCase = true)
}
