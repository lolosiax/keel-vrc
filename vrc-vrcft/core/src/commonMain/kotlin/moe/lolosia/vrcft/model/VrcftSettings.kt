package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** VRCFT 扩展设置；持久化在插件配置 section `vrcft`。 */
@Serializable
data class VrcftSettings(
    /** 是否启用内嵌 VRCFT 运行时与表情参数转发。 */
    val enabled: Boolean = false,
)
