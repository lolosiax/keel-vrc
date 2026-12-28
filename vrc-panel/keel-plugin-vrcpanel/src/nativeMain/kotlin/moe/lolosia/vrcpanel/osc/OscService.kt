package moe.lolosia.vrcpanel.osc

import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcpanel.api.VrcPanelTrackingPose
import moe.lolosia.vrcpanel.api.VrcPanelTrackingState
import moe.lolosia.vrcpanel.model.VrcPanelOscRoute
import platform.posix.*

/**
 * VRChat OSC 收发（UDP 9000 发 / 9001 收）。
 *
 * - 发送：`/avatar/parameters/<name>`（Bool/Int/Float）与 `/avatar/change`；
 * - 接收：解析 VRChat 出站消息（含 OSC Bundle），回显当前参数与 `/avatar/change`；
 * - 接收 `/tracking/vrsystem/<部位>/pose`（只读），保留最近一次的头显与左右手腕位姿；
 * - 启动时同时拉起 [OscQueryService]，让 VRChat 按 OSCQuery 订阅把只读位姿推到同一个接收端口。
 */
@OptIn(ExperimentalForeignApi::class)
internal class OscService(
    private val ctx: PluginContext,
    private val host: String,
    private val port: Int,
    private val listenPort: Int,
    private val routesProvider: () -> List<VrcPanelOscRoute>,
    private val onStatusChanged: () -> Unit,
    private val onAvatarChanged: suspend (String) -> Unit,
    private val onParameterChanged: (String, Value) -> Unit,
) {

    sealed interface Value {
        data class IntValue(val value: Int) : Value
        data class FloatValue(val value: Float) : Value
        data class BoolValue(val value: Boolean) : Value
        data class StringValue(val value: String) : Value
    }

    private class ParsedMessage(val address: String, val arguments: List<Any>)

    @Volatile
    var listening: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var lastAvatarId: String = ""
        private set

    @Volatile
    var receivedCount: Int = 0
        private set

    @Volatile
    var lastRouteError: String = ""
        private set

    private var receiveJob: Job? = null
    private var receiveFd: ULong = invalidSocket()

    @Volatile
    private var oscQuery: OscQueryService? = null

    @Volatile
    private var trackingHead: VrcPanelTrackingPose? = null

    @Volatile
    private var trackingLeftWrist: VrcPanelTrackingPose? = null

    @Volatile
    private var trackingRightWrist: VrcPanelTrackingPose? = null

    @Volatile
    private var trackingUpdatedAtMillis: Long = 0L

    @Volatile
    private var trackingPacketSeen: Boolean = false

    fun start() {
        if (receiveJob?.isActive == true) return
        if (!wsaStartup()) {
            lastError = "Winsock 初始化失败"
            Log.error("OSC 启动失败：$lastError")
            onStatusChanged()
            return
        }
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            lastError = "创建 OSC 接收 socket 失败"
            Log.error("OSC 启动失败：$lastError")
            onStatusChanged()
            return
        }
        val bound = bindUdp(fd, listenPort)
        if (!bound) {
            closesocket(fd)
            lastError = "OSC 监听端口 $listenPort 绑定失败（可能被占用）"
            Log.error("OSC 启动失败：$lastError")
            listening = false
            onStatusChanged()
            return
        }
        setNonBlocking(fd)
        receiveFd = fd
        listening = true
        lastError = ""
        trackingHead = null
        trackingLeftWrist = null
        trackingRightWrist = null
        trackingUpdatedAtMillis = 0L
        trackingPacketSeen = false
        onStatusChanged()
        receiveJob = ctx.scope.launch(ctx.dispatchers.io) { receiveLoop(fd) }
        Log.info("OSC 监听已启动：127.0.0.1:$listenPort → 发送目标 $host:$port")
        val query = OscQueryService(ctx, listenPort) { onStatusChanged() }
        oscQuery = query
        query.start()
    }

    fun stop() {
        val query = oscQuery
        oscQuery = null
        query?.stop()
        receiveJob?.cancel()
        receiveJob = null
        val fd = receiveFd
        receiveFd = invalidSocket()
        if (fd.toLong() >= 0) {
            runCatching { closesocket(fd) }
        }
        trackingHead = null
        trackingLeftWrist = null
        trackingRightWrist = null
        trackingUpdatedAtMillis = 0L
        trackingPacketSeen = false
        if (listening) {
            listening = false
            onStatusChanged()
        }
    }

    /** 最近一次收到的 VRChat VR 系统位姿（VRChat 世界坐标）；未收到时各部位为 null。 */
    fun trackingState(): VrcPanelTrackingState = VrcPanelTrackingState(
        head = trackingHead,
        leftWrist = trackingLeftWrist,
        rightWrist = trackingRightWrist,
        updatedAtMillis = trackingUpdatedAtMillis,
    )

    val oscQueryAdvertised: Boolean get() = oscQuery?.running == true

    val oscQueryHttpPort: Int get() = oscQuery?.httpPort ?: 0

    val oscQueryError: String get() = oscQuery?.lastError.orEmpty()

    fun oscQueryNote(): String = oscQuery?.statusNote().orEmpty()

    fun sendParameter(name: String, value: Value): Boolean {
        if (name.isBlank()) return false
        return sendMessage("/avatar/parameters/$name", listOf(value))
    }

    fun sendAvatarChange(avatarId: String): Boolean {
        if (avatarId.isBlank()) return false
        return sendMessage("/avatar/change", listOf(Value.StringValue(avatarId)))
    }

    /**
     * VRChat OSC 输入按钮按 Int 1/0 处理：先发 0 复位，再发 1（0→1 触发切换），最后发 0。
     * 在「切换语音（Toggle Voice）」开启时会切换一次静音。
     */
    suspend fun toggleMute(): Boolean {
        val reset = sendMessage("/input/Voice", listOf(Value.IntValue(0)))
        delay(150)
        val pressed = sendMessage("/input/Voice", listOf(Value.IntValue(1)))
        delay(150)
        val released = sendMessage("/input/Voice", listOf(Value.IntValue(0)))
        return reset && pressed && released
    }

    fun sendMessage(address: String, values: List<Value>): Boolean = sendBatch(listOf(address to values))

    /** 复用同一个 UDP socket 依次发出多条消息；同时按路由表复制到匹配的 outbound 路由。 */
    fun sendBatch(entries: List<Pair<String, List<Value>>>): Boolean {
        if (entries.isEmpty()) return true
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            lastError = "创建 OSC 发送 socket 失败"
            Log.error(lastError)
            return false
        }
        try {
            val routes = routesProvider().filter {
                it.enabled && it.direction.equals("outbound", ignoreCase = true) && it.port in 1..65535
            }
            return memScoped {
                var ok = true
                for ((address, values) in entries) {
                    val packet = buildMessage(address, values)
                    if (!sendPacket(fd, host, port, packet)) {
                        lastError = "OSC 发送失败：$address（目标 $host:$port）"
                        Log.error(lastError)
                        ok = false
                        break
                    }
                    for (route in routes) {
                        if (!routeMatches(route, address)) continue
                        val routeHost = route.host.trim().ifBlank { "127.0.0.1" }
                        if (routeHost == host && route.port == port) continue
                        if (!sendPacket(fd, routeHost, route.port, packet)) {
                            lastRouteError = "OSC 路由 ${route.name.ifBlank { route.id }} 发送失败：$address"
                            Log.warn(lastRouteError)
                        }
                    }
                }
                ok
            }
        } finally {
            closesocket(fd)
        }
    }

    /** 原样转发已编码的 OSC 数据包（vrc-vrcft 高频参数流），按地址匹配 outbound 路由。 */
    fun sendRawPackets(packets: List<ByteArray>): Boolean {
        if (packets.isEmpty()) return true
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            lastError = "创建 OSC 发送 socket 失败"
            Log.error(lastError)
            return false
        }
        try {
            val routes = routesProvider().filter {
                it.enabled && it.direction.equals("outbound", ignoreCase = true) && it.port in 1..65535
            }
            return memScoped {
                var ok = true
                for (packet in packets) {
                    if (packet.isEmpty()) continue
                    if (!sendPacket(fd, host, port, packet)) {
                        lastError = "OSC 发送失败（原始数据包，目标 $host:$port）"
                        Log.error(lastError)
                        ok = false
                        break
                    }
                    if (routes.isEmpty()) continue
                    val address = readAddress(packet) ?: continue
                    for (route in routes) {
                        if (!routeMatches(route, address)) continue
                        val routeHost = route.host.trim().ifBlank { "127.0.0.1" }
                        if (routeHost == host && route.port == port) continue
                        if (!sendPacket(fd, routeHost, route.port, packet)) {
                            lastRouteError = "OSC 路由 ${route.name.ifBlank { route.id }} 发送失败：$address"
                            Log.warn(lastRouteError)
                        }
                    }
                }
                ok
            }
        } finally {
            closesocket(fd)
        }
    }

    private fun readAddress(packet: ByteArray): String? {
        var end = 0
        while (end < packet.size && packet[end] != 0.toByte()) end++
        if (end <= 0) return null
        return packet.decodeToString(0, end)
    }

    private fun sendPacket(fd: ULong, targetHost: String, targetPort: Int, packet: ByteArray): Boolean = memScoped {
        val destination = alloc<sockaddr_in>()
        memset(destination.ptr, 0, sizeOf<sockaddr_in>().convert())
        destination.sin_family = AF_INET.convert()
        destination.sin_port = htons(targetPort.toShort()).toUShort()
        destination.sin_addr.S_un.S_addr = inet_addr(targetHost).convert()
        val sent = packet.usePinned { pinned ->
            sendto(
                fd,
                pinned.addressOf(0),
                packet.size,
                0,
                destination.ptr.reinterpret(),
                sizeOf<sockaddr_in>().toInt(),
            )
        }
        sent >= 0
    }

    private fun routeMatches(route: VrcPanelOscRoute, address: String): Boolean {
        val prefix = route.addressPrefix.trim()
        return prefix.isEmpty() || address.startsWith(prefix)
    }

    private fun forwardInbound(raw: ByteArray, messages: List<ParsedMessage>) {
        val routes = routesProvider().filter { route ->
            route.enabled && route.direction.equals("inbound", ignoreCase = true) && route.port in 1..65535 &&
                messages.any { routeMatches(route, it.address) }
        }
        if (routes.isEmpty()) return
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            Log.error("OSC 入站路由转发失败：创建发送 socket 失败")
            return
        }
        val sampleAddress = messages.firstOrNull()?.address.orEmpty()
        try {
            for (route in routes) {
                val routeHost = route.host.trim().ifBlank { "127.0.0.1" }
                // 防环：不回本机监听端口
                if (route.port == listenPort && (routeHost == "127.0.0.1" || routeHost == "localhost")) continue
                if (!sendPacket(fd, routeHost, route.port, raw)) {
                    lastRouteError = "OSC 入站路由 ${route.name.ifBlank { route.id }} 转发失败：$sampleAddress"
                    Log.warn(lastRouteError)
                }
            }
        } finally {
            closesocket(fd)
        }
    }

    private suspend fun receiveLoop(fd: ULong) {
        val buffer = ByteArray(16 * 1024)
        while (ctx.scope.isActive && listenPort > 0) {
            val count = memScoped {
                val source = alloc<sockaddr_in>()
                val length = alloc<IntVar>()
                length.value = sizeOf<sockaddr_in>().toInt()
                buffer.usePinned { pinned ->
                    recvfrom(
                        fd,
                        pinned.addressOf(0),
                        buffer.size,
                        0,
                        source.ptr.reinterpret(),
                        length.ptr,
                    ).toInt()
                }
            }
            if (count <= 0) {
                delay(30)
                continue
            }
            receivedCount += 1
            val raw = buffer.copyOf(count)
            val messages = parsePackets(raw)
            if (messages.isEmpty()) continue
            forwardInbound(raw, messages)
            for (message in messages) dispatch(message)
        }
    }

    private suspend fun dispatch(parsed: ParsedMessage) {
        when {
            parsed.address == "/avatar/change" -> {
                val avatarId = parsed.arguments.firstOrNull() as? String ?: return
                lastAvatarId = avatarId
                onAvatarChanged(avatarId)
            }
            parsed.address.startsWith("/avatar/parameters/") -> {
                val name = parsed.address.removePrefix("/avatar/parameters/")
                val value = toValue(parsed.arguments.firstOrNull()) ?: return
                onParameterChanged(name, value)
            }
            parsed.address.startsWith("/tracking/vrsystem/") -> onTrackingPose(parsed)
        }
    }

    private fun onTrackingPose(parsed: ParsedMessage) {
        val arguments = parsed.arguments
        if (arguments.size < 6) return
        val values = DoubleArray(6) { index -> (arguments[index] as? Number)?.toDouble() ?: return }
        if (values.any { !it.isFinite() }) return
        val pose = VrcPanelTrackingPose(
            x = values[0],
            y = values[1],
            z = values[2],
            eulerX = values[3],
            eulerY = values[4],
            eulerZ = values[5],
        )
        when (parsed.address) {
            "/tracking/vrsystem/head/pose" -> trackingHead = pose
            "/tracking/vrsystem/leftwrist/pose" -> trackingLeftWrist = pose
            "/tracking/vrsystem/rightwrist/pose" -> trackingRightWrist = pose
            else -> return
        }
        trackingUpdatedAtMillis = Clock.System.now().toEpochMilliseconds()
        if (!trackingPacketSeen) {
            trackingPacketSeen = true
            Log.info("已收到 VRChat /tracking/vrsystem 位姿（OSCQuery 订阅生效）")
        }
    }

    private fun toValue(argument: Any?): Value? = when (argument) {
        is Int -> Value.IntValue(argument)
        is Float -> Value.FloatValue(argument)
        is Boolean -> Value.BoolValue(argument)
        is String -> Value.StringValue(argument)
        else -> null
    }

    private fun buildMessage(address: String, values: List<Value>): ByteArray {
        val out = ArrayList<Byte>(64)
        fun writeString(text: String) {
            val bytes = text.encodeToByteArray()
            for (byte in bytes) out.add(byte)
            // OSC 字符串必须以 NUL 结尾并补齐 4 字节；长度刚好为 4 的倍数时也要补满 4 个 0
            repeat(4 - (bytes.size % 4)) { out.add(0) }
        }
        fun writeInt(value: Int) {
            out.add(((value ushr 24) and 0xFF).toByte())
            out.add(((value ushr 16) and 0xFF).toByte())
            out.add(((value ushr 8) and 0xFF).toByte())
            out.add((value and 0xFF).toByte())
        }
        fun writeFloat(value: Float) = writeInt(value.toRawBits())
        fun tag(value: Value): Char = when (value) {
            is Value.IntValue -> 'i'
            is Value.FloatValue -> 'f'
            is Value.BoolValue -> if (value.value) 'T' else 'F'
            is Value.StringValue -> 's'
        }

        writeString(address)
        writeString("," + values.joinToString("") { tag(it).toString() })
        for (value in values) {
            when (value) {
                is Value.IntValue -> writeInt(value.value)
                is Value.FloatValue -> writeFloat(value.value)
                is Value.BoolValue -> Unit
                is Value.StringValue -> writeString(value.value)
            }
        }
        return out.toByteArray()
    }

    private fun parsePackets(bytes: ByteArray): List<ParsedMessage> = parsePackets(bytes, 0, bytes.size, 0)

    /** 解析 OSC 消息或 Bundle（嵌套深度上限 4 层）；VRChat 把三路 vrsystem 位姿装在一个 Bundle 里按帧下发。 */
    private fun parsePackets(bytes: ByteArray, start: Int, end: Int, depth: Int): List<ParsedMessage> {
        if (start < 0 || end > bytes.size || end - start < 8 || depth > 4) return emptyList()
        if (isBundleHeader(bytes, start, end)) {
            val out = ArrayList<ParsedMessage>()
            var offset = start + 16
            while (offset + 4 <= end) {
                val size = readIntBigEndian(bytes, offset)
                offset += 4
                if (size <= 0 || offset + size > end) break
                out += parsePackets(bytes, offset, offset + size, depth + 1)
                offset += size
            }
            return out
        }
        val message = parseMessage(bytes, start, end) ?: return emptyList()
        return listOf(message)
    }

    private fun isBundleHeader(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (end - start < 16) return false
        val header = "#bundle"
        for (index in header.indices) {
            if (bytes[start + index] != header[index].code.toByte()) return false
        }
        return bytes[start + header.length].toInt() == 0
    }

    private fun readIntBigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun parseMessage(bytes: ByteArray, start: Int, end: Int): ParsedMessage? {
        val reader = PacketReader(bytes, start, end)
        val address = reader.readString() ?: return null
        val typeTag = reader.readString() ?: return null
        if (!typeTag.startsWith(",")) return null
        val arguments = mutableListOf<Any>()
        for (tag in typeTag.drop(1)) {
            when (tag) {
                'i' -> arguments += reader.readInt() ?: return null
                'f' -> {
                    val bits = reader.readInt() ?: return null
                    arguments += Float.fromBits(bits)
                }
                's' -> arguments += reader.readString() ?: return null
                'T' -> arguments += true
                'F' -> arguments += false
                else -> return null
            }
        }
        return ParsedMessage(address, arguments)
    }

    private class PacketReader(
        private val bytes: ByteArray,
        private var offset: Int,
        private val end: Int,
    ) {
        fun readString(): String? {
            if (offset >= end) return null
            var nul = offset
            while (nul < end && bytes[nul].toInt() != 0) nul++
            if (nul >= end) return null
            val text = bytes.decodeToString(offset, nul)
            val next = nul + 1
            offset = (next + 3) and 3.inv()
            if (offset > end) return null
            return text
        }

        fun readInt(): Int? {
            if (offset + 4 > end) return null
            val value = ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            offset += 4
            return value
        }
    }

    private fun wsaStartup(): Boolean = memScoped {
        val data = alloc<WSADATA>()
        WSAStartup(0x0202u, data.ptr) == 0
    }

    private fun bindUdp(fd: ULong, port: Int): Boolean = memScoped {
        val address = alloc<sockaddr_in>()
        memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
        address.sin_family = AF_INET.convert()
        address.sin_port = htons(port.toShort()).toUShort()
        address.sin_addr.S_un.S_addr = inet_addr("127.0.0.1").convert()
        bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) == 0
    }

    private fun setNonBlocking(fd: ULong): Boolean = memScoped {
        val mode = alloc<UIntVar>()
        mode.value = 1u
        ioctlsocket(fd, FIONBIO.toInt(), mode.ptr) == 0
    }

    private fun invalidSocket(): ULong = ULong.MAX_VALUE
}
