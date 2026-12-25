package moe.lolosia.vrcft.ui

import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.lolosia.vrcft.port.VrcftPort
import org.w3c.dom.DragEvent
import org.w3c.dom.events.Event
import org.w3c.files.FileReader

/**
 * WebView 内拖入 .zip 模块包：浏览器拿不到本地路径，但可读取文件内容，
 * 转成 base64 交给插件落盘，再让宿主调用官方 ModuleInstaller.InstallLocalModule。
 */
internal fun installZipDropHandler(port: VrcftPort, scope: CoroutineScope) {
    val prevent = { event: Event ->
        event.preventDefault()
    }
    document.addEventListener("dragover", prevent)
    document.addEventListener("drop", { event ->
        event.preventDefault()
        event.stopPropagation()
        val drag = event as? DragEvent ?: return@addEventListener
        val files = drag.dataTransfer?.files ?: return@addEventListener
        if (files.length == 0) return@addEventListener
        val file = files.item(0) ?: return@addEventListener
        if (!file.name.endsWith(".zip", ignoreCase = true)) return@addEventListener
        val reader = FileReader()
        reader.onload = {
            val result = reader.result as? String
            if (result != null) {
                val comma = result.indexOf(',')
                if (comma >= 0) {
                    val base64 = result.substring(comma + 1)
                    scope.launch {
                        port.moduleAction("uploadzip|${file.name}|$base64")
                    }
                }
            }
        }
        reader.readAsDataURL(file)
    })
}
