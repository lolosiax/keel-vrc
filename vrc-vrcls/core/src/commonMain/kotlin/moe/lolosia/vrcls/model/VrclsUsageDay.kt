package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** `/v2/api/account/usage` 的 `daily_stats` 单日用量；服务端字段名存在多种历史别名，解析时已做兼容。 */
@Serializable
data class VrclsUsageDay(
    val date: String = "",
    val successCount: Long = 0,
    val failureCount: Long = 0,
    val rateLimitedCount: Long = 0,
    val resourceUsed: Long = 0,
    val addonResourceUsed: Long = 0,
    val dailyLimit: Long? = null,
    val remainingDaily: Long? = null,
)
