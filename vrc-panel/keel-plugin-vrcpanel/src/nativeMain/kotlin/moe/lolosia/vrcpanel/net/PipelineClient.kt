package moe.lolosia.vrcpanel.net

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import platform.winhttp.HINTERNET
import platform.winhttp.WinHttpCloseHandle
import platform.winhttp.WinHttpConnect
import platform.winhttp.WinHttpOpen
import platform.winhttp.WinHttpOpenRequest
import platform.winhttp.WinHttpQueryHeaders
import platform.winhttp.WinHttpReceiveResponse
import platform.winhttp.WinHttpSendRequest
import platform.winhttp.WinHttpSetOption
import platform.winhttp.WinHttpSetTimeouts
import platform.winhttp.WinHttpWebSocketCompleteUpgrade
import platform.winhttp.WinHttpWebSocketReceive
import platform.winhttp.WinHttpWebSocketClose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext

/**
 * VRChat Pipeline 实时 WebSocket 客户端（WinHTTP WebSocket）。
 *
 * 为什么不用 `ctx.http.openWebSocket`：Keel 的 WebSocketConnection 固定按
 * `{"event": "...", "data": ...}` 信封解码，而 VRChat Pipeline 帧是 `{"type": "...", "content": "..."}`，
 * 原始载荷会被丢弃；这里用系统 WinHTTP 直接收发文本帧，并在项目记忆中记录该限制。
 *
 * 断线按 5s → 10s → … → 60s 指数退避重连；令牌只从 `GET /auth` 取，不写日志。
 */
