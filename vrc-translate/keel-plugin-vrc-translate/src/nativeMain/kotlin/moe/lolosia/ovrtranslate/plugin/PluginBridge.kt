package moe.lolosia.ovrtranslate.plugin

import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.messaging.*
import kotlin.concurrent.Volatile

/**
 * WebView2 回调（UI 线程）到 keel 事件泵的单向投递口。
 *
 * 回调里只做线程安全的 `Messenger.post`，配置落盘与引擎操作在插件 Worker 线程处理。
 */
internal object PluginBridge {

    const val TARGET = "ovr-translate"
    const val CHANNEL_SETTINGS = "settings"
    const val CHANNEL_COMMAND = "command"

    private const val CONSOLE_TARGET = "console"
    private const val CONSOLE_CHANNEL = "console"

    @Volatile
    private var messenger: Messenger? = null

    fun attach(messenger: Messenger) {
        this.messenger = messenger
    }

    fun saveSettings(json: String) = post(TARGET, CHANNEL_SETTINGS, json)

    fun sendCommand(json: String) = post(TARGET, CHANNEL_COMMAND, json)

    fun openConsole() = post(CONSOLE_TARGET, CONSOLE_CHANNEL, "open")

    private fun post(target: String, channel: String, payload: String) {
        val current = messenger ?: return
        runCatching {
            current.post(Message(target = target, channel = channel, payload = payload.encodeToByteArray()))
        }.onFailure {
            runCatching { Log.warn("投递消息失败：${it.message}") }
        }
    }
}
