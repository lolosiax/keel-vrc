package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 把当前 OSC 参数值保存为预设；[name] 为空时自动命名。 */
@Serializable
data class SavePresetRequest(
    val name: String = "",
)
