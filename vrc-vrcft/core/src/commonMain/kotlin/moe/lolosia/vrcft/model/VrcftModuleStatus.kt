package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** 宿主已加载的一个追踪模块状态（来自 host-status.json 的 modules）。 */
@Serializable
data class VrcftModuleStatus(
    val name: String = "",
    /** 模块是否处于激活状态（对应 VRCFT ModuleMetadata.Active）。 */
    val active: Boolean = false,
    /** 模块是否提供眼追数据。 */
    val usingEye: Boolean = false,
    /** 模块是否提供表情/面捕数据。 */
    val usingExpression: Boolean = false,
)
