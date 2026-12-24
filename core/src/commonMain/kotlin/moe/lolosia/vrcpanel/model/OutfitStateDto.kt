package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 换装页所需的一次性只读状态：当前模型、参数值与预设列表。 */
@Serializable
data class OutfitStateDto(
    val avatarId: String = "",
    val avatarName: String = "",
    val parameters: List<OscParamView> = emptyList(),
    val presets: List<OscPresetView> = emptyList(),
    val oscEchoCount: Int = 0,
    val hint: String = "",
)
