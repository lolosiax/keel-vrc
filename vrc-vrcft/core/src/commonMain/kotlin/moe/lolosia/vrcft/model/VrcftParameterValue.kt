package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** 控制面板展示的单个表情参数当前值。 */
@Serializable
data class VrcftParameterValue(
    /** 去掉 `/avatar/parameters/` 前缀后的参数名。 */
    val name: String,
    /** 已格式化的当前值。 */
    val value: String,
)
