package moe.lolosia.vrcpanel.osc

import kotlin.concurrent.Volatile
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import platform.posix.*

/**
 * OSCQuery 服务端：通过 mDNS 广告自己，并提供 HTTP 的 OSCQuery 树。
 *
 * VRChat 发现本服务后会按树里申请（ACCESS=2）的端点向 [oscPort] 推送只读数据：
 * `/tracking/vrsystem/head/pose`、`/tracking/vrsystem/leftwrist/pose`、`/tracking/vrsystem/rightwrist/pose`。
 * OSC 数据仍走 [OscService] 已有的固定 UDP 接收端口，本服务只额外占用一个本机随机 TCP 端口用于 HTTP 查询。
 */
@OptIn(ExperimentalForeignApi::class)
internal class OscQueryService(
    private val ctx: PluginContext,
    private val oscPort: Int,
    private val onStatusChanged: () -> Unit = {},
) {

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var httpPort: Int = 0
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    private var httpFd: ULong = INVALID_SOCKET

    @Volatile
    private var mdnsFd: ULong = INVALID_SOCKET

    private var httpJob: Job? = null
    private var mdnsJob: Job? = null

    fun start() {
        if (running) return
        lastError = ""
        val http = socket(AF_INET, SOCK_STREAM, 0)
        if (http.toLong() < 0) {
            fail("创建 OSCQuery HTTP socket 失败")
            return
        }
        val port = bindHttp(http)
        if (port <= 0) {
            runCatching { closesocket(http) }
            fail("OSCQuery HTTP 端口绑定失败")
            return
        }
        val mdns = socket(AF_INET, SOCK_DGRAM, 0)
        if (mdns.toLong() < 0) {
            runCatching { closesocket(http) }
            fail("创建 OSCQuery mDNS socket 失败")
            return
        }
        if (!bindMdns(mdns)) {
            runCatching { closesocket(http) }
            runCatching { closesocket(mdns) }
            fail("OSCQuery mDNS（UDP 5353）启动失败，端口可能被占用")
            return
        }
        httpFd = http
        mdnsFd = mdns
        httpPort = port
        running = true
        httpJob = ctx.scope.launch(ctx.dispatchers.io) { httpLoop(http) }
        mdnsJob = ctx.scope.launch(ctx.dispatchers.io) { mdnsLoop(mdns) }
        Log.info("OSCQuery 已启动：$INSTANCE http=127.0.0.1:$port OSC=127.0.0.1:$oscPort")
        onStatusChanged()
    }

    fun stop() {
        if (!running && httpFd == INVALID_SOCKET && mdnsFd == INVALID_SOCKET) return
        running = false
        httpJob?.cancel()
        httpJob = null
        mdnsJob?.cancel()
        mdnsJob = null
        closeSocket(httpFd.also { httpFd = INVALID_SOCKET })
        closeSocket(mdnsFd.also { mdnsFd = INVALID_SOCKET })
        httpPort = 0
        onStatusChanged()
    }

    /** 供状态提示使用的简短说明；未启动或失败时给出原因。 */
    fun statusNote(): String = when {
        running -> "OSCQuery :$httpPort"
        lastError.isNotBlank() -> "OSCQuery 未广播（$lastError）"
        else -> ""
    }

    private fun fail(message: String) {
        lastError = message
        running = false
        httpPort = 0
        Log.error(message)
        onStatusChanged()
    }

    private fun bindHttp(fd: ULong): Int = memScoped {
        val address = alloc<sockaddr_in>()
        memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
        address.sin_family = AF_INET.convert()
        address.sin_port = 0u
        address.sin_addr.S_un.S_addr = inet_addr("127.0.0.1").convert()
        if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) != 0) return@memScoped -1
        if (listen(fd, 8) != 0) return@memScoped -1
        val actual = alloc<sockaddr_in>()
        val length = alloc<IntVar>()
        length.value = sizeOf<sockaddr_in>().toInt()
        if (getsockname(fd, actual.ptr.reinterpret(), length.ptr) != 0) return@memScoped -1
        setNonBlocking(fd)
        portFromNetwork(actual.sin_port)
    }

    private fun bindMdns(fd: ULong): Boolean = memScoped {
        setSockOptInt(fd, OPT_SOL_SOCKET, OPT_SO_REUSEADDR, 1)
        val address = alloc<sockaddr_in>()
        memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
        address.sin_family = AF_INET.convert()
        address.sin_port = htons(MDNS_PORT.toShort()).toUShort()
        address.sin_addr.S_un.S_addr = inet_addr("0.0.0.0").convert()
        if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) != 0) return@memScoped false
        setSockOptInt(fd, OPT_IPPROTO_IP, OPT_IP_MULTICAST_TTL, 255)
        setSockOptInt(fd, OPT_IPPROTO_IP, OPT_IP_MULTICAST_LOOP, 1)
        joinMulticast(fd, byteArrayOf(0, 0, 0, 0))
        joinMulticast(fd, byteArrayOf(127, 0, 0, 1))
        setNonBlocking(fd)
        true
    }

    private fun joinMulticast(fd: ULong, interfaceAddress: ByteArray): Boolean = memScoped {
        val request = ByteArray(8)
        request[0] = 224.toByte()
        request[1] = 0
        request[2] = 0
        request[3] = 251.toByte()
        interfaceAddress.copyInto(request, 4)
        request.usePinned { pinned ->
            setsockopt(fd, OPT_IPPROTO_IP, OPT_IP_ADD_MEMBERSHIP, pinned.addressOf(0), request.size) == 0
        }
    }

    private fun setSockOptInt(fd: ULong, level: Int, option: Int, value: Int): Boolean = memScoped {
        val v = alloc<IntVar>()
        v.value = value
        setsockopt(fd, level, option, v.ptr.reinterpret<ByteVar>(), sizeOf<IntVar>().toInt()) == 0
    }

    private suspend fun httpLoop(fd: ULong) {
        while (running && ctx.scope.isActive) {
            val client = accept(fd, null, null)
            if (client.toLong() < 0) {
                delay(15)
                continue
            }
            try {
                serveHttp(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 单个连接失败不影响后续请求
                Log.warn("OSCQuery HTTP 请求处理失败：${e.message ?: e::class.simpleName}")
            } finally {
                runCatching { closesocket(client) }
            }
        }
    }

    private suspend fun serveHttp(client: ULong) {
        setNonBlocking(client)
        val request = ByteArray(8192)
        var used = 0
        val started = TimeSource.Monotonic.markNow()
        while (started.elapsedNow().inWholeMilliseconds < 800L && used < request.size) {
            val count = request.usePinned { pinned ->
                recv(client, pinned.addressOf(used), request.size - used, 0)
            }.toInt()
            if (count > 0) {
                used += count
                if (indexOfHeaderEnd(request, used) >= 0) break
            } else if (count == 0) {
                break
            } else {
                delay(2)
            }
        }
        if (used <= 0) return
        val requestLine = request.decodeToString(0, used).substringBefore("\r\n")
        val target = requestLine.split(' ').getOrNull(1).orEmpty()
        val body = if (target.contains("HOST_INFO", ignoreCase = true)) hostInfoJson() else treeJson()
        val data = body.encodeToByteArray()
        val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n"
            .encodeToByteArray()
        sendAll(client, header + data)
    }

    private fun indexOfHeaderEnd(bytes: ByteArray, length: Int): Int {
        for (i in 0..length - 4) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private suspend fun sendAll(client: ULong, data: ByteArray) {
        var offset = 0
        val started = TimeSource.Monotonic.markNow()
        while (offset < data.size && started.elapsedNow().inWholeMilliseconds < 1000L) {
            val sent = data.usePinned { pinned ->
                send(client, pinned.addressOf(offset), data.size - offset, 0)
            }.toInt()
            if (sent > 0) {
                offset += sent
            } else {
                delay(2)
            }
        }
    }

    private suspend fun mdnsLoop(fd: ULong) {
        val response = OscQueryDns.buildResponse(INSTANCE, HOST, httpPort, oscPort)
        val buffer = ByteArray(2048)
        val started = TimeSource.Monotonic.markNow()
        var nextAnnounce = 0L
        while (running && ctx.scope.isActive) {
            val elapsed = started.elapsedNow().inWholeMilliseconds
            if (elapsed >= nextAnnounce) {
                sendUdp(fd, response, MDNS_MULTICAST_ADDRESS, MDNS_PORT)
                nextAnnounce = when {
                    nextAnnounce == 0L -> 500L
                    nextAnnounce < 2000L -> 2000L
                    else -> nextAnnounce + 10_000L
                }
            }
            val received = receivePacket(fd, buffer)
            if (received == null) {
                delay(15)
                continue
            }
            val questions = OscQueryDns.parseQuestions(received.packet)
            if (questions.isNotEmpty() && OscQueryDns.matches(questions, INSTANCE, HOST)) {
                sendUdp(fd, response, MDNS_MULTICAST_ADDRESS, MDNS_PORT)
                if (received.port != 0.toUShort()) sendUdpToPeer(fd, response, received.address, received.port)
            }
        }
    }

    private class MdnsPacket(val packet: ByteArray, val address: Long, val port: UShort)

    private fun receivePacket(fd: ULong, buffer: ByteArray): MdnsPacket? = memScoped {
        val source = alloc<sockaddr_in>()
        val length = alloc<IntVar>()
        length.value = sizeOf<sockaddr_in>().toInt()
        val count = buffer.usePinned { pinned ->
            recvfrom(fd, pinned.addressOf(0), buffer.size, 0, source.ptr.reinterpret(), length.ptr)
        }.toInt()
        if (count <= 0) return@memScoped null
        MdnsPacket(buffer.copyOf(count), source.sin_addr.S_un.S_addr.toLong(), source.sin_port)
    }

    private fun sendUdpToPeer(fd: ULong, data: ByteArray, address: Long, port: UShort): Boolean = memScoped {
        val destination = alloc<sockaddr_in>()
        memset(destination.ptr, 0, sizeOf<sockaddr_in>().convert())
        destination.sin_family = AF_INET.convert()
        destination.sin_port = port
        destination.sin_addr.S_un.S_addr = address.convert()
        sendTo(fd, data, destination.ptr.reinterpret())
    }

    private fun sendUdp(fd: ULong, data: ByteArray, host: String, port: Int): Boolean = memScoped {
        val destination = alloc<sockaddr_in>()
        memset(destination.ptr, 0, sizeOf<sockaddr_in>().convert())
        destination.sin_family = AF_INET.convert()
        destination.sin_port = htons(port.toShort()).toUShort()
        destination.sin_addr.S_un.S_addr = inet_addr(host).convert()
        sendTo(fd, data, destination.ptr.reinterpret())
    }

    private fun sendTo(fd: ULong, data: ByteArray, destination: CPointer<sockaddr>) : Boolean {
        val sent = data.usePinned { pinned ->
            sendto(fd, pinned.addressOf(0), data.size, 0, destination, sizeOf<sockaddr_in>().toInt())
        }
        return sent >= 0
    }

    private fun closeSocket(fd: ULong) {
        if (fd != INVALID_SOCKET) runCatching { closesocket(fd) }
    }

    private fun setNonBlocking(fd: ULong): Boolean = memScoped {
        val mode = alloc<UIntVar>()
        mode.value = 1u
        ioctlsocket(fd, FIONBIO.toInt(), mode.ptr) == 0
    }

    private fun portFromNetwork(port: UShort): Int {
        val value = port.toInt()
        return ((value and 0xFF) shl 8) or ((value shr 8) and 0xFF)
    }

    private fun hostInfoJson(): String =
        """{"NAME":"$INSTANCE","EXTENSIONS":{"ACCESS":true,"CLIPMODE":false,"RANGE":true,"TYPE":true,"VALUE":true},"OSC_IP":"127.0.0.1","OSC_PORT":$oscPort,"OSC_TRANSPORT":"UDP"}"""

    private fun treeJson(): String = buildString {
        append("""{"FULL_PATH":"/","ACCESS":0,"DESCRIPTION":"$INSTANCE","CONTENTS":{""")
        append(""""tracking":{"FULL_PATH":"/tracking","ACCESS":0,"CONTENTS":{""")
        append(""""vrsystem":{"FULL_PATH":"/tracking/vrsystem","ACCESS":0,"CONTENTS":{""")
        append(""""head":{"FULL_PATH":"/tracking/vrsystem/head","ACCESS":0,"CONTENTS":{"pose":{"FULL_PATH":"/tracking/vrsystem/head/pose","ACCESS":2,"TYPE":"ffffff"}}},""")
        append(""""leftwrist":{"FULL_PATH":"/tracking/vrsystem/leftwrist","ACCESS":0,"CONTENTS":{"pose":{"FULL_PATH":"/tracking/vrsystem/leftwrist/pose","ACCESS":2,"TYPE":"ffffff"}}},""")
        append(""""rightwrist":{"FULL_PATH":"/tracking/vrsystem/rightwrist","ACCESS":0,"CONTENTS":{"pose":{"FULL_PATH":"/tracking/vrsystem/rightwrist/pose","ACCESS":2,"TYPE":"ffffff"}}}""")
        append("}}}}}}")
    }

    private companion object {
        const val INSTANCE = "VrcPanel"
        const val HOST = "VrcPanel.local"
        const val MDNS_PORT = 5353
        const val MDNS_MULTICAST_ADDRESS = "224.0.0.251"
        const val OPT_SOL_SOCKET = 0xFFFF
        const val OPT_SO_REUSEADDR = 4
        const val OPT_IPPROTO_IP = 0
        const val OPT_IP_MULTICAST_TTL = 10
        const val OPT_IP_MULTICAST_LOOP = 11
        const val OPT_IP_ADD_MEMBERSHIP = 12
        val INVALID_SOCKET = ULong.MAX_VALUE
    }
}
