package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** 用量查询结果：汇总字段 + 按日明细。 */
@Serializable
data class VrclsUsageReport(
    val startDate: String = "",
    val endDate: String = "",
    val dailyLimit: Long? = null,
    val remainingDaily: Long? = null,
    val resourceUsed: Long = 0,
    val addonResourceUsed: Long = 0,
    val dailySuccessCount: Long = 0,
    val days: List<VrclsUsageDay> = emptyList(),
)
