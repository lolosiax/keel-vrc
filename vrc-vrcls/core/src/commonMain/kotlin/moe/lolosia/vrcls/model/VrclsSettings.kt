package moe.lolosia.vrcls.model

import kotlinx.serialization.Serializable

/**
 * 持久化在 `config/plugins/vrc-vrcls.yaml` section `vrcls` 的全部设置。
 *
 * 账号令牌不放在这里（也不写日志），由插件数据目录下的 DPAPI 密文文件保存。
 * `micEnabled` / `desktopEnabled` 当前仅保存偏好：麦克风与系统音频采集（VAD/ASR）属后续阶段。
 */
@Serializable
data class VrclsSettings(
    val baseUrl: String = "https://www.voicelinkvr.top",
    /** 显式 HTTP 代理（如 `http://127.0.0.1:7890`）；留空表示直连。 */
    val proxy: String = "",
    /** 识别语言代码（语言通道）；文本翻译支持 `auto`，语音接口用 `multilingual`。 */
    val sourceLanguage: String = VrclsLanguages.AUTO,
    /** 语言通道第一翻译目标。 */
    val targetLanguage1: String = "en",
    /** 语言通道第二翻译目标；`none` 表示不翻译。 */
    val targetLanguage2: String = VrclsLanguages.NONE,
    /** 语言通道第三翻译目标；`none` 表示不翻译。 */
    val targetLanguage3: String = VrclsLanguages.NONE,
    /** 主窗体文字输入第一翻译目标。 */
    val textTargetLanguage1: String = "en",
    /** 主窗体文字输入第二翻译目标；`none` 表示不翻译。 */
    val textTargetLanguage2: String = VrclsLanguages.NONE,
    /** 主窗体文字输入第三翻译目标；`none` 表示不翻译。 */
    val textTargetLanguage3: String = VrclsLanguages.NONE,
    /** 是否过滤译文中的表情符号（主窗口显示与语音多目标接口的 emojiOutput）。 */
    val filterEmoji: Boolean = false,
    /** 主窗口显示哪些文本（对应 VRCLS 的 原文 / 译文1 / 译文2 / 译文3）。 */
    val showOriginal: Boolean = true,
    val showTranslation1: Boolean = true,
    val showTranslation2: Boolean = true,
    val showTranslation3: Boolean = true,
    /** 是否向 VRChat Chatbox 发送翻译结果（对应“暂停向 VRChat 发送 Chatbox 消息”取反）。 */
    val chatboxEnabled: Boolean = false,
    /** Chatbox 消息模板，变量：`{text}` / `{translatedText}` / `{translatedText2}` / `{translatedText3}`。 */
    val chatboxTemplate: String = "{translatedText}\n{translatedText2}\n{translatedText3}\n{text}",
    /** 发送 Chatbox 提示音（vrc-panel sendChatbox 的 sound 参数）。 */
    val chatboxSound: Boolean = true,
    /** 麦克风实时翻译偏好（P1 仅持久化，尚未接入音频采集）。 */
    val micEnabled: Boolean = false,
    /** 系统音频实时翻译偏好（P1 仅持久化，尚未接入音频采集）。 */
    val desktopEnabled: Boolean = false,
    /** 中文 ASR 引擎偏好（供后续语音接口使用）。 */
    val asrEngine: String = "firered",
) {
    /** 去除首尾空白与末尾斜杠后的服务地址。 */
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    /** 规范化后的第二翻译目标（空串视为 `none`）。 */
    val normalizedTarget2: String
        get() = targetLanguage2.trim().ifEmpty { VrclsLanguages.NONE }.lowercase()

    /** 规范化后的第三翻译目标（空串视为 `none`）。 */
    val normalizedTarget3: String
        get() = targetLanguage3.trim().ifEmpty { VrclsLanguages.NONE }.lowercase()

    /** 规范化后的主窗体文字输入第二翻译目标。 */
    val normalizedTextTarget2: String
        get() = textTargetLanguage2.trim().ifEmpty { VrclsLanguages.NONE }.lowercase()

    /** 规范化后的主窗体文字输入第三翻译目标。 */
    val normalizedTextTarget3: String
        get() = textTargetLanguage3.trim().ifEmpty { VrclsLanguages.NONE }.lowercase()
}
