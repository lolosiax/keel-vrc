package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** VRC Panel 账号与通道的只读状态快照（不包含 Cookie / 令牌等敏感信息）。 */
@PublicApi
@Serializable
data class VrcPanelAccountState(
    val loggedIn: Boolean = false,
    val accountId: String = "",
    val accountName: String = "",
    val pendingTwoFactor: Boolean = false,
    val pipelineConnected: Boolean = false,
    val apiReachable: Boolean = false,
    val oscListening: Boolean = false,
    val oscQueryAdvertised: Boolean = false,
    val oscQueryHttpPort: Int = 0,
    val oscQueryError: String = "",
)