@OptIn(ExperimentalForeignApi::class)
internal class PipelineClient(
    private val ctx: PluginContext,
    private val api: VrcApi,
    private val proxyProvider: () -> String,
    private val onEvent: suspend (String, JsonObject) -> Unit,
    private val onStateChanged: () -> Unit,
) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    @Volatile
    private var stopped = true

    @Volatile
    var connected: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        stopped = false
        job = ctx.scope.launch(ctx.dispatchers.io) { runLoop() }
    }

    fun stop() {
        stopped = true
        job?.cancel()
        job = null
        if (connected) {
            connected = false
            onStateChanged()
        }
    }

    private suspend fun runLoop() {
        var backoff = 5_000L
        while (!stopped && ctx.scope.isActive) {
            try {
                val token = api.fetchAuthToken()
                lastError = ""
                Log.info("Pipeline 正在连接 VRChat 实时事件通道")
                connectAndRead(token)
                if (stopped) break
                lastError = "Pipeline 连接已断开"
                Log.warn("Pipeline 连接断开，${backoff}ms 后重连")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (stopped) break
                lastError = e.message ?: "Pipeline 连接失败"
                Log.error("Pipeline 连接失败，${backoff}ms 后重连", cause = e)
            } finally {
                if (connected) {
                    connected = false
                    onStateChanged()
                }
            }
            if (stopped) break
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private suspend fun connectAndRead(token: String) {
        val handles = ConnectHandles()
        try {
            val path = "/?auth=${encodeQuery(token)}"
            val proxy = proxyProvider().trim()
            val opened = memScoped {
                val agent = wide("VRC Panel/0.1.0")
                val host = wide("pipeline.vrchat.cloud")
                val objectName = wide(path)
                val method = wide("GET")
                val accessType = if (proxy.isEmpty()) WINHTTP_ACCESS_TYPE_NO_PROXY else WINHTTP_ACCESS_TYPE_NAMED_PROXY
                val proxyWide = if (proxy.isEmpty()) null else wide(proxy)

                val session = WinHttpOpen(agent, accessType, proxyWide, null, 0u)
                if (session == null) throw IllegalStateException("WinHttpOpen 失败 (${lastErrorCode()})")
                handles.session = session
                WinHttpSetTimeouts(session, 10_000, 10_000, 10_000, 2_000)

                val connect = WinHttpConnect(session, host, 443u.toUShort(), 0u)
                if (connect == null) throw IllegalStateException("WinHttpConnect 失败 (${lastErrorCode()})")
                handles.connect = connect

                val request = WinHttpOpenRequest(connect, method, objectName, null, null, null, WINHTTP_FLAG_SECURE)
                if (request == null) throw IllegalStateException("WinHttpOpenRequest 失败 (${lastErrorCode()})")
                handles.request = request

                if (WinHttpSetOption(request, WINHTTP_OPTION_UPGRADE_TO_WEB_SOCKET, null, 0u) == 0) {
                    throw IllegalStateException("WinHttpSetOption 升级 WebSocket 失败 (${lastErrorCode()})")
                }
                if (WinHttpSendRequest(request, null, 0u, null, 0u, 0u, 0u) == 0) {
                    throw IllegalStateException("WinHttpSendRequest 失败 (${lastErrorCode()})")
                }
                if (WinHttpReceiveResponse(request, null) == 0) {
                    throw IllegalStateException("WinHttpReceiveResponse 失败 (${lastErrorCode()})")
                }

                val status = alloc<UIntVar>()
                val size = alloc<UIntVar>()
                size.value = 4u
                WinHttpQueryHeaders(request, WINHTTP_QUERY_STATUS_CODE or WINHTTP_QUERY_FLAG_NUMBER, null, status.ptr, size.ptr, null)
                if (status.value != 101u) {
                    throw IllegalStateException("Pipeline 握手返回 HTTP ${status.value}")
                }

                val socket = WinHttpWebSocketCompleteUpgrade(request, 0uL)
                if (socket == null) throw IllegalStateException("升级 WebSocket 失败 (${lastErrorCode()})")
                handles.request = null
                WinHttpCloseHandle(request)
                handles.socket = socket
                socket
            }

            connected = true
            onStateChanged()
            Log.info("Pipeline 已连接")

            val buffer = ByteArray(64 * 1024)
            var pending = ByteArray(0)
            while (!stopped && ctx.scope.isActive) {
                val result = memScoped {
                    val read = alloc<UIntVar>()
                    val bufferType = alloc<UIntVar>()
                    val code = buffer.usePinned { pinned ->
                        WinHttpWebSocketReceive(
                            opened,
                            pinned.addressOf(0),
                            buffer.size.toUInt(),
                            read.ptr,
                            bufferType.ptr.reinterpret(),
                        )
                    }
                    if (code != 0u) {
                        return@memScoped ReceiveResult.TimeoutOrError(code, lastErrorCode())
                    }
                    val type = bufferType.value.toInt()
                    ReceiveResult.Chunk(read.value.toInt(), type)
                }
                when (result) {
                    is ReceiveResult.TimeoutOrError -> {
                        if (stopped) break
                        if (result.errorCode == ERROR_WINHTTP_TIMEOUT) continue
                        if (result.errorCode != 0u) {
                            throw IllegalStateException("Pipeline 接收失败 (${result.errorCode})")
                        }
                        continue
                    }
                    is ReceiveResult.Chunk -> {
                        val count = result.count
                        val type = result.type
                        if (count > 0) {
                            val chunk = buffer.copyOf(count)
                            pending = if (pending.isEmpty()) chunk else pending + chunk
                        }
                        val isMessage = type == 0 || type == 2 || type == 4
                        if (isMessage) {
                            if (pending.isNotEmpty()) {
                                val text = pending.decodeToString()
                                pending = ByteArray(0)
                                handleText(text)
                            }
                            if (type == 4) break
                        }
                    }
                }
            }
        } finally {
            handles.closeAll()
        }
    }

    private suspend fun handleText(text: String) {
        val element = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: Throwable) {
            Log.warn("Pipeline 推送帧解析失败（长度=${text.length}）：${e.message ?: e::class.simpleName}")
            return
        }
        if (element == null) {
            Log.warn("Pipeline 推送帧不是 JSON 对象（长度=${text.length}）")
            return
        }
        val type = (element["type"] as? JsonPrimitive)?.contentOrNull
        if (type.isNullOrBlank()) return
        val rawContent = element["content"]
        val content: JsonObject = when (rawContent) {
            is JsonObject -> rawContent
            is JsonPrimitive -> {
                val inner = rawContent.contentOrNull ?: return
                json.parseToJsonElement(inner) as? JsonObject ?: return
            }
            else -> return
        }
        onEvent(type, content)
    }

    private fun encodeQuery(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val code = byte.toInt() and 0xFF
            val allowed = code in 0x30..0x39 || code in 0x41..0x5A || code in 0x61..0x7A ||
                code == 0x2D || code == 0x5F || code == 0x2E || code == 0x7E
            if (allowed) append(code.toChar())
            else {
                append('%')
                append("0123456789ABCDEF"[code shr 4])
                append("0123456789ABCDEF"[code and 0x0F])
            }
        }
    }

    private fun lastErrorCode(): UInt {
        val code = platform.windows.GetLastError()
        return code
    }

    private sealed interface ReceiveResult {
        class Chunk(val count: Int, val type: Int) : ReceiveResult
        class TimeoutOrError(val code: UInt, val errorCode: UInt) : ReceiveResult
    }

    private class ConnectHandles {
        var session: HINTERNET? = null
        var connect: HINTERNET? = null
        var request: HINTERNET? = null
        var socket: HINTERNET? = null

        fun closeAll() {
            socket?.let { runCatching { WinHttpWebSocketClose(it, 1000u.toUShort(), null, 0u) } }
            socket?.let { runCatching { WinHttpCloseHandle(it) } }
            socket = null
            request?.let { runCatching { WinHttpCloseHandle(it) } }
            request = null
            connect?.let { runCatching { WinHttpCloseHandle(it) } }
            connect = null
            session?.let { runCatching { WinHttpCloseHandle(it) } }
            session = null
        }
    }

    private fun AutofreeScope.wide(text: String): CPointer<UShortVar> {
        val buffer = allocArray<UShortVar>(text.length + 1)
        for (i in text.indices) buffer[i] = text[i].code.toUShort()
        buffer[text.length] = 0u
        return buffer
    }

    companion object {
        private const val WINHTTP_ACCESS_TYPE_NO_PROXY = 1u
        private const val WINHTTP_ACCESS_TYPE_NAMED_PROXY = 3u
        private const val WINHTTP_FLAG_SECURE = 0x00800000u
        private const val WINHTTP_OPTION_UPGRADE_TO_WEB_SOCKET = 114u
        private const val WINHTTP_QUERY_STATUS_CODE = 19u
        private const val WINHTTP_QUERY_FLAG_NUMBER = 0x20000000u
        private const val ERROR_WINHTTP_TIMEOUT = 12002u
    }
}
