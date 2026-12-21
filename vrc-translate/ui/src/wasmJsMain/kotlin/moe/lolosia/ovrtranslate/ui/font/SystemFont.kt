@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package moe.lolosia.ovrtranslate.ui.font

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import kotlinx.browser.window
import kotlinx.coroutines.await
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray

/** 载入外壳提供的系统中文字体，避免 Compose wasm 把中文画成豆腐块。 */
suspend fun loadSystemFont(): FontFamily? = runCatching {
    val response = window.fetch("https://ovrt.local/system-font").await()
    if (!response.ok) return@runCatching null
    val bytes = Int8Array(response.arrayBuffer().await()).toByteArray()
    if (bytes.isEmpty()) null else FontFamily(Font("ovrt-system", bytes))
}.getOrNull()
