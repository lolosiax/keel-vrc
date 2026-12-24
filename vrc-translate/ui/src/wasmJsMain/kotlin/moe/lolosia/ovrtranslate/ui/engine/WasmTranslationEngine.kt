package moe.lolosia.ovrtranslate.ui.engine

import moe.lolosia.ovrtranslate.api.TranslationUiApi
import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.TranslationSettings

/** 经 keel-ui 生成的代理访问插件侧引擎服务。 */
class WasmTranslationEngine(private val api: TranslationUiApi) : TranslationEngine {

    override suspend fun state(): TranslationSnapshot = api.state()

    override suspend fun settings(): TranslationSettings = api.settings()

    override suspend fun saveSettings(settings: TranslationSettings) {
        runCatching { api.saveSettings(settings) }
    }

    override suspend fun start(): String? =
        runCatching { api.start() }
            .getOrElse { it.message ?: "启动引擎失败" }
            .takeIf { it.isNotBlank() }

    override suspend fun stop() {
        runCatching { api.stop() }
    }

    override suspend fun openConsole(): String? =
        runCatching { api.openConsole() }
            .getOrElse { it.message ?: "打开终端失败" }
            .takeIf { it.isNotBlank() }
}
