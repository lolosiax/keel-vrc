package moe.lolosia.vrcls.net

import kotlinx.cinterop.*
import kotlinx.coroutines.withContext
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcls.api.VrclsApiException
import platform.winhttp.HINTERNET
import platform.winhttp.WinHttpAddRequestHeaders
import platform.winhttp.WinHttpCloseHandle
import platform.winhttp.WinHttpConnect
import platform.winhttp.WinHttpOpen
import platform.winhttp.WinHttpOpenRequest
import platform.winhttp.WinHttpQueryDataAvailable
import platform.winhttp.WinHttpQueryHeaders
import platform.winhttp.WinHttpReadData
import platform.winhttp.WinHttpReceiveResponse
import platform.winhttp.WinHttpSendRequest
import platform.winhttp.WinHttpSetTimeouts

/**
 * VRCLS 自带的 HTTP(S) 传输（系统 WinHTTP）。
 *
 * Host 的 Ktor 引擎无法指定代理，这里允许显式代理（留空直连）。失败一律抛出
 * [VrclsApiException]（status=0 表示传输层错误）。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrclsHttp(
    private val ctx: PluginContext,
    private val proxyProvider: () -> String,
) {

    data class Response(
        val status: Int,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        fun text(): String = body.decodeToString()

        fun header(name: String): String = headers[name.lowercase()].orEmpty()
    }

    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray? = null,
        timeoutMillis: Long = 25_000,
    ): Response = withContext(ctx.dispatchers.io) {
        execute(method, url, headers, body, timeoutMillis)
    }

    private fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        timeoutMillis: Long,
    ): Response = memScoped {
        val secure = url.startsWith("https://", ignoreCase = true)
        val plain = url.startsWith("http://", ignoreCase = true)
        if (!secure && !plain) {
            throw VrclsApiException(0, "仅支持 HTTP(S) 目标：${url.take(40)}")
        }
        val rest = url.substringAfter("://")
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "/" else rest.substring(slash)
        val host = authority.substringBefore(':')
        val defaultPort = if (secure) 443 else 80
        val port = authority.substringAfter(':', defaultPort.toString()).toIntOrNull() ?: defaultPort

        val proxy = proxyProvider().trim()
        val accessType = if (proxy.isEmpty()) WINHTTP_ACCESS_TYPE_NO_PROXY else WINHTTP_ACCESS_TYPE_NAMED_PROXY
        val session = WinHttpOpen(
            wide(USER_AGENT),
            accessType,
            if (proxy.isEmpty()) null else wide(proxy),
            null,
            0u,
        ) ?: throw VrclsApiException(0, "WinHttpOpen 失败（${lastErrorCode()}）")
        try {
            val bounded = timeoutMillis.toInt().coerceIn(3_000, 60_000)
            WinHttpSetTimeouts(session, 8_000, 8_000, bounded, bounded)

            val connect = WinHttpConnect(session, wide(host), port.toUShort(), 0u)
                ?: throw VrclsApiException(0, "WinHttpConnect 失败（${lastErrorCode()}）")
            try {
                val request = WinHttpOpenRequest(
                    connect,
                    wide(method.uppercase()),
                    wide(path),
                    null,
                    null,
                    null,
                    if (secure) WINHTTP_FLAG_SECURE else 0u,
                ) ?: throw VrclsApiException(0, "WinHttpOpenRequest 失败（${lastErrorCode()}）")
                try {
                    val headerText = headers.entries
                        .filterNot {
                            it.key.equals("User-Agent", true) ||
                                it.key.equals("Host", true) ||
                                it.key.equals("Content-Length", true)
                        }
                        .joinToString("\r\n") { "${it.key}: ${it.value}" }
                    if (headerText.isNotEmpty()) {
                        val headerWide = wide(headerText)
                        val added = WinHttpAddRequestHeaders(
                            request,
                            headerWide,
                            headerText.length.toUInt(),
                            WINHTTP_ADDREQ_FLAG_ADD or WINHTTP_ADDREQ_FLAG_REPLACE,
                        )
                        if (added == 0) {
                            throw VrclsApiException(0, "WinHttpAddRequestHeaders 失败（${lastErrorCode()}）")
                        }
                    }

                    val bodyLength = body?.size ?: 0
                    val sent = if (body != null && bodyLength > 0) {
                        body.usePinned { pinned ->
                            WinHttpSendRequest(
                                request,
                                null,
                                0u,
                                pinned.addressOf(0),
                                bodyLength.toUInt(),
                                bodyLength.toUInt(),
                                0u,
                            )
                        }
                    } else {
                        WinHttpSendRequest(request, null, 0u, null, 0u, 0u, 0u)
                    }
                    if (sent == 0) throw VrclsApiException(0, "WinHttpSendRequest 失败（${lastErrorCode()}）")
                    if (WinHttpReceiveResponse(request, null) == 0) {
                        throw VrclsApiException(0, "WinHttpReceiveResponse 失败（${lastErrorCode()}）")
                    }

                    val status = alloc<UIntVar>()
                    val statusSize = alloc<UIntVar>()
                    statusSize.value = 4u
                    WinHttpQueryHeaders(
                        request,
                        WINHTTP_QUERY_STATUS_CODE or WINHTTP_QUERY_FLAG_NUMBER,
                        null,
                        status.ptr,
                        statusSize.ptr,
                        null,
                    )
                    val responseHeaders = queryRawHeaders(request)

                    val chunks = mutableListOf<ByteArray>()
                    var total = 0
                    val buffer = ByteArray(16 * 1024)
                    val available = alloc<UIntVar>()
                    while (WinHttpQueryDataAvailable(request, available.ptr) != 0) {
                        var remaining = available.value.toInt()
                        if (remaining <= 0) break
                        while (remaining > 0) {
                            val toRead = minOf(remaining, buffer.size)
                            val read = alloc<UIntVar>()
                            val ok = buffer.usePinned { pinned ->
                                WinHttpReadData(request, pinned.addressOf(0), toRead.toUInt(), read.ptr)
                            }
                            val count = read.value.toInt()
                            if (ok == 0 || count <= 0) {
                                remaining = 0
                                break
                            }
                            if (total + count > MAX_BODY_BYTES) {
                                throw VrclsApiException(0, "响应体超过 ${MAX_BODY_BYTES / 1024 / 1024}MB 上限")
                            }
                            chunks += buffer.copyOf(count)
                            total += count
                            remaining -= count
                        }
                    }
                    val combined = ByteArray(total)
                    var offset = 0
                    for (chunk in chunks) {
                        chunk.copyInto(combined, offset)
                        offset += chunk.size
                    }
                    Response(status.value.toInt(), responseHeaders, combined)
                } finally {
                    WinHttpCloseHandle(request)
                }
            } finally {
                WinHttpCloseHandle(connect)
            }
        } finally {
            WinHttpCloseHandle(session)
        }
    }

    private fun AutofreeScope.queryRawHeaders(request: HINTERNET): Map<String, String> {
        val needed = alloc<UIntVar>()
        WinHttpQueryHeaders(request, WINHTTP_QUERY_RAW_HEADERS_CRLF, null, null, needed.ptr, null)
        if (needed.value <= 2u || needed.value > 256u * 1024u) return emptyMap()
        val chars = (needed.value / 2u).toInt() + 2
        val buffer = allocArray<UShortVar>(chars)
        if (WinHttpQueryHeaders(request, WINHTTP_QUERY_RAW_HEADERS_CRLF, null, buffer, needed.ptr, null) == 0) {
            return emptyMap()
        }
        val raw = buffer.toKString()
        val result = linkedMapOf<String, String>()
        for (line in raw.split("\r\n")) {
            val index = line.indexOf(':')
            if (index <= 0) continue
            val name = line.substring(0, index).trim().lowercase()
            val value = line.substring(index + 1).trim()
            if (name.isEmpty()) continue
            val existing = result[name]
            result[name] = if (existing == null) value else "$existing,$value"
        }
        return result
    }

    private fun AutofreeScope.wide(text: String): CPointer<UShortVar> {
        val buffer = allocArray<UShortVar>(text.length + 1)
        for (i in text.indices) buffer[i] = text[i].code.toUShort()
        buffer[text.length] = 0u
        return buffer
    }

    private fun lastErrorCode(): UInt = platform.windows.GetLastError()

    companion object {
        private const val USER_AGENT = "VRCLS Keel Plugin/0.1.0 (lolosia)"
        private const val WINHTTP_ACCESS_TYPE_NO_PROXY = 1u
        private const val WINHTTP_ACCESS_TYPE_NAMED_PROXY = 3u
        private const val WINHTTP_FLAG_SECURE = 0x00800000u
        private const val WINHTTP_ADDREQ_FLAG_ADD = 0x20000000u
        private const val WINHTTP_ADDREQ_FLAG_REPLACE = 0x80000000u
        private const val WINHTTP_QUERY_STATUS_CODE = 19u
        private const val WINHTTP_QUERY_FLAG_NUMBER = 0x20000000u
        private const val WINHTTP_QUERY_RAW_HEADERS_CRLF = 22u
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
    }
}
