package moe.lolosia.ovrtranslate.ui.engine

import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.HistoryItem
import moe.lolosia.ovrtranslate.model.TranslationSettings

/** 浏览器开发模式下的内存实现，不触碰原生层。 */
class MockTranslationEngine : TranslationEngine {

    private var settings = TranslationSettings()
    private var running = true

    override suspend fun state(): TranslationSnapshot = TranslationSnapshot(
        running = running,
        overlayConnected = running,
        systemCapturing = running && settings.systemEnabled,
        micCapturing = running && settings.micEnabled,
        segments = 3,
        translations = 2,
        oscSent = 1,
        history = listOf(
            HistoryItem(
                time = "20:00:01",
                channel = "mic",
                language = "zh",
                original = "你好，欢迎来到 VRChat",
                translated = "Hello, welcome to VRChat",
                status = "ok",
            ),
            HistoryItem(
                time = "20:00:00",
                channel = "system",
                language = "ja",
                original = "こんにちは、今日はいい天気ですね",
                translated = "你好，今天天气真不错呢",
                status = "ok",
            ),
        ),
    )

    override suspend fun settings(): TranslationSettings = settings

    override suspend fun saveSettings(settings: TranslationSettings) {
        this.settings = settings
    }

    override suspend fun start(): String? {
        running = true
        return null
    }

    override suspend fun stop() {
        running = false
    }

    override suspend fun openConsole(): String? = null
}
