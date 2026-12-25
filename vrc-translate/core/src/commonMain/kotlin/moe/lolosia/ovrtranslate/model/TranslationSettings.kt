package moe.lolosia.ovrtranslate.model

import kotlinx.serialization.Serializable

/**
 * 大模型接入配置（OpenAI 兼容协议）。
 *
 * 默认值取自 AUTODL 上的 DeepSeek 部署配置；`reasoning_effort=none` 由原生层固定发送，
 * 避免推理模型把 token 花在思考过程上、拖慢实时翻译。
 */
@Serializable
data class LlmConfig(
    val baseUrl: String = "https://www.autodl.art/api/v1",
    val completionsPath: String = "/chat/completions",
    val apiKey: String = "***REMOVED***",
    val model: String = "DeepSeek-V4.1-Flash-1017",
    val timeoutSeconds: Int = 60,
    val temperature: Double = 0.2,
)

/**
 * 持久化在 `config/plugins/vrc-translate.yaml` 的全部设置。
 *
 * OSC 端点与 OpenVR 运行时由 vrc-panel 管理；悬浮窗本身通过通用 overlay surface
 * 注册到 vrc-panel，位置/大小/透明度由本插件设置并实时同步到 surface。
 *
 * @property overlayEnabled 是否向 vrc-panel 显示翻译悬浮 surface
 * @property overlayOffsetX 悬浮窗在头显坐标系中的左右偏移（米，正数向右）
 * @property overlayOffsetY 悬浮窗在头显坐标系中的上下偏移（米，正数向上）
 * @property overlayDistance 悬浮窗到头显的距离（米）
 * @property overlayScale 悬浮窗缩放倍率（1.0 = 基准宽度 1.05m）
 * @property overlayOpacity 悬浮窗整体不透明度（0.1 ~ 1.0）
 * @property oscEnabled 是否把麦克风译文送到 VRChat 聊天框（经 vrc-panel）
 * @property systemLanguage 系统音频 ASR 语言：`auto` / `ja` / `en`
 * @property micLanguage 麦克风 ASR 语言：`auto` / `zh` / `ja` / `en`
 * @property micTargetLanguage 麦克风译文目标语言（送到 VRChat 聊天框）
 * @property proxy 显式 HTTP 代理（如 `http://127.0.0.1:7890`）；留空表示直连
 */
@Serializable
data class TranslationSettings(
    val systemEnabled: Boolean = true,
    val micEnabled: Boolean = true,
    val overlayEnabled: Boolean = true,
    val overlayOffsetX: Double = 0.0,
    val overlayOffsetY: Double = -0.29,
    val overlayDistance: Double = 1.35,
    val overlayScale: Double = 1.0,
    val overlayOpacity: Double = 0.58,
    val oscEnabled: Boolean = true,
    val systemLanguage: String = "auto",
    val micLanguage: String = "auto",
    val micTargetLanguage: String = "en",
    val llm: LlmConfig = LlmConfig(),
    val proxy: String = "http://127.0.0.1:7890",
    val whisperModelUrl: String = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
    val whisperModelFile: String = "ggml-base.bin",
) {

    /** 麦克风译文目标语言的提示词名称。 */
    val micTargetName: String
        get() = when (micTargetLanguage.lowercase()) {
            "ja", "jp" -> "日语"
            "zh", "cn" -> "简体中文"
            else -> "英语"
        }
}
