package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 引用一个换装预设（应用 / 删除）。 */
@Serializable
data class PresetRef(
    val id: String = "",
)
