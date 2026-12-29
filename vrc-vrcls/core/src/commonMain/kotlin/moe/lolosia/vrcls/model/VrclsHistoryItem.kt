package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** 主界面翻译记录；`channel` 为 `manual` / `mic` / `desktop`，`status` 非 `ok` 时展示失败原因。 */
@Serializable
data class VrclsHistoryItem(
    val id: Long = 0,
    val time: String = "",
    val channel: String = "manual",
    val sourceLanguage: String = VrclsLanguages.AUTO,
    val targetLanguage1: String = "",
    val targetLanguage2: String = VrclsLanguages.NONE,
    val targetLanguage3: String = VrclsLanguages.NONE,
    val original: String = "",
    val translated1: String = "",
    val translated2: String = "",
    val translated3: String = "",
    val status: String = "ok",
)
