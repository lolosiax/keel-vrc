package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 控制面板一次刷新看到的状态快照。 */
@Serializable
data class VrcPanelSnapshot(
    val running: Boolean = false,
    val overlayConnected: Boolean = false,
    val overlayError: String = "",
    val oscConnected: Boolean = false,
    val friendsOnline: Int = 0,
    val note: String = "",
    val lastError: String = "",
    val displayMode: String = "window",
    val loggedIn: Boolean = false,
    val accountId: String = "",
    val accountName: String = "",
    val pendingTwoFactor: Boolean = false,
    val twoFactorMethods: List<String> = emptyList(),
    val pipelineConnected: Boolean = false,
    val instanceCount: Int = 0,
    val oscNote: String = "",
    val sessionSaved: Boolean = false,
)
