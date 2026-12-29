package moe.lolosia.vrcls.model

/**
 * VoiceLinkVR V2 翻译接口的语言代码与中文显示名（对齐用户版接口指南第 11 节）。
 *
 * 语音接口不接受 `auto`（自动判定使用 `multilingual`），文本翻译的源语言支持 `auto`；
 * 可选目标语言不使用传 `none` 或省略。
 */
object VrclsLanguages {
    const val AUTO = "auto"
    const val NONE = "none"
    const val MULTILINGUAL = "multilingual"

    private val pairs: List<Pair<String, String>> = listOf(
        "zh" to "中文",
        "zt" to "繁体中文",
        "en" to "英语",
        "ja" to "日语",
        "ko" to "韩语",
        "fr" to "法语",
        "de" to "德语",
        "es" to "西班牙语",
        "ru" to "俄语",
        "ar" to "阿拉伯语",
        "th" to "泰语",
        "vi" to "越南语",
        "id" to "印尼语",
        "it" to "意大利语",
        "pt" to "葡萄牙语",
        "tr" to "土耳其语",
        "hi" to "印地语",
        "ur" to "乌尔都语",
        "nl" to "荷兰语",
        "pl" to "波兰语",
        "sv" to "瑞典语",
        "da" to "丹麦语",
        "fi" to "芬兰语",
        "nb" to "挪威语",
        "el" to "希腊语",
        "he" to "希伯来语",
        "hu" to "匈牙利语",
        "cs" to "捷克语",
        "sk" to "斯洛伐克语",
        "sl" to "斯洛文尼亚语",
        "sq" to "阿尔巴尼亚语",
        "bg" to "保加利亚语",
        "ro" to "罗马尼亚语",
        "uk" to "乌克兰语",
        "lv" to "拉脱维亚语",
        "lt" to "立陶宛语",
        "et" to "爱沙尼亚语",
        "ca" to "加泰罗尼亚语",
        "gl" to "加利西亚语",
        "eu" to "巴斯克语",
        "ga" to "爱尔兰语",
        "fa" to "波斯语",
        "bn" to "孟加拉语",
        "tl" to "菲律宾语",
        "ms" to "马来语",
        "eo" to "世界语",
        "az" to "阿塞拜疆语",
    )

    /** 源语言下拉选项（文本翻译支持自动检测）。 */
    fun sourceOptions(): List<Pair<String, String>> =
        listOf(AUTO to "自动检测") + pairs

    /** 目标语言下拉选项；[allowNone] 为 true 时追加 VRCLS 的“不翻译”（`none`）。 */
    fun targetOptions(allowNone: Boolean): List<Pair<String, String>> =
        if (allowNone) listOf(NONE to "不翻译") + pairs else pairs

    /** 语言代码的中文显示名；未知代码原样返回。 */
    fun label(code: String): String {
        val normalized = code.trim().lowercase()
        return when (normalized) {
            AUTO -> "自动检测"
            NONE, "" -> "不翻译"
            MULTILINGUAL -> "多语种自动"
            else -> pairs.firstOrNull { it.first == normalized }?.second ?: code
        }
    }

    /** 目标语言显示名：`none`/空串视为不翻译。 */
    fun targetLabel(code: String): String {
        val normalized = code.trim().lowercase()
        return if (normalized.isEmpty() || normalized == NONE) "不翻译" else label(normalized)
    }
}
