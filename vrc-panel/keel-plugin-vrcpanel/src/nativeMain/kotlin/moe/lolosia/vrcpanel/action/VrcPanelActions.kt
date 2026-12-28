package moe.lolosia.vrcpanel.action

import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.vrcpanel.auth.AccountService
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.osc.OscBridge
import moe.lolosia.vrcpanel.outfit.OutfitService
import moe.lolosia.vrcpanel.platform.WinFile
import moe.lolosia.vrcpanel.state.VrcPanelState
import moe.lolosia.vrcpanel.surface.SurfaceService
import moe.lolosia.vrcpanel.wheel.WheelService
import moe.lolosia.vrcpanel.xr.VrcPanelXrUi
import platform.posix.getenv
import platform.windows.SW_SHOWNORMAL
import platform.windows.ShellExecuteW

/**
 * 桌面/VR 页面动作、原生悬浮窗动作与轮盘路由的统一处理器。
 * 只做流程编排与提示文案更新，具体能力仍落在账号、换装、OSC、轮盘等服务上。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrcPanelActions(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    private val account: AccountService,
    private val outfit: OutfitService,
    private val oscBridge: OscBridge,
    private val wheel: WheelService,
    private val surface: SurfaceService,
    private val settingsProvider: () -> VrcPanelSettings,
    private val applyAndSaveSettings: suspend (VrcPanelSettings) -> Unit,
    private val engineProvider: () -> EngineApi?,
    private val xrUiProvider: () -> VrcPanelXrUi?,
    private val scheduleUiSync: () -> Unit,
    private val showToast: suspend (String, Int) -> String,
) {

    suspend fun handleUiAction(action: String, arg: String) {
        val xr = xrUiProvider()
        val screen = xr?.desktopScreenRef
        when (action) {
            "login" -> if (xr != null && screen != null) xr.runDesktopAction {
                val error = account.login(screen.username.trim(), screen.password)
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "verify" -> if (xr != null && screen != null) xr.runDesktopAction {
                val error = account.verifyTwoFactor(screen.twoFactorCode, screen.twoFactorMethod)
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "logout" -> if (xr != null && screen != null) xr.runDesktopAction {
                val error = account.logout()
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "refresh" -> {
                if (xr != null && screen != null) {
                    xr.runDesktopAction("刷新好友位置") { account.refreshFriends() }
                } else {
                    directRefresh()
                }
                if (state.page == "friends") xr?.setVrTab("friends")
                xr?.invalidateVr()
                scheduleUiSync()
            }
            "vr.refresh" -> {
                directRefresh()
                if (state.page == "friends") xr?.setVrTab("friends")
                xr?.invalidateVr()
                scheduleUiSync()
            }
            "console" -> if (xr != null && screen != null) xr.runDesktopAction { openConsole() }
            "save-preset" -> if (xr != null && screen != null) {
                xr.runDesktopAction {
                    val error = savePresetNow(arg.trim())
                    if (error.isBlank()) screen.presetName = ""
                    error
                }
            }
            "vr.save-preset" -> {
                val error = try {
                    savePresetNow(arg.trim())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("保存换装预设异常", cause = e)
                    e.message ?: "保存预设失败"
                }
                if (error.isNotBlank()) Log.warn("保存换装预设失败：$error")
                scheduleUiSync()
                xr?.invalidateVr()
            }
            "apply-preset" -> if (xr != null && screen != null) xr.runDesktopAction {
                applyPresetNow(PresetRef(arg).id)
            }
            "vr.apply-preset" -> {
                val error = try {
                    applyPresetNow(PresetRef(arg).id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("应用换装预设异常", cause = e)
                    e.message ?: "应用预设失败"
                }
                if (error.isNotBlank()) Log.warn("应用换装预设失败：$error")
                scheduleUiSync()
                xr?.invalidateVr()
            }
            "delete-preset" -> if (xr != null && screen != null) xr.runDesktopAction {
                deletePresetNow(PresetRef(arg).id)
            }
            "vr.delete-preset" -> {
                val error = try {
                    deletePresetNow(PresetRef(arg).id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("删除换装预设异常", cause = e)
                    e.message ?: "删除预设失败"
                }
                if (error.isNotBlank()) Log.warn("删除换装预设失败：$error")
                scheduleUiSync()
                xr?.invalidateVr()
            }
            "save-settings" -> if (xr != null && screen != null) xr.runDesktopAction {
                val next = screen.buildSettingsFromDraft()
                applyAndSaveSettings(next)
                screen.updateSettings(settingsProvider())
                ""
            }
            "open-window" -> xr?.requestOpenWindow(arg.ifBlank { null })
            "open-route" -> {
                val path = arg.substringBefore('?').trim().trim('/')
                val query = arg.substringAfter('?', "")
                val pluginId = path.substringBefore('/', "")
                val tab = query.split('&')
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("tab=") }
                    ?.substringAfter('=')
                    ?.takeIf { it.isNotBlank() }
                if (pluginId == PLUGIN_ID) {
                    xr?.requestOpenWindow(tab)
                } else {
                    Log.warn("轮盘路由目标不是本插件：$arg")
                }
            }
            "vr.switch-tab", "switch-tab" -> {
                val target = if (arg == "outfits") "outfits" else "friends"
                state.page = target
                xr?.setVrTab(target)
                xr?.invalidateVr()
                scheduleUiSync()
            }
        }
    }

    private suspend fun directRefresh() {
        val error = try {
            account.refreshFriends()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("刷新好友位置异常", cause = e)
            e.message ?: "刷新失败"
        }
        if (error.isNotBlank()) Log.warn("刷新好友位置失败：$error")
    }

    suspend fun handleNativeAction(action: String, arg: String) {
        Log.info("悬浮窗动作：$action")
        when (action) {
            "refresh" -> {
                if (state.page == "outfits") {
                    state.page = "friends"
                    scheduleUiSync()
                }
                val error = account.refreshFriends()
                if (error.isNotBlank()) {
                    state.lastError = error
                    scheduleUiSync()
                }
            }
            "join" -> handleJoin(arg)
            "request-invite" -> handleRequestInvite(arg)
            "show-friends" -> switchPage("friends")
            "show-outfits" -> switchPage("outfits")
            "open-main-menu" -> openMainMenu()
            "open-route" -> openWheelRoute(arg)
            "toggle-translate" -> wheel.dispatchEntry("vrc-translate.toggle")
            "toggle-vrcft" -> wheel.dispatchEntry("vrc-vrcft.toggle")
            "translate-cycle-remote" -> wheel.dispatchEntry("vrc-translate.remote-language")
            "translate-cycle-output" -> wheel.dispatchEntry("vrc-translate.output-language")
            "save-preset" -> savePresetNow("")
            "toggle-mute" -> toggleMute()
            "apply-preset-index" -> applyPresetByIndex(arg)
            "apply-preset" -> applyPresetNow(arg)
            "delete-preset" -> deletePresetNow(arg)
            WHEEL_ENTRY_ACTION -> wheel.dispatchEntry(arg)
        }
    }

    suspend fun handleAvatarChanged(avatarId: String, source: String = "osc") {
        state.currentAvatarId = avatarId
        state.avatarSource = source
        if (source == "osc") {
            Log.info("OSC 收到 /avatar/change：$avatarId")
        } else {
            Log.info("API 同步当前模型：$avatarId")
        }
        val userId = state.accountId
        val profile = getenv("USERPROFILE")?.toKString().orEmpty()
        val path = if (userId.isNotBlank() && profile.isNotBlank()) {
            "$profile\\AppData\\LocalLow\\VRChat\\VRChat\\OSC\\$userId\\Avatars\\$avatarId.json"
        } else {
            ""
        }
        val text = if (path.isNotBlank()) WinFile.readBytes(path)?.decodeToString() else null
        val note = outfit.loadAvatar(avatarId, text)
        state.oscParamCount = outfit.paramCount
        Log.info("OSC $note")
        val replay = outfit.autoReplay()
        if (replay.isNotBlank()) {
            state.noticeText = replay
            state.lastError = ""
            Log.info("OSC $replay")
        } else if (text == null) {
            state.noticeText = "未找到当前模型参数配置：请确认游戏内已开启 OSC"
        }
        scheduleUiSync()
    }

    private suspend fun savePresetNow(name: String): String {
        val error = outfit.saveCurrent(name)
        if (error.isBlank()) {
            state.lastError = ""
            state.noticeText = outfit.lastNote
            Log.info("换装预设：${outfit.lastNote}")
        } else {
            Log.warn("保存换装预设失败：$error")
            state.lastError = error
            state.noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    /** 轮盘右方向：通过 VRChat OSC `/input/Voice` 脉冲切换静音。 */
    private suspend fun toggleMute() {
        val service = oscBridge.service
        if (service == null) {
            state.lastError = "OSC 服务尚未就绪"
            state.noticeText = ""
            scheduleUiSync()
            return
        }
        if (service.toggleMute()) {
            state.micMuted = !state.micMuted
            state.lastError = ""
            state.noticeText = if (state.micMuted) "麦克风已关闭" else "麦克风已开启"
            Log.info("OSC 静音切换已发送：/input/Voice → ${if (state.micMuted) "静音" else "开启"}")
            wheel.push()
            showToast(state.noticeText, 1800)
        } else {
            state.lastError = "OSC 静音切换发送失败：${service.lastError.ifBlank { "请确认游戏内已开启 OSC" }}"
            state.noticeText = ""
            Log.error("OSC 静音切换发送失败：${service.lastError.ifBlank { "无详细错误" }}")
            showToast(state.lastError, 1800)
        }
        scheduleUiSync()
    }

    private suspend fun applyPresetByIndex(rawIndex: String): String {
        val index = rawIndex.toIntOrNull() ?: return "无效的预设序号"
        val presetId = outfit.presetIdByIndex(index)
        if (presetId == null) {
            state.lastError = "当前模型没有第 ${index + 1} 个预设"
            state.noticeText = ""
            scheduleUiSync()
            return state.lastError
        }
        return applyPresetNow(presetId)
    }

    suspend fun applyPresetNow(presetId: String): String {
        val error = outfit.applyPreset(presetId)
        if (error.isBlank()) {
            state.lastError = ""
            state.noticeText = outfit.lastNote
            Log.info("换装预设：${outfit.lastNote}")
            val osc = oscBridge.service
            if (osc != null && osc.receivedCount == 0) {
                Log.warn("已发送预设 OSC，但尚未收到 VRChat 回显（请确认游戏内已开启 OSC）")
            }
        } else {
            Log.error("应用换装预设失败（$presetId）：$error")
            state.lastError = error
            state.noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    suspend fun deletePresetNow(presetId: String): String {
        val error = outfit.deletePreset(presetId)
        if (error.isBlank()) {
            state.lastError = ""
            state.noticeText = outfit.lastNote
            Log.info("换装预设：${outfit.lastNote}")
        } else {
            Log.error("删除换装预设失败（$presetId）：$error")
            state.lastError = error
            state.noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    suspend fun savePreset(name: String): String = savePresetNow(name)

    suspend fun deletePreset(presetId: String): String = deletePresetNow(presetId)

    private suspend fun handleJoin(location: String) {
        if (!state.loggedIn) {
            state.lastError = "请先在桌面控制面板登录 VRChat"
            scheduleUiSync()
            return
        }
        val trimmed = location.trim()
        if (trimmed.isBlank() || trimmed == "private" || trimmed == "traveling" || trimmed == "active") {
            state.noticeText = when (trimmed) {
                "private" -> "私人房间需要房主邀请，可点击「求邀」"
                "traveling" -> "好友正在切换世界，请稍后刷新"
                "active" -> "好友尚未进入世界，无法直接加入"
                else -> "无效的实例地址"
            }
            state.lastError = ""
            scheduleUiSync()
            return
        }
        val url = "vrchat://launch?ref=vrc.panel&id=$trimmed"
        if (openExternalUrl(url)) {
            state.noticeText = "已调用 vrchat:// 深链请求加入"
            state.lastError = ""
            scheduleUiSync()
            return
        }
        Log.warn("vrchat:// 深链无法通过 explorer.exe 打开，回退为向自己发送邀请：$trimmed")
        val error = account.api.inviteMyself(trimmed).orEmpty()
        if (error.isBlank()) {
            state.noticeText = "深链不可用，已向自己发送邀请，请在游戏内接受"
            state.lastError = ""
        } else {
            Log.error("加入实例失败（$trimmed）：$error")
            state.lastError = "加入失败：$error"
            state.noticeText = ""
        }
        scheduleUiSync()
    }

    private suspend fun handleRequestInvite(userId: String) {
        if (!state.loggedIn) {
            state.lastError = "请先在桌面控制面板登录 VRChat"
            scheduleUiSync()
            return
        }
        if (userId.isBlank()) {
            state.noticeText = "该实例没有可请求邀请的好友"
            state.lastError = ""
            scheduleUiSync()
            return
        }
        val error = account.api.requestInvite(userId).orEmpty()
        if (error.isBlank()) {
            state.noticeText = "已向好友发送请求邀请"
            state.lastError = ""
        } else {
            Log.error("请求邀请失败（好友 $userId）：$error")
            state.lastError = "请求邀请失败：$error"
            state.noticeText = ""
        }
        scheduleUiSync()
    }

    /** 轮盘「主菜单」：宿主存在时打开 VRC Panel 独立 VR 窗口；缺失时回退旧 Dashboard/WebView 链路。 */
    private fun openMainMenu() {
        val xr = xrUiProvider()
        if (xr?.useXrWindow == true) {
            xr.requestOpenWindow("")
            return
        }
        navigateWebView("vrc-panel", "main")
        showDashboard()
    }

    /** 轮盘路由项：`pluginId/pageId?tab=xxx`；宿主存在时打开对应 VR 窗口并切内页，否则走旧 Dashboard 链路。 */
    private fun openWheelRoute(target: String) {
        val path = target.substringBefore('?').trim().trim('/')
        val query = target.substringAfter('?', "")
        val pluginId = path.substringBefore('/', "")
        val pageId = path.substringAfter('/', "")
        val tab = query.split('&')
            .map { it.trim() }
            .firstOrNull { it.startsWith("tab=") }
            ?.substringAfter('=')
            ?.takeIf { it.isNotBlank() }
        val xr = xrUiProvider()
        if (xr?.useXrWindow == true) {
            if (pluginId == PLUGIN_ID) {
                xr.requestOpenWindow(tab.orEmpty())
            } else {
                Log.warn("轮盘路由目标不是本插件，无法用 VRC Panel 窗口承载：$target")
            }
            return
        }
        if (pluginId.isNotBlank() && pageId.isNotBlank()) navigateWebView(pluginId, pageId)
        if (pluginId == "vrc-panel" && tab != null) switchPage(tab)
        showDashboard()
    }

    private fun showDashboard() {
        val api = engineProvider() ?: return
        val code = api.showDashboard()
        if (code != 0) {
            Log.warn("请求显示 SteamVR 主面板失败：${api.lastError().ifBlank { "code=$code" }}")
        }
    }

    /** 经 Messenger 驱动 keel-plugin-webview 壳切到指定页面（不重载 iframe）。 */
    private fun navigateWebView(pluginId: String, pageId: String) {
        val payload = buildJsonObject {
            put("type", "navigate")
            put("pluginId", pluginId)
            put("pageId", pageId)
            put("params", "")
        }.toString().encodeToByteArray()
        ctx.scope.launch(ctx.dispatchers.io) {
            runCatching {
                ctx.server.messenger.post(Message(target = WEBVIEW_ID, channel = WEBVIEW_COMMAND_CHANNEL, payload = payload))
            }.onFailure { Log.error("通知 WebView 切换页面失败", cause = it) }
        }
    }

    private fun switchPage(target: String) {
        state.page = target
        state.lastError = ""
        state.noticeText = ""
        scheduleUiSync()
    }

    private suspend fun openConsole(): String = try {
        ctx.server.messenger.post(
            Message(
                target = "console",
                channel = "console",
                payload = "open".encodeToByteArray(),
            ),
        )
        ""
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.error("打开 Keel 终端失败", cause = e)
        e.message ?: "打开终端失败"
    }

    private fun openExternalUrl(url: String): Boolean = memScoped {
        fun wide(text: String): CPointer<UShortVar> {
            val buffer = allocArray<UShortVar>(text.length + 1)
            for (index in text.indices) buffer[index] = text[index].code.toUShort()
            buffer[text.length] = 0u
            return buffer
        }
        // 通过已有 shell（explorer.exe）转发协议链接：新进程由 explorer 启动，
        // 避免 VRChat 成为 keel-host 的子进程，停止/重启插件宿主时被进程树清理连带结束。
        val handle = ShellExecuteW(null, null, wide("explorer.exe"), wide(url), null, SW_SHOWNORMAL)
        handle != null && handle.toLong() > 32
    }

    suspend fun login(request: LoginRequest): String = account.login(request.username, request.password)

    suspend fun verifyTwoFactor(request: TwoFactorRequest): String =
        account.verifyTwoFactor(request.code, request.method)

    suspend fun savePresetFromRequest(request: SavePresetRequest): String = savePresetNow(request.name)

    suspend fun applyPresetRequest(id: String): String = applyPresetNow(id)

    suspend fun deletePresetRequest(id: String): String = deletePresetNow(id)

    suspend fun refreshFromPanel(): String {
        if (state.page == "outfits") {
            state.page = "friends"
            scheduleUiSync()
        }
        return account.refreshFriends()
    }

    companion object {
        private const val PLUGIN_ID = "vrc-panel"
        private const val WHEEL_ENTRY_ACTION = "wheel-entry"
        private const val WEBVIEW_ID = "webview"
        private const val WEBVIEW_COMMAND_CHANNEL = "webview.command"
    }
}
