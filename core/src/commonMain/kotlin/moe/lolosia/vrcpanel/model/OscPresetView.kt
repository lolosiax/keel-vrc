package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 一个换装预设的展示信息。 */
@Serializable
data class OscPresetView(
    val id: String = "",
    val name: String = "",
    val lastUsed: Boolean = false,
    val params: List<OscParamView> = emptyList(),
)
