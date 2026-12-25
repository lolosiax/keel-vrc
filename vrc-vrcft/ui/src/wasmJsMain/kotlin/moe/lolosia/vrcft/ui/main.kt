package moe.lolosia.vrcft.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import moe.lolosia.keel.ui.KeelUiClient
import moe.lolosia.keel.ui.WasmUiTransport
import moe.lolosia.vrcft.api.VrcftUiProxy
import moe.lolosia.vrcft.port.VrcftPort
import moe.lolosia.vrcft.ui.font.loadSystemFont
import moe.lolosia.vrcft.ui.port.MockVrcftPort
import moe.lolosia.vrcft.ui.port.WasmVrcftPort
import moe.lolosia.vrcft.ui.theme.VrcftTheme

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val transportAvailable = WasmUiTransport.available()
    val port: VrcftPort = if (transportAvailable) {
        WasmVrcftPort(
            VrcftUiProxy(
                KeelUiClient(
                    transport = WasmUiTransport(),
                    pluginId = "vrc-vrcft",
                ),
            ),
        )
    } else {
        MockVrcftPort()
    }
    val scope = MainScope()
    installZipDropHandler(port, scope)
    scope.launch {
        // 先载入字体再建 Compose 视口，避免首帧先画默认字体再闪换字体。
        val fontFamily = if (transportAvailable) loadSystemFont() else null
        ComposeViewport(document.body!!) {
            VrcftTheme(fontFamily = fontFamily) {
                VrcftApp(port)
            }
        }
    }
}
