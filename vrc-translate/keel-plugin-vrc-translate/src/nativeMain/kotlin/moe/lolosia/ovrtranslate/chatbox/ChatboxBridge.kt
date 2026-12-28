package moe.lolosia.ovrtranslate.chatbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.ovrtranslate.engine.EngineApi
import moe.lolosia.vrcpanel.VrcPanelPlugin

/** 聊天框译文统一交给 vrc-panel 的 OSC 通道（强依赖，无原生 UDP 回退）。 */
internal class ChatboxBridge(private val ctx: PluginContext) {

    private val queue = Channel<String>(Channel.UNLIMITED)
    private var job: Job? = null
    private var api: EngineApi? = null

    fun attach(api: EngineApi, target: VrcPanelPlugin) {
        this.api = api
        api.setChatboxSink { text -> queue.trySend(text) }
        job = ctx.scope.launch(ctx.dispatchers.io) {
            Log.info("聊天框 OSC 已接入 VRC Panel 通道")
            for (text in queue) {
                try {
                    val error = target.sendChatbox(text, true, false)
                    if (error.isNotBlank()) {
                        Log.error("经 VRC Panel 发送聊天框消息失败：$error（文本：$text）")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("经 VRC Panel 发送聊天框消息异常（文本：$text）", cause = e)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        api?.setChatboxSink(null)
        api = null
    }
}
