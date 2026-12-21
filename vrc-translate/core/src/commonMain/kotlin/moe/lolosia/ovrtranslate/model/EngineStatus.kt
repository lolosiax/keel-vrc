package moe.lolosia.ovrtranslate.model

import kotlinx.serialization.Serializable

/** 一条翻译记录；`channel` 为 `system` 或 `mic`。 */
@Serializable
data class HistoryItem(
    val time: String = "",
    val channel: String = "",
    val language: String = "",
    val original: String = "",
    val translated: String = "",
    val status: String = "",
)

/** 原生引擎快照；字段名与 `ovrt_engine_status_json()` 一一对应。 */
@Serializable
data class EngineStatus(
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

/** 面板一次刷新的完整状态：引擎快照 + 当前设置。 */
@Serializable
data class PanelState(
    val engine: EngineStatus = EngineStatus(),
    val settings: TranslationSettings = TranslationSettings(),
)
