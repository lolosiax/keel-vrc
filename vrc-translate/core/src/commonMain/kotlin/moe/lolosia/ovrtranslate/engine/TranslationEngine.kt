package moe.lolosia.ovrtranslate.engine

import kotlinx.serialization.Serializable
import moe.lolosia.ovrtranslate.model.HistoryItem
import moe.lolosia.ovrtranslate.model.TranslationSettings

/** 面板需要的一份运行快照。 */
@Serializable
data class TranslationSnapshot(
    val running: Boolean = false,
    val overlayConnected: Boolean = false,
    val overlayError: String = "",
    val systemCapturing: Boolean = false,
    val micCapturing: Boolean = false,
    val systemError: String = "",
    val micError: String = "",
    val segments: Long = 0,
    val translations: Long = 0,
    val oscSent: Long = 0,
    val note: String = "",
    val lastError: String = "",
    val history: List<HistoryItem> = emptyList(),
)

/**
 * 控制面板依赖的引擎端口。
 *
 * wasm 面板经 WebView2 桥访问；浏览器开发模式用内存 Mock。
 */
interface TranslationEngine {

    suspend fun state(): TranslationSnapshot

    suspend fun settings(): TranslationSettings

    suspend fun saveSettings(settings: TranslationSettings)

    /** 启动引擎；成功返回 null，失败返回可展示错误。 */
    suspend fun start(): String?

    suspend fun stop()

    /** 请求打开 keel 控制台窗口；失败返回错误。 */
    suspend fun openConsole(): String?
}
