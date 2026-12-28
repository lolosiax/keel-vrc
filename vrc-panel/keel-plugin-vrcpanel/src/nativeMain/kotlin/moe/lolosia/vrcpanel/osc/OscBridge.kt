package moe.lolosia.vrcpanel.osc

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.api.VrcPanelTrackingState
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.state.VrcPanelState

/**
 * OSC 通道桥：按当前设置管理 [OscService] 启停、接收扩展插件转发来的原始 OSC 包，
 * 并把对外发送（参数/聊天框）与状态文案收拢到一处。
 */
internal class OscBridge(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    private val settingsProvider: () -> VrcPanelSettings,
    private val onStatusChanged: () -> Unit,
    private val onAvatarChanged: suspend (String) -> Unit,
    private val onParameterChanged: (String, OscService.Value) -> Unit,
) {

    var service: OscService? = null
        private set

    private var relayChannel: Channel<ByteArray>? = null
    private var relayJob: Job? = null

    fun start() {
        val settings = settingsProvider()
        val next = OscService(
            ctx = ctx,
            host = settings.oscHost,
            port = settings.oscPort,
            listenPort = settings.oscListenPort,
            routesProvider = { settingsProvider().oscRoutes },
            onStatusChanged = onStatusChanged,
            onAvatarChanged = onAvatarChanged,
            onParameterChanged = onParameterChanged,
        )
        service?.stop()
        service = next
        next.start()
        onStatusChanged()
    }

    fun stop() {
        service?.stop()
        service = null
        onStatusChanged()
    }

    fun startRelay() {
        stopRelay()
        val channel = Channel<ByteArray>(capacity = 16)
        relayChannel = channel
        relayJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (frame in channel) {
                val packets = VrcPanelOscRelay.decode(frame)
                if (packets.isEmpty()) continue
                val current = service ?: continue
                if (!current.sendRawPackets(packets)) {
                    Log.warn("OSC 原始包转发失败：${current.lastError.ifBlank { "未知错误" }}")
                }
            }
        }
    }

    fun stopRelay() {
        relayJob?.cancel()
        relayJob = null
        relayChannel?.close()
        relayChannel = null
    }

    fun offerRelay(payload: ByteArray) {
        relayChannel?.trySend(payload)
    }

    fun buildNote(): String {
        val current = service ?: return ""
        if (!current.listening) {
            return current.lastError.ifBlank { "未启动" }
        }
        val base = "OSC 监听 127.0.0.1:${settingsProvider().oscListenPort} · 目标 ${settingsProvider().oscHost}:${settingsProvider().oscPort}"
        val query = current.oscQueryNote()
        val withQuery = if (query.isBlank()) base else "$base · $query"
        return if (state.oscParamCount >= 0) "$withQuery · 当前模型参数 ${state.oscParamCount} 个" else withQuery
    }

    fun trackingState(): VrcPanelTrackingState = service?.trackingState() ?: VrcPanelTrackingState()

    fun sendMessages(messages: List<VrcPanelOscMessage>): String {
        val current = service ?: return "OSC 服务尚未启动"
        val entries = messages.map { message ->
            val value = when (message.kind) {
                VrcPanelOscKind.BOOL -> OscService.Value.BoolValue(message.boolValue)
                VrcPanelOscKind.INT -> OscService.Value.IntValue(message.intValue)
                VrcPanelOscKind.FLOAT -> OscService.Value.FloatValue(message.floatValue)
                VrcPanelOscKind.STRING -> OscService.Value.StringValue(message.stringValue)
            }
            val address = if (message.address.startsWith("/")) {
                message.address
            } else {
                "/avatar/parameters/${message.address}"
            }
            address to listOf(value)
        }
        return if (current.sendBatch(entries)) "" else current.lastError.ifBlank { "OSC 发送失败" }
    }

    fun sendChatbox(text: String, immediate: Boolean, sound: Boolean): String {
        val current = service ?: return "OSC 服务尚未启动"
        val ok = current.sendMessage(
            "/chatbox/input",
            listOf(
                OscService.Value.StringValue(text),
                OscService.Value.BoolValue(immediate),
                OscService.Value.BoolValue(sound),
            ),
        )
        return if (ok) "" else current.lastError.ifBlank { "OSC 发送失败" }
    }
}
