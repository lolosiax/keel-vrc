package moe.lolosia.ovrtranslate.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.ui.bridge.Bridge
import moe.lolosia.ovrtranslate.ui.engine.MockTranslationEngine
import moe.lolosia.ovrtranslate.ui.engine.WasmTranslationEngine
import moe.lolosia.ovrtranslate.ui.font.loadSystemFont
import moe.lolosia.ovrtranslate.ui.theme.OvrTranslateTheme

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val engine = if (Bridge.available()) WasmTranslationEngine(Bridge()) else MockTranslationEngine()
    ComposeViewport(document.body!!) {
        OvrTranslateRoot(engine)
    }
}

@Composable
private fun OvrTranslateRoot(engine: TranslationEngine) {
    var fontFamily by remember { mutableStateOf<FontFamily?>(null) }
    LaunchedEffect(Unit) { fontFamily = loadSystemFont() }
    OvrTranslateTheme(fontFamily = fontFamily) {
        App(engine)
    }
}
