package moe.lolosia.vrcpanel.net

import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext

/**
 * VRChat API 客户端（参考 VRCX 的请求与登录机制，独立实现，不依赖 VRCX 运行）。
 *
 * - 登录：`GET /auth/user` + Basic（用户名/密码按 encodeURIComponent 处理）→ 2FA 验证；
 * - 会话：只保存服务端下发的 `auth` / `twoFactorAuth` Cookie，由调用方 DPAPI 加密落盘；
 * - 好友：`GET /auth/user/friends?offline=false` 分页拉取，429/5xx 指数退避；
 * - 日志：请求一律 `noLog = true`，不把 Cookie / 令牌 / 好友响应写进宿主日志。
 */
internal class VrcApi(ctx: PluginContext, proxyProvider: () -> String) {

    private val transport = WinHttpTransport(ctx, proxyProvider)

    class ApiException(val status: Int, message: String, cause: Throwable? = null) : Exception(message, cause)

    data class Outcome(
        val user: JsonObject? = null,
        val twoFactorMethods: List<String> = emptyList(),
        val error: String = "",
    )

    private class HttpResult(
        val status: Int,
        val text: String,
        val json: JsonElement?,
        val headers: Map<String, String>,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    private val cookies = linkedMapOf<String, String>()
    private val trackedCookieNames = listOf("auth", "twoFactorAuth")

    fun clearCookies() {
        cookies.clear()
    }

    fun cookieSnapshot(): Map<String, String> = LinkedHashMap(cookies)

    fun restoreCookies(values: Map<String, String>) {
        cookies.clear()
        values.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) cookies[name] = value
        }
    }

    fun hasSession(): Boolean = cookies["auth"].orEmpty().isNotBlank()

    /** 公共配置接口：不需要登录，用来测试网络与接口可达性。 */
    suspend fun checkConfig(): String {
        return try {
            val result = call("GET", "config")
            if (result.status in 200..299) "" else errorMessage(result)
        } catch (e: Throwable) {
            e.message ?: "网络不可达"
        }
    }

    suspend fun login(username: String, password: String): Outcome {
        cookies.clear()
        val result = call("GET", "auth/user", basic = basicAuth(username, password))
        return parseAuthOutcome(result)
    }

    suspend fun verifyTwoFactor(code: String, method: String): Outcome {
        val path = when (method) {
            "otp" -> "auth/twofactorauth/otp/verify"
            "emailOtp", "email" -> "auth/twofactorauth/emailotp/verify"
            else -> "auth/twofactorauth/totp/verify"
        }
        val normalized = if (method == "otp") normalizeOtp(code) else code.trim()
        val body = buildJsonObject { put("code", normalized) }
        val result = call("POST", path, body = body)
        if (result.status !in 200..299) return Outcome(error = errorMessage(result))
        return fetchCurrentUser()
    }

    suspend fun fetchCurrentUser(): Outcome {
        if (!hasSession()) return Outcome(error = "尚未登录")
        val result = call("GET", "auth/user")
        return parseAuthOutcome(result)
    }

    private fun parseAuthOutcome(result: HttpResult): Outcome {
        if (result.status !in 200..299) return Outcome(error = errorMessage(result))
        val obj = result.json as? JsonObject ?: return Outcome(error = "登录响应格式异常")
        val methods = (obj["requiresTwoFactorAuth"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.ifEmpty { null }
        if (methods != null) return Outcome(twoFactorMethods = methods)
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull
        val displayName = (obj["displayName"] as? JsonPrimitive)?.contentOrNull
        if (id.isNullOrBlank() && displayName.isNullOrBlank()) {
            return Outcome(error = "登录响应缺少用户信息")
        }
        return Outcome(user = obj)
    }

    /** Pipeline 建连令牌：`GET /auth` 返回 `{ ok, token }`，随后连 `wss://pipeline.vrchat.cloud/?auth=<token>`。 */
    suspend fun fetchAuthToken(): String {
        val result = callWithRetry("GET", "auth")
        if (result.status !in 200..299) throw ApiException(result.status, errorMessage(result))
        val token = ((result.json as? JsonObject)?.get("token") as? JsonPrimitive)?.contentOrNull
        if (token.isNullOrBlank()) throw ApiException(result.status, "Pipeline 令牌为空")
        return token
    }

    suspend fun fetchOnlineFriends(): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        val pageSize = 50
        var offset = 0
        var pages = 0
        while (offset <= 7500 && pages < 30) {
            val response = callWithRetry(
                "GET",
                "auth/user/friends",
                query = mapOf("offline" to "false", "n" to pageSize.toString(), "offset" to offset.toString()),
            )
            if (response.status == 401) throw ApiException(401, "登录已过期，请重新登录")
            if (response.status !in 200..299) throw ApiException(response.status, errorMessage(response))
            val array = response.json as? JsonArray ?: break
            val items = array.mapNotNull { it as? JsonObject }
                .filter { (it["id"] as? JsonPrimitive)?.contentOrNull != null }
            result += items
            if (array.size < pageSize) break
            offset += pageSize
            pages += 1
            delay(120)
        }
        return result
    }

    suspend fun fetchWorld(worldId: String): JsonObject? {
        val response = callWithRetry("GET", "worlds/${encodeUriComponent(worldId)}")
        if (response.status == 404) return null
        if (response.status !in 200..299) throw ApiException(response.status, errorMessage(response))
        return response.json as? JsonObject
    }

    suspend fun requestInvite(userId: String): String {
        val body = buildJsonObject {
            put("message", "")
            put("platform", "standalonewindows")
        }
        val response = callWithRetry("POST", "requestInvite/${encodeUriComponent(userId)}", body = body)
        return if (response.status in 200..299) "" else errorMessage(response)
    }

    suspend fun inviteMyself(location: String): String {
        val body = buildJsonObject { put("message", "") }
        val response = callWithRetry("POST", "invite/myself/to/${encodePath(location)}", body = body)
        return if (response.status in 200..299) "" else errorMessage(response)
    }

    private suspend fun callWithRetry(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonElement? = null,
        basic: String? = null,
    ): HttpResult {
        var attempt = 0
        while (true) {
            val result = try {
                call(method, path, query, body, basic)
            } catch (e: Throwable) {
                if (e is ApiException) throw e
                if (attempt >= 4) throw ApiException(0, e.message ?: "网络请求失败", e)
                Log.warn(
                    "VRChat API 请求失败（$method /$path），${1000L shl attempt}ms 后重试" +
                        "（第 ${attempt + 1} 次）：${e.message ?: e::class.simpleName}",
                )
                delay(1000L shl attempt)
                attempt += 1
                continue
            }
            if (result.status == 429 || result.status == 502 || result.status == 503 || result.status == 504) {
                if (attempt >= 5) return result
                val retryAfter = headerIgnoreCase(result.headers, "retry-after")?.trim()?.toLongOrNull()
                val waitMillis = when {
                    retryAfter != null && retryAfter > 0 -> minOf(retryAfter * 1000L, 30_000L)
                    else -> minOf(1000L shl attempt, 15_000L)
                }
                Log.warn("VRChat API 返回 ${result.status}，${waitMillis}ms 后重试（第 ${attempt + 1} 次）")
                delay(waitMillis)
                attempt += 1
                continue
            }
            return result
        }
    }

    private suspend fun call(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonElement? = null,
        basic: String? = null,
    ): HttpResult {
        val headers = linkedMapOf<String, String>()
        headers["User-Agent"] = USER_AGENT
        headers["Accept"] = "application/json"
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        if (cookieHeader.isNotEmpty()) headers["Cookie"] = cookieHeader
        if (basic != null) headers["Authorization"] = "Basic $basic"
        if (body != null) headers["Content-Type"] = "application/json;charset=utf-8"

        val response = try {
            transport.request(
                method = method,
                url = BASE_URL + buildUrl(path, query),
                headers = headers,
                body = body?.toString()?.encodeToByteArray(),
                timeoutMillis = 25_000,
            )
        } catch (e: ApiException) {
            throw e
        } catch (e: Throwable) {
            throw ApiException(0, e.message ?: "网络请求失败", e)
        }
        captureCookies(response.headers)
        val text = response.body.decodeToString()
        val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull()
        return HttpResult(response.status, text, parsed, response.headers)
    }

    private fun captureCookies(responseHeaders: Map<String, String>) {
        val setCookie = headerIgnoreCase(responseHeaders, "set-cookie") ?: return
        for (name in trackedCookieNames) {
            val pattern = Regex("(?:^|[,;]\\s*)${Regex.escape(name)}=([^;,\\s]+)")
            val match = pattern.find(setCookie) ?: continue
            val value = match.groupValues[1]
            if (value.isNotBlank()) cookies[name] = value
        }
    }

    private fun errorMessage(result: HttpResult): String {
        val obj = result.json as? JsonObject
        val error = obj?.get("error")
        val raw = when (error) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> error.contentOrNull
            else -> null
        }
        val message = raw?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
            ?: result.text.take(160).ifBlank { "HTTP ${result.status}" }
        return if (result.status != 0) "[${result.status}] $message" else message
    }

    private fun buildUrl(path: String, query: Map<String, String>): String {
        if (query.isEmpty()) return "/$path"
        return "/$path?" + query.entries.joinToString("&") { (name, value) ->
            "${encodeUriComponent(name)}=${encodeUriComponent(value)}"
        }
    }

    private fun headerIgnoreCase(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun normalizeOtp(code: String): String {
        val cleaned = code.trim().filter { it.isLetterOrDigit() }
        return if (cleaned.length == 8) "${cleaned.take(4)}-${cleaned.drop(4)}" else code.trim()
    }

    private fun basicAuth(username: String, password: String): String {
        val raw = "${encodeUriComponent(username)}:${encodeUriComponent(password)}"
        return base64(raw.encodeToByteArray())
    }

    private fun encodePath(value: String): String = encodeUriComponent(value).replace("%3A", ":")

    private fun encodeUriComponent(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val code = byte.toInt() and 0xFF
            val allowed = code in 0x30..0x39 || code in 0x41..0x5A || code in 0x61..0x7A ||
                code == 0x2D || code == 0x5F || code == 0x2E || code == 0x7E ||
                code == 0x21 || code == 0x2A || code == 0x27 || code == 0x28 || code == 0x29
            if (allowed) append(code.toChar())
            else {
                append('%')
                append(HEX[code shr 4])
                append(HEX[code and 0x0F])
            }
        }
    }

    private fun base64(input: ByteArray): String {
        val out = StringBuilder((input.size + 2) / 3 * 4)
        var index = 0
        while (index < input.size) {
            val b0 = input[index++].toInt() and 0xFF
            val b1 = if (index < input.size) input[index++].toInt() and 0xFF else -1
            val b2 = if (index < input.size) input[index++].toInt() and 0xFF else -1
            out.append(TABLE[b0 shr 2])
            out.append(TABLE[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            out.append(if (b1 >= 0) TABLE[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
            out.append(if (b2 >= 0) TABLE[b2 and 0x3F] else '=')
        }
        return out.toString()
    }

    companion object {
        private const val BASE_URL = "https://api.vrchat.cloud/api/1"
        private const val USER_AGENT = "VRC Panel/0.1.0 (lolosia; https://github.com/lolosia/vrc-panel)"
        private const val TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        private const val HEX = "0123456789ABCDEF"
        const val PIPELINE_URL = "wss://pipeline.vrchat.cloud/"
    }
}
