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
 * 持久化在 `config/plugins/ovr-translate.yaml` 的全部设置。
 *
 * @property systemLanguage 系统音频 ASR 语言：`auto` / `ja` / `en`
 * @property micLanguage 麦克风 ASR 语言：`auto` / `zh` / `ja` / `en`
 * @property micTargetLanguage 麦克风译文目标语言（送到 VRChat 聊天框）
 * @property proxy 显式 HTTP 代理（如 `http://127.0.0.1:7890`）；留空表示直连
 * @property openvrDll 手动指定 `openvr_api.dll`；留空自动从 SteamVR 安装目录查找
 */
@Serializable
data class TranslationSettings(
    val systemEnabled: Boolean = true,
    val micEnabled: Boolean = true,
    val overlayEnabled: Boolean = true,
    val oscEnabled: Boolean = true,
    val systemLanguage: String = "auto",
    val micLanguage: String = "auto",
    val micTargetLanguage: String = "en",
    val oscHost: String = "127.0.0.1",
    val oscPort: Int = 9000,
    val llm: LlmConfig = LlmConfig(),
    val proxy: String = "http://127.0.0.1:7890",
    val whisperModelUrl: String = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
    val whisperModelFile: String = "ggml-base.bin",
    val openvrDll: String = "",
    /** 悬浮窗在头显坐标系中的左右偏移（米，正数向右）。 */
    val overlayOffsetX: Double = 0.0,
    /** 悬浮窗在头显坐标系中的上下偏移（米，正数向上）。 */
    val overlayOffsetY: Double = -0.29,
    /** 悬浮窗到头显的距离（米）。 */
    val overlayDistance: Double = 1.35,
    /** 悬浮窗缩放倍率（1.0 = 基础宽度 1.05m）。 */
    val overlayScale: Double = 1.0,
    /** 悬浮窗整体不透明度（0.1 ~ 1.0）。 */
    val overlayOpacity: Double = 0.58,
) {

    /** 麦克风译文目标语言的提示词名称。 */
    val micTargetName: String
        get() = when (micTargetLanguage.lowercase()) {
            "ja", "jp" -> "日语"
            "zh", "cn" -> "简体中文"
            else -> "英语"
        }
}
