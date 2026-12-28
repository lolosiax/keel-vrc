package moe.lolosia.vrcft.osc

import kotlin.concurrent.Volatile
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import platform.posix.*

/**
 * VRCFT OSC 输出的 UDP 接收器：只绑定 127.0.0.1，端口传 0 时由系统分配（[boundPort] 为实际端口）。
 * 解析数据包后把 `/avatar/parameters/` 下的参数交给 [onMessages]，只负责收包与协议解析。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrcftOscReceiver(
    private val ctx: PluginContext,
    private val port: Int,
    private val onMessages: suspend (List<VrcftOscPacket>) -> Unit,
    private val onStatusChanged: () -> Unit,
) {
    @Volatile
    var listening: Boolean = false
        private set

    /** 实际绑定的本机 UDP 端口（[port] 为 0 时由系统分配）。 */
    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var packetsReceived: Long = 0
        private set

    @Volatile
    private var lastPacketMark: TimeMark? = null

    private var receiveJob: Job? = null
    private var receiveFd: ULong = invalidSocket()

    /** 距离上一个数据包的毫秒数；-1 表示尚未收到。 */
    fun lastPacketAgeMs(): Long = lastPacketMark?.elapsedNow()?.inWholeMilliseconds ?: -1L

    fun start() {
        if (receiveJob?.isActive == true) return
        if (port !in 0..65535) {
            lastError = "VRCFT 监听端口无效：$port"
            Log.error(lastError)
            onStatusChanged()
            return
        }
        if (!wsaStartup()) {
            lastError = "Winsock 初始化失败"
            Log.error("VRCFT OSC 接收器启动失败：$lastError")
            onStatusChanged()
            return
        }
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) {
            lastError = "创建 VRCFT 接收 socket 失败"
            Log.error("VRCFT OSC 接收器启动失败：$lastError")
            onStatusChanged()
            return
        }
        if (!bindLoopbackUdp(fd, port)) {
            closesocket(fd)
            lastError = "VRCFT 监听端口 $port 绑定失败（可能被占用）"
            Log.error("VRCFT OSC 接收器启动失败：$lastError")
            onStatusChanged()
            return
        }
        val actual = boundPortOf(fd)
        if (actual <= 0) {
            closesocket(fd)
            lastError = "读取 VRCFT 监听端口失败"
            Log.error("VRCFT OSC 接收器启动失败：$lastError")
            onStatusChanged()
            return
        }
        setNonBlocking(fd)
        receiveFd = fd
        boundPort = actual
        listening = true
        lastError = ""
        onStatusChanged()
        receiveJob = ctx.scope.launch(ctx.dispatchers.io) { receiveLoop(fd) }
        Log.info("VRCFT OSC 监听已启动：127.0.0.1:$actual")
    }

    fun stop() {
        receiveJob?.cancel()
        receiveJob = null
        val fd = receiveFd
        receiveFd = invalidSocket()
        if (fd.toLong() >= 0) {
            runCatching { closesocket(fd) }
        }
        boundPort = 0
        if (listening) {
            listening = false
            onStatusChanged()
        }
    }

    private suspend fun receiveLoop(fd: ULong) {
        val buffer = ByteArray(64 * 1024)
        while (ctx.scope.isActive && receiveFd == fd) {
            val count = buffer.usePinned { pinned ->
                recv(fd, pinned.addressOf(0), buffer.size, 0).toInt()
            }
            if (count <= 0) {
                delay(POLL_INTERVAL_MS)
                continue
            }
            packetsReceived += 1
            lastPacketMark = TimeSource.Monotonic.markNow()
            val messages = OscPacket.parse(buffer.copyOf(count))
            if (messages.isNotEmpty()) onMessages(messages)
        }
    }

    private fun wsaStartup(): Boolean = memScoped {
        val data = alloc<WSADATA>()
        WSAStartup(0x0202u, data.ptr) == 0
    }

    private fun bindLoopbackUdp(fd: ULong, port: Int): Boolean = memScoped {
        val address = alloc<sockaddr_in>()
        memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
        address.sin_family = AF_INET.convert()
        address.sin_port = htons(port.toShort()).toUShort()
        address.sin_addr.S_un.S_addr = inet_addr("127.0.0.1").convert()
        bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) == 0
    }

    private fun boundPortOf(fd: ULong): Int = memScoped {
        val address = alloc<sockaddr_in>()
        val length = alloc<IntVar>()
        length.value = sizeOf<sockaddr_in>().toInt()
        if (getsockname(fd, address.ptr.reinterpret(), length.ptr) != 0) return@memScoped 0
        // sin_port 是网络字节序（小端机器上按 UShort 读出后高低字节互换）
        val raw = address.sin_port.toInt()
        ((raw and 0xFF) shl 8) or ((raw shr 8) and 0xFF)
    }

    private fun setNonBlocking(fd: ULong): Boolean = memScoped {
        val mode = alloc<UIntVar>()
        mode.value = 1u
        ioctlsocket(fd, FIONBIO.toInt(), mode.ptr) == 0
    }

    private fun invalidSocket(): ULong = ULong.MAX_VALUE

    companion object {
        private const val POLL_INTERVAL_MS = 5L

        /** 让系统分配一个当前空闲的本机 UDP 端口，用于把 VRCFT 的 OSC 输入端口指过去。 */
        fun allocateLoopbackPort(): Int {
            if (!memScoped {
                    val data = alloc<WSADATA>()
                    WSAStartup(0x0202u, data.ptr) == 0
                }
            ) return 0
            val fd = socket(AF_INET, SOCK_DGRAM, 0)
            if (fd.toLong() < 0) return 0
            try {
                val ok = memScoped {
                    val address = alloc<sockaddr_in>()
                    memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
                    address.sin_family = AF_INET.convert()
                    address.sin_port = htons(0.toShort()).toUShort()
                    address.sin_addr.S_un.S_addr = inet_addr("127.0.0.1").convert()
                    bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().toInt()) == 0
                }
                if (!ok) return 0
                val result = memScoped {
                    val address = alloc<sockaddr_in>()
                    val length = alloc<IntVar>()
                    length.value = sizeOf<sockaddr_in>().toInt()
                    if (getsockname(fd, address.ptr.reinterpret(), length.ptr) != 0) return@memScoped 0
                    val raw = address.sin_port.toInt()
                    ((raw and 0xFF) shl 8) or ((raw shr 8) and 0xFF)
                }
                return result
            } finally {
                closesocket(fd)
            }
        }
    }
}
