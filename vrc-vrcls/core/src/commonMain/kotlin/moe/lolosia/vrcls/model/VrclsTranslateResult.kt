package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/** `/v2/api/func/webtranslate` 的翻译结果；未启用的目标语言返回空串。 */
@Serializable
data class VrclsTranslateResult(
    val original: String = "",
    val translatedText: String = "",
    val translatedText2: String = "",
    val translatedText3: String = "",
)
