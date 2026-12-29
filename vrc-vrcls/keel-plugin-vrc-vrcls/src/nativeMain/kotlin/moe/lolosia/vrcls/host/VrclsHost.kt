package moe.lolosia.vrcls.host

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.vrcls.api.VrclsApiClient
import moe.lolosia.vrcls.api.VrclsApiException
import moe.lolosia.vrcls.auth.VrclsTokenStore
import moe.lolosia.vrcls.model.VrclsHistoryItem
import moe.lolosia.vrcls.model.VrclsLanguages
import moe.lolosia.vrcls.model.VrclsSettings
import moe.lolosia.vrcls.model.VrclsSnapshot
import moe.lolosia.vrcls.time.VrclsClock
import moe.lolosia.vrcls.time.VrclsDates
import moe.lolosia.vrcpanel.VrcPanelPlugin

/**
 * VRCLS 业务状态宿主：持有设置、账号/额度、翻译记录与忙碌标记，串行化所有状态变更。
 *
 * 网络请求不在状态锁内执行；动作失败统一落到 `lastError` 展示，令牌、密码永不写日志。
 */
internal class VrclsHost(
    private val ctx: PluginContext,
    private val panelProvider: () -> VrcPanelPlugin?,
) {

    private val stateMutex = Mutex()

    @Volatile
    private var state: VrclsSnapshot = VrclsSnapshot(settings = VrclsSettings())

    private val tokenStore = VrclsTokenStore("${ctx.dataDir}\\vrcls-auth.bin")

    private val client = VrclsApiClient(
        ctx = ctx,
        tokenStore = tokenStore,
        baseUrlProvider = { state.settings.normalizedBaseUrl },
        proxyProvider = { state.settings.proxy },
    )

    private var historySeq = 0L

    /** 读取配置并恢复上次落盘的令牌摘要（不访问网络）。 */
    fun initialize() {
        val stored = runCatching { ctx.config.read(VrclsSettings.serializer(), SECTION) }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存 VRCLS 设置，使用默认值")
                } else {
                    Log.error("读取 VRCLS 设置失败", cause = it)
                }
            }
            .getOrElse { VrclsSettings() }
        val session = client.restoreStored()
        state = VrclsSnapshot(
            settings = stored,
            user = client.currentUser(),
            authMode = client.currentAuthMode(),
            statusText = if (session != null) "已读取本地会话" else "",
        )
    }

    /** 当前界面快照；`panelAvailable` 按此刻 vrc-panel 代理是否可用计算。 */
    suspend fun snapshot(): VrclsSnapshot = state.copy(panelAvailable = panelProvider() != null)

    /** 启动后用本地令牌校验会话并刷新额度；令牌失效则清空本地会话。 */
    suspend fun restoreSession() {
        if (!client.hasSession()) return
        try {
            val user = client.me()
            mutate { it.copy(user = user, authMode = client.currentAuthMode(), statusText = "会话已恢复") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VrclsApiException && e.status == 401) {
                Log.info("VRCLS 本地会话已失效，需要重新登录")
                mutate {
                    it.copy(
                        user = null,
                        authMode = "none",
                        account = null,
                        accountError = "",
                        usage = null,
                        usageStatus = "",
                        statusText = "",
                        lastError = "登录已过期，请重新登录",
                    )
                }
                return
            }
            Log.warn("恢复 VRCLS 会话失败（保留本地令牌）：${e.message}")
            mutate { it.copy(statusText = "") }
            return
        }
        if (client.currentAuthMode() == "none") return
        try {
            val account = client.accountStatus()
            mutate { it.copy(account = account, accountError = "") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VrclsApiException && e.status == 401) {
                mutate { it.copy(user = null, authMode = "none", account = null, usage = null, statusText = "") }
            } else {
                mutate { it.copy(accountError = describeError("查询账号额度失败", e)) }
            }
        }
    }

    /** 持久化设置并更新快照（由 UI 线程调用）。 */
    suspend fun applySettings(next: VrclsSettings) {
        mutate { it.copy(settings = next) }
        runCatching {
            ctx.config.write(VrclsSettings.serializer(), next, SECTION)
            ctx.config.save()
        }.onFailure { error ->
            Log.error("保存 VRCLS 设置失败", cause = error)
            mutate { it.copy(lastError = "保存设置失败：${error.message ?: "未知错误"}") }
        }
    }

    /** 处理页面动作；参数中的密码等敏感内容不写日志。 */
    suspend fun handleAction(action: String, arg: String) {
        when (action) {
            ACTION_TRANSLATE -> translate(arg)
            ACTION_LOGIN -> {
                val separator = arg.indexOf('\u0001')
                if (separator < 0) {
                    mutate { it.copy(lastError = "请输入用户名/邮箱和密码") }
                } else {
                    login(arg.substring(0, separator), arg.substring(separator + 1))
                }
            }
            ACTION_GUEST -> guest()
            ACTION_LOGOUT -> logout()
            ACTION_REFRESH_ACCOUNT -> refreshAccount()
            ACTION_QUERY_USAGE -> {
                val parts = arg.split('|')
                if (parts.size != 2) {
                    mutate { it.copy(lastError = "日期格式应为 YYYY-MM-DD") }
                } else {
                    queryUsage(parts[0], parts[1])
                }
            }
            ACTION_CLEAR_ERROR -> {
                mutate { it.copy(lastError = "", statusText = "") }
            }
            ACTION_CLEAR_HISTORY -> {
                mutate { it.copy(history = emptyList(), statusText = "已清空翻译记录") }
            }
            else -> Log.warn("未知的 VRCLS 页面动作：$action")
        }
    }

    private suspend fun translate(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) {
            mutate { it.copy(lastError = "请输入要翻译的文本") }
            return
        }
        if (state.busy) return
        val settings = state.settings
        val target1 = settings.textTargetLanguage1.trim().ifEmpty { "en" }
        val target2 = settings.normalizedTextTarget2
        val target3 = settings.normalizedTextTarget3
        withBusy("translate", "正在翻译…", "翻译失败") {
            val result = client.webTranslate(text, settings.sourceLanguage, target1, target2, target3)
            val item = VrclsHistoryItem(
                id = ++historySeq,
                time = VrclsClock.timeLabel(),
                channel = "manual",
                sourceLanguage = settings.sourceLanguage,
                targetLanguage1 = target1,
                targetLanguage2 = target2,
                targetLanguage3 = target3,
                original = result.original.ifBlank { text },
                translated1 = result.translatedText,
                translated2 = result.translatedText2,
                translated3 = result.translatedText3,
                status = "ok",
            )
            val chatboxNote = if (settings.chatboxEnabled) sendChatbox(item, settings) else ""
            mutate { current ->
                current.copy(
                    history = (listOf(item) + current.history).take(MAX_HISTORY),
                    user = client.currentUser(),
                    authMode = client.currentAuthMode(),
                    statusText = chatboxNote.ifBlank { "翻译完成" },
                )
            }
        }
    }

    private suspend fun login(loginName: String, password: String) {
        if (loginName.isBlank() || password.isEmpty()) {
            mutate { it.copy(lastError = "请输入用户名/邮箱和密码") }
            return
        }
        if (state.busy) return
        withBusy("login", "正在登录…", "登录失败") {
            val user = client.login(loginName.trim(), password)
            mutate { it.copy(user = user, authMode = client.currentAuthMode()) }
            fetchAccountAfterAuth("登录成功")
        }
    }

    private suspend fun guest() {
        if (state.busy) return
        withBusy("guest", "正在获取访客试用…", "访客试用失败") {
            val user = client.guestLogin()
            mutate { it.copy(user = user, authMode = client.currentAuthMode()) }
            fetchAccountAfterAuth("已进入访客试用")
        }
    }

    private suspend fun logout() {
        if (state.busy) return
        withBusy("logout", "正在退出登录…", "退出登录失败") {
            client.logout()
            mutate {
                it.copy(
                    user = null,
                    authMode = "none",
                    account = null,
                    accountError = "",
                    usage = null,
                    usageStatus = "",
                    statusText = "已退出登录",
                )
            }
        }
    }

    private suspend fun refreshAccount() {
        if (state.busy) return
        if (client.currentAuthMode() == "none" && !client.hasSession()) {
            mutate { it.copy(lastError = "请先登录或获取访客令牌") }
            return
        }
        withBusy("refresh", "正在刷新账号状态…", "刷新账号状态失败") {
            val account = client.accountStatus()
            mutate {
                it.copy(
                    account = account,
                    accountError = "",
                    user = client.currentUser(),
                    authMode = client.currentAuthMode(),
                    statusText = "账号状态已更新",
                )
            }
        }
    }

    private suspend fun queryUsage(rawStart: String, rawEnd: String) {
        val start = VrclsDates.normalize(rawStart)
        val end = VrclsDates.normalize(rawEnd)
        if (start == null || end == null) {
            mutate { it.copy(lastError = "日期格式应为 YYYY-MM-DD") }
            return
        }
        if (start > end) {
            mutate { it.copy(lastError = "开始日期不能晚于结束日期") }
            return
        }
        if (state.busy) return
        withBusy("usage", "正在查询用量…", "查询用量失败") {
            val report = client.usage(start, end)
            mutate {
                it.copy(
                    usage = report,
                    usageStatus = "查询成功",
                    accountError = "",
                    statusText = "查询成功",
                )
            }
        }
    }

    private suspend fun fetchAccountAfterAuth(successStatus: String) {
        try {
            val account = client.accountStatus()
            mutate { it.copy(account = account, accountError = "", statusText = successStatus) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            mutate {
                it.copy(
                    accountError = describeError("查询账号额度失败", e),
                    statusText = successStatus,
                )
            }
        }
    }

    private suspend fun sendChatbox(item: VrclsHistoryItem, settings: VrclsSettings): String {
        val panel = panelProvider() ?: return "聊天框发送已跳过：VRC Panel 不可用"
        val rendered = renderTemplate(settings.chatboxTemplate, item)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        if (rendered.isBlank()) return ""
        val error = try {
            panel.sendChatbox(rendered, true, settings.chatboxSound)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return "聊天框发送失败：${e.message ?: "未知错误"}"
        }
        if (error.isNotBlank()) {
            Log.error("经 VRC Panel 发送聊天框消息失败：$error")
            return "聊天框发送失败：$error"
        }
        return "翻译完成，已发送到 VRChat 聊天框"
    }

    private fun renderTemplate(template: String, item: VrclsHistoryItem): String {
        val base = template.ifBlank { "{translatedText}" }
        return base
            .replace("{text}", item.original)
            .replace("{translatedText2}", item.translated2)
            .replace("{translatedText3}", item.translated3)
            .replace("{translatedText}", item.translated1)
    }

    /** 统一忙碌状态与失败落盘；成功时由 [block] 自行写入结果与状态文案。 */
    private suspend fun withBusy(
        action: String,
        statusLabel: String,
        failLabel: String,
        block: suspend () -> Unit,
    ) {
        mutate { it.copy(busy = true, busyAction = action, lastError = "", statusText = statusLabel) }
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = describeError(failLabel, e)
            val mode = client.currentAuthMode()
            mutate {
                it.copy(
                    lastError = message,
                    statusText = "",
                    user = client.currentUser(),
                    authMode = mode,
                    account = if (mode == "none") null else it.account,
                    accountError = if (mode == "none") "" else it.accountError,
                    usage = if (mode == "none") null else it.usage,
                    usageStatus = if (mode == "none") "" else it.usageStatus,
                )
            }
        } finally {
            withContext(NonCancellable) {
                mutate { it.copy(busy = false, busyAction = "") }
            }
        }
    }

    private fun describeError(fallback: String, error: Throwable): String {
        if (error is VrclsApiException) {
            val requestNote = if (error.requestId.isBlank()) "" else "（请求 ID：${error.requestId}）"
            if (error.status == 0) {
                Log.warn("$fallback：${error.message}")
            } else {
                Log.warn("$fallback：HTTP ${error.status} ${error.message}$requestNote")
            }
            return error.message?.takeIf { it.isNotBlank() } ?: fallback
        }
        Log.error(fallback, cause = error)
        return error.message?.takeIf { it.isNotBlank() } ?: fallback
    }

    private suspend fun mutate(block: (VrclsSnapshot) -> VrclsSnapshot) {
        stateMutex.withLock { state = block(state) }
    }

    companion object {
        const val SECTION = "vrcls"
        const val ACTION_TRANSLATE = "translate"
        const val ACTION_LOGIN = "login"
        const val ACTION_GUEST = "guest"
        const val ACTION_LOGOUT = "logout"
        const val ACTION_REFRESH_ACCOUNT = "refresh-account"
        const val ACTION_QUERY_USAGE = "query-usage"
        const val ACTION_CLEAR_HISTORY = "clear-history"
        const val ACTION_CLEAR_ERROR = "clear-error"
        private const val MAX_HISTORY = 100
    }
}
