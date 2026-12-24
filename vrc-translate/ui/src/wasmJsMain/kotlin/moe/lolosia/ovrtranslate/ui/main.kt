package moe.lolosia.ovrtranslate.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import moe.lolosia.keel.ui.KeelUiClient
import moe.lolosia.keel.ui.WasmUiTransport
import moe.lolosia.ovrtranslate.api.TranslationUiProxy
import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.ui.engine.MockTranslationEngine
import moe.lolosia.ovrtranslate.ui.engine.WasmTranslationEngine
import moe.lolosia.ovrtranslate.ui.font.loadSystemFont
import moe.lolosia.ovrtranslate.ui.theme.OvrTranslateTheme

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val transportAvailable = WasmUiTransport.available()
    val engine: TranslationEngine = if (transportAvailable) {
        WasmTranslationEngine(
            TranslationUiProxy(
                KeelUiClient(
                    transport = WasmUiTransport(),
                    pluginId = "ovr-translate",
                ),
            ),
        )
    } else {
        MockTranslationEngine()
    }
    MainScope().launch {
        // 先载入字体再建 Compose 视口，避免首帧先画默认字体再闪换字体。
        val fontFamily = if (transportAvailable) loadSystemFont() else null
        ComposeViewport(document.body!!) {
            OvrTranslateTheme(fontFamily = fontFamily) {
                App(engine)
            }
        }
    }
}
