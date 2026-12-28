package moe.lolosia.vrcpanel.auth

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcpanel.api.VrcPanelUserProfile
import moe.lolosia.vrcpanel.friend.FriendService
import moe.lolosia.vrcpanel.net.PipelineClient
import moe.lolosia.vrcpanel.net.VrcApi
import moe.lolosia.vrcpanel.state.VrcPanelState

/**
 * VRChat 会话与账号资料服务：登录/两步验证/会话持久化、Pipeline 实时事件、当前用户资料刷新与好友服务持有。
 * 头像切换结果通过 [onAvatarChanged] 通知外部协调换装与界面提示。
 */
internal class AccountService(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    proxyProvider: () -> String,
    private val onChanged: () -> Unit,
    private val onAvatarChanged: suspend (String, String) -> Unit,
    private val clearOutfit: suspend () -> Unit,
) {

    val api: VrcApi = VrcApi(ctx, proxyProvider)

    private val sessionStore = SessionStore("${ctx.dataDir}\\session.bin")

    val friends: FriendService = FriendService(api) { onChanged() }

    val pipeline: PipelineClient = PipelineClient(
        ctx = ctx,
        api = api,
        proxyProvider = proxyProvider,
        onEvent = { type, content -> friends.applyPipelineEvent(type, content) },
        onStateChanged = { onChanged() },
    )

    private val refreshMutex = Mutex()

    @Volatile
    private var profileErrorNoted = false
    private var profileJob: Job? = null

    suspend fun login(username: String, password: String): String {
        if (username.isBlank() || password.isBlank()) return "请输入账号和密码"
        state.pendingTwoFactor = false
        state.twoFactorMethods = emptyList()
        state.lastError = ""
        state.noticeText = ""
        return try {
            applyAuthOutcome(api.login(username.trim(), password))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = e.message ?: "登录失败"
            Log.error("VRChat 登录请求异常：$message", cause = e)
            state.lastError = message
            onChanged()
            message
        }
    }

    suspend fun verifyTwoFactor(code: String, method: String): String {
        if (code.isBlank()) return "请输入验证码"
        return try {
            applyAuthOutcome(api.verifyTwoFactor(code, method))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = e.message ?: "验证失败"
            Log.error("VRChat 两步验证请求异常：$message", cause = e)
            state.lastError = message
            onChanged()
            message
        }
    }

    suspend fun logout(): String {
        api.clearCookies()
        sessionStore.clear()
        pipeline.stop()
        friends.clear()
        clearOutfit()
        state.loggedIn = false
        state.accountId = ""
        state.accountName = ""
        state.pendingTwoFactor = false
        state.twoFactorMethods = emptyList()
        state.sessionSaved = false
        state.note = "已退出登录"
        state.lastError = ""
        state.noticeText = ""
        state.oscParamCount = -1
        profileJob?.cancel()
        profileJob = null
        state.userProfile = VrcPanelUserProfile()
        state.apiAvatarId = ""
        state.avatarSource = ""
        profileErrorNoted = false
        state.currentAvatarId = ""
        Log.info("已退出 VRChat 登录")
        onChanged()
        return ""
    }

    suspend fun refreshFriends(): String {
        if (!state.loggedIn) return "请先在桌面控制面板登录 VRChat"
        return refreshMutex.withLock {
            val error = friends.refresh()
            state.lastError = error
            state.noticeText = if (error.isBlank()) "好友位置已刷新" else ""
            onChanged()
            error
        }
    }

    /** 启动时检查 VRChat 公共接口并用本地保存的 Cookie 尝试恢复会话。 */
    suspend fun bootstrap() {
        val configError = api.checkConfig()
        if (configError.isBlank()) {
            state.apiReachable = true
            state.note = "VRChat API 可访问，等待登录"
            Log.info("VRChat 公共接口可访问")
        } else {
            state.apiReachable = false
            state.note = "无法连接 VRChat API：$configError"
            Log.warn("VRChat 公共接口检查失败：$configError")
        }
        val cookies = sessionStore.load()
        if (!cookies.isNullOrEmpty()) {
            api.restoreCookies(cookies)
            val outcome = try {
                api.fetchCurrentUser()
            } catch (e: Throwable) {
                Log.error("使用保存的会话自动登录失败", cause = e)
                VrcApi.Outcome(error = e.message ?: "自动登录失败")
            }
            if (outcome.user != null) {
                handleLoggedIn(outcome.user)
                return
            }
            if (outcome.error.contains("401")) {
                api.clearCookies()
                sessionStore.clear()
                state.sessionSaved = false
                state.note = "会话已过期，请重新登录"
                Log.info("保存的 VRChat 会话已过期，已清除本地会话")
            } else if (outcome.error.isNotBlank()) {
                state.note = outcome.error
                Log.warn("使用保存的会话自动登录失败：${outcome.error}")
            }
        }
        onChanged()
    }

    fun restartPipeline() {
        pipeline.stop()
        pipeline.start()
    }

    fun stop() {
        pipeline.stop()
        profileJob?.cancel()
        profileJob = null
    }

    private fun applyAuthOutcome(outcome: VrcApi.Outcome): String {
        if (outcome.error.isNotBlank()) {
            Log.warn("VRChat 登录失败：${outcome.error}")
            state.lastError = outcome.error
            state.noticeText = ""
            onChanged()
            return outcome.error
        }
        if (outcome.twoFactorMethods.isNotEmpty()) {
            state.pendingTwoFactor = true
            state.twoFactorMethods = outcome.twoFactorMethods
            state.note = "请输入两步验证码"
            state.lastError = ""
            onChanged()
            return ""
        }
        val user = outcome.user
        if (user != null) {
            handleLoggedIn(user)
            return ""
        }
        state.lastError = "登录响应异常"
        onChanged()
        return state.lastError
    }

    private fun handleLoggedIn(user: JsonObject) {
        state.loggedIn = true
        state.pendingTwoFactor = false
        state.twoFactorMethods = emptyList()
        val profile = parseUserProfile(user)
        state.userProfile = profile
        state.accountId = profile.id
        state.accountName = profile.displayName.ifBlank { profile.id }
        state.lastError = ""
        state.noticeText = ""
        state.note = "已登录 VRChat"
        profileErrorNoted = false
        Log.info("VRChat 已登录：${state.accountName.ifBlank { state.accountId }}")
        state.sessionSaved = sessionStore.save(api.cookieSnapshot())
        if (!state.sessionSaved) Log.warn("未能保存会话 Cookie（下次启动需要重新登录）")
        pipeline.start()
        adoptApiAvatar(profile.currentAvatar)
        startProfileRefresh()
        onChanged()
        ctx.scope.launch(ctx.dispatchers.io) {
            val error = refreshFriends()
            if (error.isNotBlank()) {
                state.lastError = error
                onChanged()
            }
        }
    }

    /** API 的 currentAvatar 只在当前模型为空或仍是上一次 API 值时采用，避免覆盖更新的 OSC 事件。 */
    private fun adoptApiAvatar(apiAvatar: String) {
        if (apiAvatar.isBlank() || apiAvatar == state.apiAvatarId) return
        val previous = state.apiAvatarId
        state.apiAvatarId = apiAvatar
        if (state.currentAvatarId.isNotBlank() && state.currentAvatarId != previous) return
        ctx.scope.launch(ctx.dispatchers.io) {
            if (state.currentAvatarId.isBlank() || state.currentAvatarId == previous) {
                onAvatarChanged(apiAvatar, "api")
            }
        }
    }

    /** 定期刷新当前用户资料与 API 侧 currentAvatar；失败只记录一次日志，不打断会话。 */
    private fun startProfileRefresh() {
        profileJob?.cancel()
        profileJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (ctx.scope.isActive) {
                delay(PROFILE_REFRESH_INTERVAL_MS)
                if (!state.loggedIn) break
                val outcome = try {
                    api.fetchCurrentUser()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (!profileErrorNoted) {
                        profileErrorNoted = true
                        Log.error("刷新当前用户资料异常", cause = e)
                    }
                    continue
                }
                if (outcome.error.isNotBlank()) {
                    if (!profileErrorNoted) {
                        profileErrorNoted = true
                        Log.warn("刷新当前用户资料失败：${outcome.error}")
                    }
                    continue
                }
                if (!state.loggedIn) break
                profileErrorNoted = false
                val user = outcome.user ?: continue
                val profile = parseUserProfile(user)
                state.userProfile = profile
                state.accountId = profile.id.ifBlank { state.accountId }
                state.accountName = profile.displayName.ifBlank { state.accountName }
                adoptApiAvatar(profile.currentAvatar)
                onChanged()
            }
        }
    }

    private fun parseUserProfile(user: JsonObject): VrcPanelUserProfile {
        fun text(key: String): String =
            (user[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }.orEmpty()
        fun strings(key: String): List<String> =
            (user[key] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
        return VrcPanelUserProfile(
            id = text("id"),
            displayName = text("displayName"),
            status = text("status"),
            statusDescription = text("statusDescription"),
            bio = text("bio"),
            currentAvatar = text("currentAvatar"),
            currentAvatarImageUrl = text("currentAvatarImageUrl"),
            currentAvatarTags = strings("currentAvatarTags"),
            platform = text("platform").ifBlank { text("last_platform") },
        )
    }

    companion object {
        private const val PROFILE_REFRESH_INTERVAL_MS = 30_000L
    }
}
