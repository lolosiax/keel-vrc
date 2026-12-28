package moe.lolosia.vrcpanel

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.annotation.PublicApi
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.vrcpanel.action.VrcPanelActions
import moe.lolosia.vrcpanel.api.VrcPanelAccountState
import moe.lolosia.vrcpanel.api.VrcPanelAvatarInfo
import moe.lolosia.vrcpanel.api.VrcPanelOnlineFriends
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.api.VrcPanelOverlaySurface
import moe.lolosia.vrcpanel.api.VrcPanelOverlayViewModel
import moe.lolosia.vrcpanel.api.VrcPanelTrackingState
import moe.lolosia.vrcpanel.api.VrcPanelUiDispatcher
import moe.lolosia.vrcpanel.api.VrcPanelUserProfile
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.auth.AccountService
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.engine.EngineHost
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.osc.OscBridge
import moe.lolosia.vrcpanel.osc.VrcPanelOscRelay
import moe.lolosia.vrcpanel.outfit.OutfitService
import moe.lolosia.vrcpanel.service.VrcPanelUiService
import moe.lolosia.vrcpanel.state.VrcPanelState
import moe.lolosia.vrcpanel.surface.SurfaceService
import moe.lolosia.vrcpanel.wheel.WheelService
import moe.lolosia.vrcpanel.xr.VrcPanelXrUi

/**
 * VRC Panel 的 keel 入口：
 * - 登记控制面板页面并提供 `VrcPanelUiApi` 与 `@PublicApi` 跨插件契约；
 * - 组装账号/好友、原生引擎、OSC、换装、轮盘、surface 与 keel-xr-ui 界面服务；
 * - 只保留生命周期、消息转发与公开契约门面，具体业务逻辑分布在子包服务中。
 */
@KeelPluginMain
class VrcPanelPlugin : Plugin {

    private data class NativeAction(val action: String, val arg: String)
    private data class SurfaceEvent(
        val key: String,
        val type: String,
        val action: String,
        val arg: String,
        val x: Float,
        val y: Float,
        val state: Int,
    )

    private var context: PluginContext? = null
    private var settings = VrcPanelSettings()
    private var dataDir = ""
    private var uiDir = ""
    private var engineDllPath = ""
    private var state = VrcPanelState()

    private var account: AccountService? = null
    private var outfit: OutfitService? = null
    private var oscBridge: OscBridge? = null
    private var wheel: WheelService? = null
    private var surface: SurfaceService? = null
    private var engineHost: EngineHost? = null
    private var xrUi: VrcPanelXrUi? = null
    private var actions: VrcPanelActions? = null

    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null

    private val nativeActions = Channel<NativeAction>(Channel.UNLIMITED)
    private val surfaceEvents = Channel<SurfaceEvent>(Channel.UNLIMITED)
    private var actionJob: Job? = null
    private var surfaceEventJob: Job? = null
    private var service: VrcPanelUiService? = null

    private suspend fun buildSnapshot(): VrcPanelSnapshot {
        val friend = account?.friends
        return VrcPanelSnapshot(
            running = true,
            overlayConnected = engineHost?.api?.isRunning() == true,
            overlayError = state.overlayError,
            oscConnected = oscBridge?.service?.listening == true,
            friendsOnline = friend?.onlineCount() ?: 0,
            note = state.note,
            lastError = state.lastError.ifBlank { friend?.lastError.orEmpty() },
            runtimeMode = settings.runtimeMode,
            loggedIn = state.loggedIn,
            accountId = state.accountId,
            accountName = state.accountName,
            pendingTwoFactor = state.pendingTwoFactor,
            twoFactorMethods = state.twoFactorMethods,
            pipelineConnected = account?.pipeline?.connected == true,
            instanceCount = friend?.instanceCount ?: 0,
            oscNote = state.oscNote.ifBlank { oscBridge?.buildNote().orEmpty() },
            sessionSaved = state.sessionSaved,
        )
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        val uiService = VrcPanelUiService(
            settingsProvider = { settings },
            saveSettingsHandler = { saveAndApplySettings(it) },
            snapshotProvider = { buildSnapshot() },
            accountProvider = { account },
            actionsProvider = { actions },
            outfitProvider = { outfit },
            wheelProvider = { wheel },
            openConsoleHandler = { openConsoleInternal() },
        )
        service = uiService
        context.ui.register(PAGE)
        context.ui.provide(VrcPanelUiDispatcher(uiService))
    }

