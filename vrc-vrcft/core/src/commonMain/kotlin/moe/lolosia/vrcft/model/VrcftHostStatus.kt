package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/**
 * 薄宿主周期性原子写出的结构化运行状态（host-status.json）。
 *
 * 对应官方 UnifiedLibManager 的静态 EyeStatus / ExpressionStatus 与 ModuleMetadatas，
 * 取代从日志文本刮模块名、按参数名前缀猜追踪能力的启发式。
 */
@Serializable
data class VrcftHostStatus(
    val pid: Int = 0,
    /** 宿主写出时间（Unix 毫秒）。 */
    val updatedAt: Long = 0,
    /** 官方 ModuleState：-1 未初始化，0 空闲，1 激活。 */
    val eyeStatus: Int = -1,
    val expressionStatus: Int = -1,
    val eyeTrackingActive: Boolean = false,
    val faceTrackingActive: Boolean = false,
    val trackingActive: Boolean = false,
    val modules: List<VrcftModuleStatus> = emptyList(),
)
