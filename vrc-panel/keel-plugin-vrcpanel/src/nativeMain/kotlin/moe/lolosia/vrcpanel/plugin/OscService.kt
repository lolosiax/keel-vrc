package moe.lolosia.vrcpanel.plugin

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcpanel.model.VrcPanelOscRoute
import platform.posix.*

/**
 * VRChat OSC 收发（UDP 9000 发 / 9001 收）。
 *
 * - 发送：`/avatar/parameters/<name>`（Bool/Int/Float）与 `/avatar/change`；
 * - 接收：解析 VRChat 出站消息，回显当前参数与 `/avatar/change`；
 * - 不做 OSCQuery 发现（后续接入），端口来自插件设置。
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

    fun start() {
        if (receiveJob?.isActive == true) return
        if (!wsaStartup()) {
            lastError = "Winsock 初始化失败"
            onStatusChanged()
            return
        }
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            lastError = "创建 OSC 接收 socket 失败"
            onStatusChanged()
            return
        }
        val bound = bindUdp(fd, listenPort)
        if (!bound) {
            closesocket(fd)
            lastError = "OSC 监听端口 $listenPort 绑定失败（可能被占用）"
            listening = false
            onStatusChanged()
            return
        }
        setNonBlocking(fd)
        receiveFd = fd
        listening = true
        lastError = ""
        onStatusChanged()
        receiveJob = ctx.scope.launch(ctx.dispatchers.io) { receiveLoop(fd) }
        Log.info("OSC 监听已启动：127.0.0.1:$listenPort → 发送目标 $host:$port")
    }

    fun stop() {
        receiveJob?.cancel()
        receiveJob = null
        val fd = receiveFd
        receiveFd = invalidSocket()
        if (fd.toLong() >= 0) {
            runCatching { closesocket(fd) }
        }
        if (listening) {
            listening = false
            onStatusChanged()
        }
    }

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
                        lastError = "OSC 发送失败：$address"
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
                        lastError = "OSC 发送失败（原始数据包）"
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

    private fun forwardInbound(raw: ByteArray, address: String) {
        val routes = routesProvider().filter {
            it.enabled && it.direction.equals("inbound", ignoreCase = true) && it.port in 1..65535 &&
                routeMatches(it, address)
        }
        if (routes.isEmpty()) return
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) return
        try {
            for (route in routes) {
                val routeHost = route.host.trim().ifBlank { "127.0.0.1" }
                // 防环：不回本机监听端口
                if (route.port == listenPort && (routeHost == "127.0.0.1" || routeHost == "localhost")) continue
                if (!sendPacket(fd, routeHost, route.port, raw)) {
                    lastRouteError = "OSC 入站路由 ${route.name.ifBlank { route.id }} 转发失败：$address"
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
            val parsed = parsePacket(raw) ?: continue
            forwardInbound(raw, parsed.address)
            dispatch(parsed)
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

    private fun parsePacket(bytes: ByteArray): ParsedMessage? {
        if (bytes.isEmpty()) return null
        var offset = 0

        fun readString(): String? {
            if (offset >= bytes.size) return null
            var end = offset
            while (end < bytes.size && bytes[end].toInt() != 0) end++
            val text = bytes.copyOfRange(offset, end).decodeToString()
            val next = end + 1
            offset = (next + 3) and 3.inv()
            return text
        }

        fun readInt(): Int? {
            if (offset + 4 > bytes.size) return null
            val value = ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            offset += 4
            return value
        }

        val address = readString() ?: return null
        if (address == "#bundle") return null
        val typeTag = readString() ?: return null
        if (!typeTag.startsWith(",")) return null
        val arguments = mutableListOf<Any>()
        for (tag in typeTag.drop(1)) {
            when (tag) {
                'i' -> arguments += readInt() ?: return null
                'f' -> {
                    val bits = readInt() ?: return null
                    arguments += Float.fromBits(bits)
                }
                's' -> arguments += readString() ?: return null
                'T' -> arguments += true
                'F' -> arguments += false
                else -> return null
            }
        }
        return ParsedMessage(address, arguments)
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
