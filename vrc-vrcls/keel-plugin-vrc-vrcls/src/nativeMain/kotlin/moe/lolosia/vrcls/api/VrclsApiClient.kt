package moe.lolosia.vrcls.api

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcls.auth.VrclsTokenStore
import moe.lolosia.vrcls.model.VrclsAccountStatus
import moe.lolosia.vrcls.model.VrclsLanguages
import moe.lolosia.vrcls.model.VrclsTranslateResult
import moe.lolosia.vrcls.model.VrclsUsageDay
import moe.lolosia.vrcls.model.VrclsUsageReport
import moe.lolosia.vrcls.model.VrclsUser
import moe.lolosia.vrcls.net.VrclsHttp

/**
 * VoiceLinkVR V2 客户端（对齐《v2-api-user-guide》）。
 *
 * 覆盖 P1 需要的接口：guest/login/refresh/me/logout、account/status、account/usage、
 * func/webtranslate。访问令牌 60 分钟过期，业务接口遇到 401 时刷新一次并重放；
 * 刷新令牌单次轮换后作废，失败即清空本地会话。令牌只写 DPAPI 密文文件，绝不进日志。
 */
internal class VrclsApiClient(
    private val ctx: PluginContext,
    private val tokenStore: VrclsTokenStore,
    private val baseUrlProvider: () -> String,
    proxyProvider: () -> String,
) {

    data class Session(
        val accessToken: String = "",
        val refreshToken: String = "",
        val username: String = "",
        val authMode: String = "none",
    )

    private val http = VrclsHttp(ctx, proxyProvider)
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshMutex = Mutex()

    private var accessToken: String = ""
    private var refreshToken: String = ""
    private var authMode: String = "none"
    private var user: VrclsUser? = null

    /** 读取上次落盘的会话（未校验有效性）；不存在返回 null。 */
    fun restoreStored(): Session? {
        val stored = tokenStore.load() ?: return null
        accessToken = stored.accessToken
        refreshToken = stored.refreshToken
        authMode = stored.authMode
        user = stored.username.takeIf { it.isNotBlank() }?.let { VrclsUser(username = it) }
        return Session(stored.accessToken, stored.refreshToken, stored.username, stored.authMode)
    }

    fun hasSession(): Boolean = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun currentUser(): VrclsUser? = user

    fun currentAuthMode(): String = authMode

    /** POST /v2/auth/login：用户名/邮箱 + 密码登录。 */
    suspend fun login(loginName: String, password: String): VrclsUser {
        val body = buildJsonObject {
            put("login", loginName)
            put("password", password)
        }.toString().encodeToByteArray()
        val response = http.request("POST", url("/v2/auth/login"), jsonHeaders(), body)
        if (response.status == 401) {
            throw VrclsApiException(401, "用户名/邮箱或密码错误", response.header("x-request-id"))
        }
        if (response.status !in 200..299) throw failure(response)
        val root = parseObject(response)
        applyAuthResponse(root, guest = false)
        return user ?: throw VrclsApiException(0, "登录响应缺少用户信息")
    }

    /** POST /v2/auth/guest：访客试用（未开启时服务端返回 404）。 */
    suspend fun guestLogin(): VrclsUser {
        val response = http.request("POST", url("/v2/auth/guest"), jsonHeaders(), null)
        if (response.status == 404) {
            throw VrclsApiException(404, "服务方未开启访客试用", response.header("x-request-id"))
        }
        if (response.status !in 200..299) throw failure(response)
        val root = parseObject(response)
        applyAuthResponse(root, guest = true)
        return user ?: VrclsUser(username = "guest")
    }

    /** GET /v2/auth/me：查询当前用户并同步本地缓存。 */
    suspend fun me(): VrclsUser {
        val response = authorized("GET", "/v2/auth/me")
        val parsed = parseUser(parseObject(response))
        user = parsed
        authMode = if (parsed.isGuest) "guest" else "account"
        persist()
        return parsed
    }

    /** POST /v2/auth/logout：撤销刷新令牌并清理本地会话（网络失败也清理本地）。 */
    suspend fun logout() {
        val token = accessToken
        if (token.isNotBlank()) {
            val body = if (refreshToken.isNotBlank()) {
                buildJsonObject { put("refresh_token", refreshToken) }.toString().encodeToByteArray()
            } else {
                null
            }
            runCatching { http.request("POST", url("/v2/auth/logout"), authHeaders(token), body) }
                .onFailure { Log.warn("VRCLS 登出请求失败：${it.message}") }
        }
        clearLocal()
    }

    /** GET /v2/api/account/status：查询剩余额度与账号状态。 */
    suspend fun accountStatus(): VrclsAccountStatus {
        val response = authorized("GET", "/v2/api/account/status")
        val root = parseObject(response)
        return VrclsAccountStatus(
            username = str(root, "username").ifBlank { user?.username.orEmpty() },
            userUuid = str(root, "user_uuid").ifBlank { user?.userUuid.orEmpty() },
            isActive = bool(root, "is_active", default = true),
            isExpired = bool(root, "is_expired"),
            expirationUtc = str(root, "expiration_utc"),
            remainingSeconds = long(root, "remaining_seconds"),
            dailyLimit = long(root, "daily_limit"),
            todayDailyResourceUsed = long(root, "today_daily_resource_used"),
            remainingDaily = long(root, "remaining_daily"),
            addonResourceBalance = long(root, "addon_resource_balance"),
            addonResourceTotal = long(root, "addon_resource_total"),
            addonExpirationUtc = str(root, "addon_expiration_utc"),
        )
    }

    /** GET /v2/api/account/usage：按 UTC 自然日区间查询用量明细（含首尾）。 */
    suspend fun usage(startDate: String, endDate: String): VrclsUsageReport {
        val query = "?start_date=${encodeQuery(startDate)}&end_date=${encodeQuery(endDate)}"
        val response = authorized("GET", "/v2/api/account/usage$query")
        val root = parseObject(response)
        val days = buildList {
            val array = root["daily_stats"] as? JsonArray ?: return@buildList
            for (element in array) {
                val item = element as? JsonObject ?: continue
                add(
                    VrclsUsageDay(
                        date = str(item, "date")
                            .ifBlank { str(item, "day") }
                            .ifBlank { str(item, "date_utc") },
                        successCount = long(item, "success_count")
                            ?: long(item, "daily_success_count")
                            ?: 0,
                        failureCount = long(item, "failure_count")
                            ?: long(item, "fail_count")
                            ?: 0,
                        rateLimitedCount = long(item, "rate_limited_count")
                            ?: long(item, "rate_limit_count")
                            ?: 0,
                        resourceUsed = long(item, "resource_used")
                            ?: long(item, "daily_resource_used")
                            ?: 0,
                        addonResourceUsed = long(item, "addon_resource_used") ?: 0,
                        dailyLimit = long(item, "daily_limit") ?: long(item, "limit"),
                        remainingDaily = long(item, "remaining_daily") ?: long(item, "remaining"),
                    ),
                )
            }
        }
        return VrclsUsageReport(
            startDate = startDate,
            endDate = endDate,
            dailyLimit = long(root, "daily_limit"),
            remainingDaily = long(root, "remaining_daily"),
            resourceUsed = long(root, "resource_used") ?: 0,
            addonResourceUsed = long(root, "addon_resource_used") ?: 0,
            dailySuccessCount = long(root, "daily_success_count") ?: 0,
            days = days,
        )
    }

    /** POST /v2/api/func/webtranslate：文本翻译（最多 3 个目标语言，每个计 1 点）。 */
    suspend fun webTranslate(
        text: String,
        sourceLanguage: String,
        targetLanguage1: String,
        targetLanguage2: String,
        targetLanguage3: String,
    ): VrclsTranslateResult {
        val body = buildJsonObject {
            put("text", text)
            put("sourceLanguage", sourceLanguage.trim().ifEmpty { VrclsLanguages.AUTO })
            put("targetLanguage", targetLanguage1.trim().ifEmpty { "en" })
            put("targetLanguage2", targetLanguage2.trim().ifEmpty { VrclsLanguages.NONE })
            put("targetLanguage3", targetLanguage3.trim().ifEmpty { VrclsLanguages.NONE })
        }.toString().encodeToByteArray()
        val response = authorized("POST", "/v2/api/func/webtranslate", body)
        val root = parseObject(response)
        return VrclsTranslateResult(
            original = str(root, "text").ifBlank { text },
            translatedText = str(root, "translatedText"),
            translatedText2 = str(root, "translatedText2"),
            translatedText3 = str(root, "translatedText3"),
        )
    }

    /** 清空内存与磁盘上的本地会话（不访问网络）。 */
    fun clearLocal() {
        accessToken = ""
        refreshToken = ""
        authMode = "none"
        user = null
        tokenStore.clear()
    }

    private suspend fun authorized(
        method: String,
        path: String,
        body: ByteArray? = null,
    ): VrclsHttp.Response {
        val token = ensureAccessToken()
        val first = http.request(method, url(path), authHeaders(token), body)
        if (first.status != 401) {
            if (first.status !in 200..299) throw failure(first)
            return first
        }
        val refreshed = refreshIfStale(token)
        val second = http.request(method, url(path), authHeaders(refreshed), body)
        if (second.status == 401) {
            clearLocal()
            throw VrclsApiException(401, "登录已过期，请重新登录", second.header("x-request-id"))
        }
        if (second.status !in 200..299) throw failure(second)
        return second
    }

    private suspend fun ensureAccessToken(): String {
        if (accessToken.isNotBlank()) return accessToken
        if (refreshToken.isBlank()) {
            throw VrclsApiException(401, "尚未登录，请先在账号页登录或获取访客令牌")
        }
        return refreshIfStale("")
    }

    /** 在互斥锁内刷新令牌；若其他协程已刷新出新的 [accessToken] 则直接复用。 */
    private suspend fun refreshIfStale(staleToken: String): String = refreshMutex.withLock {
        if (accessToken.isNotBlank() && accessToken != staleToken) return@withLock accessToken
        val currentRefresh = refreshToken
        if (currentRefresh.isBlank()) {
            val guest = authMode == "guest"
            clearLocal()
            throw VrclsApiException(
                401,
                if (guest) "访客令牌已过期，请重新获取访客试用" else "登录已过期，请重新登录",
            )
        }
        val body = buildJsonObject { put("refresh_token", currentRefresh) }.toString().encodeToByteArray()
        val response = http.request("POST", url("/v2/auth/refresh"), jsonHeaders(), body)
        if (response.status == 401) {
            clearLocal()
            throw VrclsApiException(401, "登录已过期，请重新登录", response.header("x-request-id"))
        }
        if (response.status !in 200..299) throw failure(response)
        val root = parseObject(response)
        val newAccess = str(root, "access_token")
        if (newAccess.isBlank()) throw VrclsApiException(0, "刷新令牌响应缺少 access_token")
        accessToken = newAccess
        val newRefresh = str(root, "refresh_token")
        if (newRefresh.isNotBlank()) refreshToken = newRefresh
        (root["user"] as? JsonObject)?.let { user = parseUser(it) }
        authMode = if (user?.isGuest == true) "guest" else "account"
        persist()
        accessToken
    }

    private fun applyAuthResponse(root: JsonObject, guest: Boolean) {
        val issuedAccess = str(root, "access_token")
        if (issuedAccess.isBlank()) throw VrclsApiException(0, "认证响应缺少 access_token")
        accessToken = issuedAccess
        val issuedRefresh = str(root, "refresh_token")
        refreshToken = if (guest) "" else issuedRefresh.ifBlank { refreshToken }
        user = (root["user"] as? JsonObject)?.let { parseUser(it) }
            ?: if (guest) VrclsUser(username = "guest") else null
        authMode = if (guest || user?.isGuest == true) "guest" else "account"
        persist()
    }

    private fun persist() {
        tokenStore.save(
            VrclsTokenStore.Session(
                accessToken = accessToken,
                refreshToken = refreshToken,
                username = user?.username.orEmpty(),
                authMode = authMode,
            ),
        )
    }

    private fun parseObject(response: VrclsHttp.Response): JsonObject {
        val element = runCatching { json.parseToJsonElement(response.text()) }.getOrNull()
        return element as? JsonObject
            ?: throw VrclsApiException(response.status, "服务端响应不是合法 JSON", response.header("x-request-id"))
    }

    private fun parseUser(root: JsonObject): VrclsUser = VrclsUser(
        id = str(root, "id"),
        userUuid = str(root, "user_uuid"),
        username = str(root, "username"),
        email = str(root, "email"),
        isAdmin = bool(root, "is_admin"),
    )

    private fun failure(response: VrclsHttp.Response): VrclsApiException = VrclsApiException(
        status = response.status,
        message = extractMessage(response),
        requestId = response.header("x-request-id"),
    )

    /** 从 400/403/429/430 等错误响应提取可展示文案（优先 detail.message，其次 detail 文本、error/message）。 */
    private fun extractMessage(response: VrclsHttp.Response): String {
        val fallback = when (response.status) {
            400 -> "请求参数错误"
            401 -> "未登录或令牌已失效"
            403 -> "无权限访问"
            404 -> "接口不存在或该功能未开放"
            422 -> "字段校验失败"
            426 -> "传输格式需要升级"
            429 -> "请求过于频繁，请稍后重试"
            430 -> "触发频率或额度限制"
            500 -> "服务端内部错误"
            502, 504 -> "上游服务失败或超时"
            else -> "请求失败（HTTP ${response.status}）"
        }
        val root = runCatching { json.parseToJsonElement(response.text()) as? JsonObject }.getOrNull()
            ?: return fallback
        val detail = root["detail"]
        val detailText = when (detail) {
            is JsonObject -> str(detail, "message").ifBlank { str(detail, "code") }
            is JsonArray -> detail.mapNotNull { item ->
                when (item) {
                    is JsonObject -> str(item, "msg").ifBlank { str(item, "message") }
                    is JsonPrimitive -> item.contentOrNull
                    else -> null
                }
            }.filter { it.isNotBlank() }.joinToString("；")
            is JsonPrimitive -> detail.contentOrNull.orEmpty()
            else -> ""
        }
        if (detailText.isNotBlank()) return detailText
        val error = str(root, "error")
        if (error.isNotBlank()) {
            val rules = str(root, "LimitRules")
            return if (rules.isNotBlank()) "$error（规则：$rules）" else error
        }
        return str(root, "message").ifBlank { fallback }
    }

    private fun url(path: String): String {
        val base = baseUrlProvider().trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }
        return base + path
    }

    private fun encodeQuery(value: String): String = value.trim().replace(" ", "%20")

    private fun jsonHeaders(): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "Accept" to "application/json",
    )

    private fun authHeaders(token: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $token",
        "Content-Type" to "application/json",
        "Accept" to "application/json",
    )

    private fun str(obj: JsonObject, key: String): String {
        val element = obj[key] as? JsonPrimitive ?: return ""
        return element.contentOrNull.orEmpty()
    }

    private fun bool(obj: JsonObject, key: String, default: Boolean = false): Boolean {
        val element = obj[key] as? JsonPrimitive ?: return default
        return element.booleanOrNull ?: default
    }

    private fun long(obj: JsonObject, key: String): Long? {
        val element = obj[key] as? JsonPrimitive ?: return null
        return element.longOrNull ?: element.doubleOrNull?.toLong() ?: element.contentOrNull?.toLongOrNull()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.voicelinkvr.top"
    }
}
