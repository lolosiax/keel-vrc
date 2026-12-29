package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/**
 * `/v2/api/account/status` 返回的额度概览。
 *
 * `dailyLimit` / `remainingDaily` 为 null 表示不限制每日订阅额度；每日额度不足时优先扣减加油包余额。
 */
@Serializable
data class VrclsAccountStatus(
    val username: String = "",
    val userUuid: String = "",
    val isActive: Boolean = true,
    val isExpired: Boolean = false,
    val expirationUtc: String = "",
    val remainingSeconds: Long? = null,
    val dailyLimit: Long? = null,
    val todayDailyResourceUsed: Long? = null,
    val remainingDaily: Long? = null,
    val addonResourceBalance: Long? = null,
    val addonResourceTotal: Long? = null,
    val addonExpirationUtc: String = "",
)
