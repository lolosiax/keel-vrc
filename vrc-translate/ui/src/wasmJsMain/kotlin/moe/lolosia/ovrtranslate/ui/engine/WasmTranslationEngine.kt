package moe.lolosia.ovrtranslate.ui.engine

import kotlinx.serialization.json.*
import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.EngineStatus
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.ovrtranslate.ui.bridge.Bridge

class WasmTranslationEngine(private val bridge: Bridge) : TranslationEngine {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun state(): TranslationSnapshot {
        val result = bridge.call("getState")
        val status = json.decodeFromJsonElement(EngineStatus.serializer(), result)
        return TranslationSnapshot(
            running = status.running,
            overlayConnected = status.overlayConnected,
            overlayError = status.overlayError,
            systemCapturing = status.systemCapturing,
            micCapturing = status.micCapturing,
            systemError = status.systemError,
            micError = status.micError,
            segments = status.segments,
            translations = status.translations,
            oscSent = status.oscSent,
            note = status.note,
            lastError = status.lastError,
            history = status.history,
        )
    }

    override suspend fun settings(): TranslationSettings {
        val result = bridge.call("getState").jsonObject
        val settings = result["settings"] ?: JsonObject(emptyMap())
        return runCatching {
            json.decodeFromJsonElement(TranslationSettings.serializer(), settings)
        }.getOrElse { TranslationSettings() }
    }

    override suspend fun saveSettings(settings: TranslationSettings) {
        runCatching {
            bridge.call(
                "saveSettings",
                buildJsonObject {
                    put("settings", json.encodeToJsonElement(TranslationSettings.serializer(), settings))
                },
            )
        }
    }

    override suspend fun start(): String? =
        runCatching { bridge.call("command", buildJsonObject { put("action", "start") }) }
            .exceptionOrNull()
            ?.let { it.message ?: "启动引擎失败" }

    override suspend fun stop() {
        runCatching { bridge.call("command", buildJsonObject { put("action", "stop") }) }
    }

    override suspend fun openConsole(): String? =
        runCatching { bridge.call("openConsole") }
            .exceptionOrNull()
            ?.let { it.message ?: "打开终端失败" }
}