    override fun onEnable() {
        val ctx = context ?: return
        settings = runCatching { ctx.config.read(VrcPanelSettings.serializer(), SECTION) }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存设置，使用默认值")
                } else {
                    Log.error("读取 VRC Panel 设置失败", cause = it)
                }
            }
            .getOrElse { VrcPanelSettings() }

        dataDir = ctx.dataDir
        val nativeDir = runCatching { ctx.materialize("native") }
            .onFailure { Log.error("物化原生资源失败", cause = it) }
            .getOrNull()
        uiDir = runCatching { ctx.materialize("native-ui") }
            .onFailure { Log.error("物化界面资源失败", cause = it) }
            .getOrNull()
            ?: nativeDir?.let { "$it\\ui" }
            ?: ""
        engineDllPath = if (nativeDir != null) "$nativeDir\\vrcp_engine.dll" else ""
        state = VrcPanelState()

        // PublicApi 目录查找只能在 Worker 线程；onEnable 已在 Worker 线程，先取一次代理
        xrUiHost = runCatching { ctx.keelXrUiPluginOrNull }.getOrNull()
        if (xrUiHost != null) {
            Log.info("已接入 keel-xr-ui 宿主：轮盘槽位改由系统轮盘渲染")
        } else {
            Log.info("未检测到 keel-xr-ui 宿主：轮盘使用 vrc-panel 原生渲染")
        }

        val outfitService = OutfitService(
            storePath = "$dataDir\\osc-presets.json",
            oscProvider = { oscBridge?.service },
            autoReplayProvider = { settings.autoReplayPreset },
            onChanged = { scheduleUiSync() },
        )
        outfit = outfitService
        val accountService = AccountService(
            ctx = ctx,
            state = state,
            proxyProvider = { proxyString() },
            onChanged = { scheduleUiSync() },
            onAvatarChanged = { avatarId, source -> actions?.handleAvatarChanged(avatarId, source) },
            clearOutfit = { outfitService.clear() },
        )
        account = accountService
        val osc = OscBridge(
            ctx = ctx,
            state = state,
            settingsProvider = { settings },
            onStatusChanged = { scheduleUiSync() },
            onAvatarChanged = { avatarId -> actions?.handleAvatarChanged(avatarId, "osc") },
            onParameterChanged = { name, value -> outfitService.onParam(name, value) },
        )
        oscBridge = osc
        val wheelService = WheelService(
            ctx = ctx,
            state = state,
            settingsProvider = { settings },
            engineProvider = { engineHost?.api },
            xrHostProvider = { xrUiHost },
        )
        wheel = wheelService
        val surfaceService = SurfaceService(ctx) { engineHost?.api }
        surface = surfaceService
        val engine = EngineHost(
            ctx = ctx,
            state = state,
            settingsProvider = { settings },
            dataDir = dataDir,
            uiDir = uiDir,
            engineDllPath = engineDllPath,
            xrWheelHostActive = { xrUiHost != null },
            onEngineStarted = {
                surfaceService.resetToast()
                wheelService.schedulePush()
                scheduleUiSync()
            },
            onChanged = { scheduleUiSync() },
        )
        engineHost = engine
        val xr = VrcPanelXrUi(
            ctx = ctx,
            state = state,
            settingsProvider = { settings },
            engineProvider = { engine?.api },
            friendsProvider = { accountService.friends },
            outfitProvider = { outfitService },
            pipelineConnectedProvider = { accountService.pipeline.connected },
            xrHostProvider = { xrUiHost },
            snapshotProvider = { buildSnapshot() },
            outfitStateProvider = { outfitService.stateDto() },
            wheelRegistryProvider = { wheelService.registryItems() },
            oscNoteProvider = { osc.buildNote() },
            onChanged = { scheduleUiSync() },
            onAction = { action, arg -> actions?.handleUiAction(action, arg) },
        )
        xrUi = xr
        actions = VrcPanelActions(
            ctx = ctx,
            state = state,
            account = accountService,
            outfit = outfitService,
            oscBridge = osc,
            wheel = wheelService,
            surface = surfaceService,
            settingsProvider = { settings },
            applyAndSaveSettings = { saveAndApplySettings(it) },
            engineProvider = { engine?.api },
            xrUiProvider = { xr },
            scheduleUiSync = { scheduleUiSync() },
            showToast = { text, durationMs -> surfaceService.showToast(text, durationMs) },
        )

        EngineApi.setActionSink { action, arg -> nativeActions.trySend(NativeAction(action, arg)) }
        EngineApi.setSurfaceEventSink { key, type, action, arg, x, y, stateValue ->
            surfaceEvents.trySend(SurfaceEvent(key, type, action, arg, x, y, stateValue))
        }
        actionJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (item in nativeActions) actions?.handleNativeAction(item.action, item.arg)
        }
        surfaceEventJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (event in surfaceEvents) {
                surfaceService.dispatchEvent(
                    event.key,
                    event.type,
                    event.action,
                    event.arg,
                    event.x,
                    event.y,
                    event.state,
                )
            }
        }

        osc.start()
        osc.startRelay()
        // 插件启用顺序可能早于 keel-xr-ui 注册 PublicApi；先短暂等待宿主再启动引擎（决定是否关闭原生轮盘）
        ctx.scope.launch(ctx.dispatchers.io) {
            awaitXrUiHostIfPending(ctx)
            engine.start()
        }
        xr.start()
        scheduleUiSync()
        ctx.scope.launch(ctx.dispatchers.io) { accountService.bootstrap() }
        Log.info("VRC Panel 已启用（运行模式：${settings.runtimeMode}）")
    }

    override fun onDisable() {
        val ctx = context
        account?.stop()
        oscBridge?.stopRelay()
        oscBridge?.stop()
        xrUi?.stop()
        actionJob?.cancel()
        actionJob = null
        surfaceEventJob?.cancel()
        surfaceEventJob = null
        surface?.stop()
        engineHost?.stop()
        EngineApi.setActionSink(null)
        EngineApi.setSurfaceEventSink(null)
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除轮盘声明失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(VR_WINDOW_KEY) }
                    .onFailure { Log.warn("注销 VRC Panel VR 窗口失败：${it.message}") }
            }
        }
        ctx?.ui?.unprovide("vrcpanel")
        ctx?.ui?.unregister(PAGE.id)
        account = null
        outfit = null
        oscBridge = null
        wheel = null
        surface = null
        engineHost = null
        xrUi = null
        actions = null
        Log.info("VRC Panel 已停止")
    }

    /** 接收 keel-xr 系统轮盘事件与扩展插件经 Keel Message 原始字节段发来的高频 OSC 原始包。 */
    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}）")
                nativeActions.trySend(NativeAction(event.action, event.payload))
            }
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_EVENT) {
            val event = XrHostProtocol.decodeWindowEvent(message.payload) ?: return ByteArray(0)
            if (event.key == VR_WINDOW_KEY) xrUi?.postWindow(event)
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_INPUT) {
            val event = XrHostProtocol.decodeWindowInputEvent(message.payload) ?: return ByteArray(0)
            if (event.key == VR_WINDOW_KEY) xrUi?.postWindowInput(event)
            return ByteArray(0)
        }
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_INPUT) {
            val event = DesktopHostProtocol.decodeDesktopInputEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == DESKTOP_PAGE_KEY) xrUi?.postDesktopInput(event)
            return ByteArray(0)
        }
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_PAGE_EVENT) {
            val event = DesktopHostProtocol.decodeDesktopPageEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == DESKTOP_PAGE_KEY) xrUi?.postDesktopPage(event)
            return ByteArray(0)
        }
        if (message.channel != VrcPanelOscRelay.CHANNEL) return null
        oscBridge?.offerRelay(message.payload)
        return ByteArray(0)
    }

    /** 供扩展插件读取当前 VRChat 模型 id（优先 OSC `/avatar/change`，缺失时回退 API 的 currentAvatar）。 */
    @PublicApi
    suspend fun avatarId(): String = state.effectiveAvatarId()

    /** 当前登录用户的只读资料快照；未登录时字段为空。 */
    @PublicApi
    suspend fun currentUser(): VrcPanelUserProfile = state.userProfile

    /** 当前使用中的模型信息（只读）。 */
    @PublicApi
    suspend fun currentAvatar(): VrcPanelAvatarInfo {
        val profile = state.userProfile
        val currentOutfit = outfit
        val id = state.effectiveAvatarId()
        val matches = id.isNotBlank() && currentOutfit?.avatarId == id
        return VrcPanelAvatarInfo(
            id = id,
            name = if (matches) currentOutfit?.avatarName.orEmpty() else "",
            imageUrl = if (id.isNotBlank() && profile.currentAvatar == id) profile.currentAvatarImageUrl else "",
            tags = if (id.isNotBlank() && profile.currentAvatar == id) profile.currentAvatarTags else emptyList(),
            source = state.avatarSource.ifBlank { if (id.isNotBlank()) "api" else "" },
            paramCount = if (matches) (currentOutfit?.paramCount ?: 0) else -1,
            oscConfigAvailable = matches && currentOutfit?.configAvailable == true,
        )
    }

    /** 账号与 OSC / Pipeline 通道的只读状态快照。 */
    @PublicApi
    suspend fun accountState(): VrcPanelAccountState = VrcPanelAccountState(
        loggedIn = state.loggedIn,
        accountId = state.accountId,
        accountName = state.accountName,
        pendingTwoFactor = state.pendingTwoFactor,
        pipelineConnected = account?.pipeline?.connected == true,
        apiReachable = state.apiReachable,
        oscListening = oscBridge?.service?.listening == true,
        oscQueryAdvertised = oscBridge?.service?.oscQueryAdvertised == true,
        oscQueryHttpPort = oscBridge?.service?.oscQueryHttpPort ?: 0,
        oscQueryError = oscBridge?.service?.oscQueryError.orEmpty(),
    )

    /**
     * 最近一次从 VRChat `/tracking/vrsystem/` 只读输出收到的头显与左右手腕位姿（VRChat 世界坐标）。
     * 需要 VRChat 开启 OSC 并在客户端允许发送 VR 系统位姿；未收到时各部位为 null。
     */
    @PublicApi
    suspend fun trackingState(): VrcPanelTrackingState = oscBridge?.trackingState() ?: VrcPanelTrackingState()

    /** 在线好友位置的只读快照（来自好友缓存与 Pipeline 增量事件）。 */
    @PublicApi
    suspend fun onlineFriends(): VrcPanelOnlineFriends =
        VrcPanelOnlineFriends(friends = account?.friends?.snapshot().orEmpty())

    /**
     * 注册或更新一个轮盘「扩展」子项；[VrcPanelWheelEntry.key] 需以「插件 id.名称」命名。
     * 选中时 VRC Panel 通过 Messenger channel `vrc-panel/wheel-event` 把事件回传给所属插件。
     */
    @PublicApi
    suspend fun registerWheelEntry(entry: VrcPanelWheelEntry): String =
        wheel?.registerWheelEntry(entry) ?: "插件尚未就绪"

    /** 注销轮盘扩展项（插件停用/卸载时调用）。 */
    @PublicApi
    suspend fun unregisterWheelEntry(key: String): String =
        wheel?.unregisterWheelEntry(key) ?: ""

    /**
     * 更新某个轮盘主项的动态展示与子菜单；[VrcPanelWheelMenu.id] 对应注册表项 id。
     * 用于静音/翻译/面捕等插件同步开关状态、语言选项与多点击子项。
     */
    @PublicApi
    suspend fun updateWheelMenu(menu: VrcPanelWheelMenu): String =
        wheel?.updateWheelMenu(menu) ?: "插件尚未就绪"

    /**
     * 供扩展插件复用 VRC Panel 的 OSC 通道发送消息；空串表示成功。
     *
     * 地址以 `/` 开头按完整地址发送，否则补 `/avatar/parameters/` 前缀。
     */
    @PublicApi
    suspend fun sendOscMessages(messages: List<VrcPanelOscMessage>): String =
        oscBridge?.sendMessages(messages) ?: "OSC 服务尚未启动"

    /** 供扩展插件经 VRC Panel 的 OSC 通道发送 VRChat 聊天框消息；空串表示成功。 */
    @PublicApi
    suspend fun sendChatbox(text: String, immediate: Boolean, sound: Boolean): String =
        oscBridge?.sendChatbox(text, immediate, sound) ?: "OSC 服务尚未启动"

    /** 注册或替换一个通用悬浮 UI surface（View = RML/RCSS，后续数据走 overlaySetViewModel）。 */
    @PublicApi
    suspend fun overlayCreate(spec: VrcPanelOverlaySurface): String =
        surface?.overlayCreate(spec) ?: "原生引擎尚未就绪"

    /** 推送 surface 的完整 ViewModel 快照（差异更新由原生层按变量名比较）。 */
    @PublicApi
    suspend fun overlaySetViewModel(viewModel: VrcPanelOverlayViewModel): String =
        surface?.overlaySetViewModel(viewModel) ?: "原生引擎尚未就绪"

    /** 更新 surface 元数据（文档、尺寸、变换、显隐与输入策略）。 */
    @PublicApi
    suspend fun overlayUpdateSurface(spec: VrcPanelOverlaySurface): String =
        surface?.overlayUpdateSurface(spec) ?: "原生引擎尚未就绪"

    /** 销毁 surface；引擎停止/插件停用时也会自动清理全部 surface。 */
    @PublicApi
    suspend fun overlayRemove(key: String): String =
        surface?.overlayRemove(key) ?: "原生引擎尚未就绪"

    /**
     * 在视野下方显示一条跟随视角的 Toast，约 [durationMs] 毫秒后自动淡出/隐藏。
     * 连续调用会替换上一条消息，不堆叠；不接收任何输入。
     */
    @PublicApi
    suspend fun showToast(text: String, durationMs: Int = 1800): String =
        surface?.showToast(text, durationMs) ?: "原生引擎尚未就绪"

    /** 触摸/指针注入：x/y 为归一化坐标（0..1），state 0=move / 1=down / 2=up。 */
    @PublicApi
    suspend fun overlaySimulateTouch(key: String, x: Float, y: Float, state: Int): String =
        surface?.overlaySimulateTouch(key, x, y, state) ?: "原生引擎尚未就绪"

    private suspend fun openConsoleInternal(): String {
        val ctx = context ?: return "插件尚未就绪"
        return try {
            ctx.server.messenger.post(
                Message(
                    target = "console",
                    channel = "console",
                    payload = "open".encodeToByteArray(),
                ),
            )
            ""
        } catch (e: Throwable) {
            Log.error("打开 Keel 终端失败", cause = e)
            e.message ?: "打开终端失败"
        }
    }

    private suspend fun saveAndApplySettings(next: VrcPanelSettings) {
        val previous = settings
        applySettings(next)
        val engineChanged = previous.runtimeMode != settings.runtimeMode ||
            previous.fontPath != settings.fontPath ||
            previous.overlayEnabled != settings.overlayEnabled ||
            previous.wheelEnabled != settings.wheelEnabled ||
            previous.dashboardView != settings.dashboardView ||
            previous.overlayOffsetX != settings.overlayOffsetX ||
            previous.overlayOffsetY != settings.overlayOffsetY ||
            previous.overlayDistance != settings.overlayDistance ||
            previous.overlayScale != settings.overlayScale ||
            previous.overlayOpacity != settings.overlayOpacity
        if (engineChanged) {
            engineHost?.stop()
            engineHost?.start()
        } else {
            if (previous.wheelBoundaryStrength != settings.wheelBoundaryStrength) {
                engineHost?.api?.setWheelBoundaryStrength(settings.wheelBoundaryStrength.coerceIn(1, 20).toDouble())
            }
            wheel?.schedulePush()
        }
        val oscChanged = previous.oscHost != settings.oscHost ||
            previous.oscPort != settings.oscPort ||
            previous.oscListenPort != settings.oscListenPort
        if (oscChanged) {
            oscBridge?.start()
        }
        val proxyChanged = previous.proxyHost != settings.proxyHost ||
            previous.proxyPort != settings.proxyPort
        if (proxyChanged && state.loggedIn) {
            account?.restartPipeline()
        }
        scheduleUiSync()
    }

    private fun applySettings(next: VrcPanelSettings) {
        val ctx = context ?: return
        settings = next
        runCatching {
            ctx.config.write(VrcPanelSettings.serializer(), settings, SECTION)
            ctx.config.save()
        }.onFailure {
            Log.error("保存 VRC Panel 设置失败", cause = it)
        }
        wheel?.schedulePush()
    }

    private fun scheduleUiSync() {
        xrUi?.scheduleSync()
    }

    private fun proxyString(): String {
        val port = settings.proxyPort
        if (port !in 1..65535) return ""
        val host = settings.proxyHost.trim().ifBlank { "127.0.0.1" }
        return "$host:$port"
    }

    /** 启动引擎前短暂等待 keel-xr-ui 宿主注册（目录查找经 Worker 线程），避免两套轮盘同时存在。 */
    private suspend fun awaitXrUiHostIfPending(ctx: PluginContext) {
        if (xrUiHost != null) return
        repeat(15) {
            delay(100)
            val late = runCatching { ctx.onWorker { ctx.keelXrUiPluginOrNull } }.getOrNull()
            if (late != null) {
                xrUiHost = late
                Log.info("已延迟接入 keel-xr-ui 宿主：轮盘槽位改由系统轮盘渲染")
                return
            }
        }
    }

    companion object {
        const val SECTION = "vrcpanel"
        const val PLUGIN_ID = "vrc-panel"
        private const val DESKTOP_PAGE_KEY = "vrc-panel/main"
        private const val VR_WINDOW_KEY = "vrc-panel.main"

        val PAGE = UiPage(
            id = "main",
            title = "VRC Panel",
            order = 30,
            entry = "index.html",
        )
    }
}
