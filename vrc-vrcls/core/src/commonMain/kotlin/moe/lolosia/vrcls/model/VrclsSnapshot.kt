package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** 界面展示的 VRCLS 运行快照；由插件宿主单线程构建，页面只读消费。 */
@Serializable
data class VrclsSnapshot(
    val settings: VrclsSettings = VrclsSettings(),
    val user: VrclsUser? = null,
    /** `none` 未登录 / `guest` 访客试用 / `account` 账号登录。 */
    val authMode: String = "none",
    val account: VrclsAccountStatus? = null,
    val accountError: String = "",
    val usage: VrclsUsageReport? = null,
    val usageStatus: String = "",
    val history: List<VrclsHistoryItem> = emptyList(),
    val busy: Boolean = false,
    /** 当前进行中的动作（`translate` / `login` / `guest` / `flush` / `usage` / `refresh`），空闲为空。 */
    val busyAction: String = "",
    val statusText: String = "",
    val lastError: String = "",
    /** vrc-panel 的 @PublicApi 是否可用（聊天框发送依赖它）。 */
    val panelAvailable: Boolean = false,
)
