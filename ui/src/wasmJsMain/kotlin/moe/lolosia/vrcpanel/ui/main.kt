package moe.lolosia.vrcpanel.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import moe.lolosia.keel.ui.KeelUiClient
import moe.lolosia.keel.ui.WasmUiTransport
import moe.lolosia.vrcpanel.api.VrcPanelUiProxy
import moe.lolosia.vrcpanel.port.VrcPanelPort
import moe.lolosia.vrcpanel.ui.font.loadSystemFont
import moe.lolosia.vrcpanel.ui.port.MockVrcPanelPort
import moe.lolosia.vrcpanel.ui.port.WasmVrcPanelPort
import moe.lolosia.vrcpanel.ui.theme.VrcPanelTheme

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val transportAvailable = WasmUiTransport.available()
    val port: VrcPanelPort = if (transportAvailable) {
        WasmVrcPanelPort(
            VrcPanelUiProxy(
                KeelUiClient(
                    transport = WasmUiTransport(),
                    pluginId = "vrc-panel",
                ),
            ),
        )
    } else {
        MockVrcPanelPort()
    }
    MainScope().launch {
        // 先载入字体再建 Compose 视口，避免首帧先画默认字体再闪换字体。
        val fontFamily = if (transportAvailable) loadSystemFont() else null
        ComposeViewport(document.body!!) {
            VrcPanelTheme(fontFamily = fontFamily) {
                App(port)
            }
        }
    }
}
