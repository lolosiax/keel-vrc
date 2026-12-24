package moe.lolosia.ovrtranslate.api

import moe.lolosia.keel.ui.UiApi
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.TranslationSettings

/**
 * OVR Translate 页面的 UI API 契约。
 *
 * 页面侧 `TranslationUiProxy` 与插件侧 `TranslationUiDispatcher` 由 `keel-ui-ksp` 生成；
 * 失败时返回非空文案，空串表示成功。
 */
@UiApi("translation")
interface TranslationUiApi {

    suspend fun state(): TranslationSnapshot

    suspend fun settings(): TranslationSettings

    suspend fun saveSettings(settings: TranslationSettings)

    /** 启动引擎；空串表示成功，否则返回可展示错误。 */
    suspend fun start(): String

    suspend fun stop()

    /** 请求打开 keel 控制台；空串表示成功。 */
    suspend fun openConsole(): String
}
