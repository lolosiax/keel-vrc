package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 一个 OSC 模型参数的展示信息；[value] 为空表示尚未收到回显。 */
@Serializable
data class OscParamView(
    val name: String = "",
    val type: String = "",
    val value: String = "",
)
