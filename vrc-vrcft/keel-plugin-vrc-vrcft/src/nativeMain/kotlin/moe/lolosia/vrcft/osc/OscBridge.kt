package moe.lolosia.vrcft.osc

import kotlin.concurrent.Volatile
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.vrcft.model.VrcftParameterValue
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.VrcPanelPlugin

/**
 * VRCFT OSC 桥：接收宿主发来的表情参数，按地址合并最新值，20ms 批量经 Keel Message
 * 原始字节转发给 VRC Panel；不经过 @PublicApi 的 CBOR 封装，避免高频载荷耗时。
 */
internal class OscBridge(
    private val ctx: PluginContext,
    private val state: VrcftState,
    private val panelProvider: () -> VrcPanelPlugin?,
) {

    data class ParameterView(
        val count: Int,
        val recent: List<String>,
        val all: List<VrcftParameterValue>,
    )

    @Volatile
    private var receiver: VrcftOscReceiver? = null

    @Volatile
    var parametersReceived: Long = 0L
        private set

    @Volatile
    var parametersForwarded: Long = 0L
        private set

    private var firstPacketLogged = false
    private var flushJob: Job? = null
    private val pendingMutex = Mutex()
    private val pendingPackets = LinkedHashMap<String, ByteArray>()
    private val latest = LinkedHashMap<String, VrcPanelOscMessage>()

    val hasReceiver: Boolean
        get() = receiver != null

    val listening: Boolean
        get() = receiver?.listening == true

    val boundPort: Int
        get() = receiver?.boundPort ?: 0

    val receiverPacketsReceived: Long
        get() = receiver?.packetsReceived ?: 0L

    val lastPacketAgeMs: Long
        get() = receiver?.lastPacketAgeMs() ?: -1L

    val receiverLastError: String
        get() = receiver?.lastError.orEmpty()

    /** 启动本地 OSC 接收器（自动分配端口）；失败时写入 runtimeError 并返回 false。 */
    suspend fun startReceiver(): Boolean {
        val nextReceiver = VrcftOscReceiver(
            ctx = ctx,
            port = 0,
            onMessages = { messages -> handleOscMessages(messages) },
            onStatusChanged = {},
        )
        nextReceiver.start()
        if (!nextReceiver.listening) {
            state.runtimeError = nextReceiver.lastError.ifBlank { "VRCFT OSC 接收器启动失败" }
            Log.error(state.runtimeError)
            nextReceiver.stop()
            return false
        }
        receiver = nextReceiver
        return true
    }

    fun startFlush() {
        flushJob?.cancel()
        flushJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                delay(FLUSH_INTERVAL_MS)
                flushPending()
            }
        }
    }

    fun stop() {
        flushJob?.cancel()
        flushJob = null
        receiver?.stop()
        receiver = null
        firstPacketLogged = false
        parametersReceived = 0L
        parametersForwarded = 0L
        state.forwardError = ""
        // pending/latest 在协程外清理；锁只在挂起函数内使用，onDisable 时不再有并发写入
        pendingPackets.clear()
        latest.clear()
    }

    suspend fun parameterView(): ParameterView = pendingMutex.withLock {
        val entries = latest.entries.toList()
        val recent = entries.takeLast(RECENT_LIMIT).map { (address, message) ->
            formatParameter(address, message)
        }
        val all = entries
            .map { (address, message) -> VrcftParameterValue(parameterName(address), formatValue(message)) }
            .sortedBy { it.name }
        ParameterView(latest.size, recent, all)
    }

    /** 接收协程回调：最新的同地址原始 OSC 包覆盖未发出的旧包，等待定时合并转发。 */
    private suspend fun handleOscMessages(packets: List<VrcftOscPacket>) {
        pendingMutex.withLock {
            for (packet in packets) {
                val message = packet.message
                // 重新插入到末尾，让顺序反映最近更新时间
                pendingPackets.remove(message.address)
                pendingPackets[message.address] = packet.raw
                latest.remove(message.address)
                latest[message.address] = message
            }
        }
        parametersReceived += packets.size
        if (!firstPacketLogged) {
            firstPacketLogged = true
            val detail = "收到 VRCFT 首包：${packets.first().message.address}（监听 127.0.0.1:${receiver?.boundPort ?: 0}）"
            Log.info(detail)
            state.appendLog(detail)
        }
    }

    /**
     * 定时把合并后的原始 OSC 数据包经 Keel Message 原始字节段发给 VRC Panel，由其 OSC 通道发往 VRChat。
     */
    private suspend fun flushPending() {
        val packets = pendingMutex.withLock {
            if (pendingPackets.isEmpty()) {
                emptyList()
            } else {
                val values = pendingPackets.values.toList()
                pendingPackets.clear()
                values
            }
        }
        if (packets.isEmpty()) return
        if (panelProvider() == null) return
        if (state.disabled || !currentCoroutineContext().isActive) return
        val frame = VrcftOscRelayFrame.encode(packets)
        val error = try {
            ctx.server.messenger.post(
                Message(target = VrcftOscRelayFrame.TARGET, channel = VrcftOscRelayFrame.CHANNEL, payload = frame),
            )
            ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("VRCFT OSC 转发异常（${packets.size} 个参数包）", cause = e)
            e.message ?: "经 VRC Panel 发送 OSC 失败"
        }
        // 停止/禁用过程中的取消与桥接关闭不是转发异常，不写入 forwardError
        if (state.disabled || !currentCoroutineContext().isActive) return
        if (error.isBlank()) {
            parametersForwarded += packets.size
            if (state.forwardError.isNotBlank()) {
                state.forwardError = ""
                Log.info("VRCFT OSC 转发已恢复")
                state.appendLog("VRCFT OSC 转发已恢复")
            }
        } else if (state.forwardError != error) {
            state.forwardError = error
            Log.error("VRCFT OSC 转发失败：$error")
            state.appendLog("VRCFT OSC 转发失败：$error")
        }
    }

    private fun parameterName(address: String): String = address.removePrefix("/avatar/parameters/")

    private fun formatValue(message: VrcPanelOscMessage): String = when (message.kind) {
        VrcPanelOscKind.BOOL -> message.boolValue.toString()
        VrcPanelOscKind.INT -> message.intValue.toString()
        VrcPanelOscKind.FLOAT -> formatFloat(message.floatValue)
        VrcPanelOscKind.STRING -> message.stringValue
    }

    private fun formatParameter(address: String, message: VrcPanelOscMessage): String =
        "${parameterName(address)}=${formatValue(message)}"

    private fun formatFloat(value: Float): String {
        val scaled = round(value * 100f).toInt()
        val sign = if (scaled < 0) "-" else ""
        val abs = kotlin.math.abs(scaled)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }

    companion object {
        private const val FLUSH_INTERVAL_MS = 20L
        private const val RECENT_LIMIT = 12
    }
}
