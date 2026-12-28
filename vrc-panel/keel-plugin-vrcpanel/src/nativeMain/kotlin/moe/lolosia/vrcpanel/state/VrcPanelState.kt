package moe.lolosia.vrcpanel.state

import kotlin.concurrent.Volatile
import moe.lolosia.vrcpanel.api.VrcPanelUserProfile

/**
 * 各服务共享的界面状态：跨 IO/UI 协程读写，单字段保持 volatile。
 * 只存纯数据，不持有服务引用，便于快照构建与单元推理。
 */
internal class VrcPanelState {
    @Volatile var loggedIn: Boolean = false
    @Volatile var accountId: String = ""
    @Volatile var accountName: String = ""
    @Volatile var pendingTwoFactor: Boolean = false
    @Volatile var twoFactorMethods: List<String> = emptyList()
    @Volatile var note: String = ""
    @Volatile var lastError: String = ""
    @Volatile var noticeText: String = ""
    @Volatile var sessionSaved: Boolean = false
    @Volatile var apiReachable: Boolean = false
    @Volatile var oscNote: String = ""
    @Volatile var oscParamCount: Int = -1
    @Volatile var currentAvatarId: String = ""
    @Volatile var apiAvatarId: String = ""
    @Volatile var avatarSource: String = ""
    @Volatile var userProfile: VrcPanelUserProfile = VrcPanelUserProfile()
    @Volatile var page: String = "friends"
    @Volatile var micMuted: Boolean = false
    @Volatile var overlayError: String = ""

    /** 当前生效模型 id：优先 OSC 事件，缺失时回退 API 的 currentAvatar。 */
    fun effectiveAvatarId(): String = currentAvatarId.ifBlank { apiAvatarId }
}
