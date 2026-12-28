package moe.lolosia.vrcpanel.plugin

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.lolosia.vrcpanel.api.VrcPanelAccountState
import moe.lolosia.vrcpanel.api.VrcPanelAvatarInfo
import moe.lolosia.vrcpanel.api.VrcPanelOnlineFriends
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.DesktopInputEvent
import moe.lolosia.keelxr.api.DesktopInputType
import moe.lolosia.keelxr.api.DesktopPageDeclaration
import moe.lolosia.keelxr.api.DesktopPageEvent
import moe.lolosia.keelxr.api.DesktopPageEventType
import moe.lolosia.keelxr.api.OverlayInputMode
import moe.lolosia.keelxr.api.OverlaySurfaceDescriptor
import moe.lolosia.keelxr.api.OverlaySurfaceEvent
import moe.lolosia.keelxr.api.OverlayTransform
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.api.WindowAspect
import moe.lolosia.keelxr.api.WindowBackground
import moe.lolosia.keelxr.api.WindowCapabilities
import moe.lolosia.keelxr.api.WindowDeclaration
import moe.lolosia.keelxr.api.WindowEvent
import moe.lolosia.keelxr.api.WindowEventType
import moe.lolosia.keelxr.api.WindowFramePayload
import moe.lolosia.keelxr.api.WindowInputEvent
import moe.lolosia.keelxr.api.WindowInputType
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrDesktopPlugin
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrDesktopPluginOrNull
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.vrcpanel.api.VrcPanelOverlaySurface
import moe.lolosia.vrcpanel.api.VrcPanelOverlayViewModel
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
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.api.VrcPanelTrackingState
import moe.lolosia.vrcpanel.api.VrcPanelUiApi
import moe.lolosia.vrcpanel.api.VrcPanelUiDispatcher
import moe.lolosia.vrcpanel.api.VrcPanelUserProfile
import moe.lolosia.vrcpanel.api.VrcPanelWheelChild
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelEvent
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import platform.posix.getenv
import platform.windows.SW_SHOWNORMAL
import platform.windows.ShellExecuteW
import vrcp.VRCP_WHEEL_CHILD_MAX
import vrcp.VRCP_WHEEL_SLOT_COUNT

/**
 * VRC Panel 的 keel 入口：
 * - 登记控制面板页面并提供 `VrcPanelUiApi`；
 * - 加载 `vrcp_engine.dll` 打开桌面预览窗口（临时替代 OpenVR），把好友位置推给 RmlUi；
 * - 维护 VRChat 会话（DPAPI 保存 Cookie）、在线好友位置缓存、Pipeline 实时事件与 OSC 收发。
 */
@KeelPluginMain
class VrcPanelPlugin : Plugin {

    private data class NativeAction(val action: String, val arg: String)
    private data class WheelRegistryItem(
        val id: String,
        val label: String,
        val description: String,
        val icon: String,
        val action: String,
        val arg: String,
        val defaultVisible: Boolean,
        val order: Int,
        val kind: Int = 0,
        val hasSubmenu: Boolean = false,
    )
    private data class SurfaceEvent(
        val key: String,
        val type: String,
        val action: String,
        val arg: String,
        val x: Float,
        val y: Float,
        val state: Int,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var context: PluginContext? = null
    private var settings = VrcPanelSettings()
    private var engine: EngineApi? = null
    private var engineDllPath = ""
    private var dataDir = ""
    private var uiDir = ""

    private var api: VrcApi? = null
    private var sessionStore: SessionStore? = null
    private var friendService: FriendService? = null
    private var outfitService: OutfitService? = null
    private var pipeline: PipelineClient? = null
    private var osc: OscService? = null

    @Volatile
    private var loggedIn = false
    @Volatile
    private var accountId = ""
    @Volatile
    private var accountName = ""
    @Volatile
    private var pendingTwoFactor = false
    @Volatile
    private var twoFactorMethods: List<String> = emptyList()
    @Volatile
    private var note = ""
    @Volatile
    private var lastError = ""
    @Volatile
    private var noticeText = ""
    @Volatile
    private var overlayError = ""
    @Volatile
    private var sessionSaved = false
    @Volatile
    private var apiReachable = false
    @Volatile
    private var oscNote = ""
    @Volatile
    private var oscParamCount = -1
    @Volatile
    private var currentAvatarId = ""
    @Volatile
    private var apiAvatarId = ""
    @Volatile
    private var avatarSource = ""
    @Volatile
    private var userProfile = VrcPanelUserProfile()
    @Volatile
    private var profileErrorNoted = false
    @Volatile
    private var page = "friends"

    private val nativeActions = Channel<NativeAction>(Channel.UNLIMITED)
    private val surfaceEvents = Channel<SurfaceEvent>(Channel.UNLIMITED)
    private val uiMutex = Mutex()
    private val refreshMutex = Mutex()
    private val wheelMutex = Mutex()
    private val wheelEntries = LinkedHashMap<String, VrcPanelWheelEntry>()
    private val wheelMenus = LinkedHashMap<String, VrcPanelWheelMenu>()
    private var micMuted = false
    private var toastJob: Job? = null
    private var toastReady = false
    private var toastRevision = 0L
    private var uiSyncJob: Job? = null
    private var actionJob: Job? = null
    private var surfaceEventJob: Job? = null
    private var profileJob: Job? = null
    private var mockRetryAttempts = 0
    private var oscRelayChannel: Channel<ByteArray>? = null
    private var oscRelayJob: Job? = null
    /** 上游 keel-xr-ui 宿主（存在时轮盘槽位改由系统轮盘渲染，原生轮盘关闭）。 */
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
    @Volatile
    private var xrWheelErrorNoted = false
    private var xrWheelSignature = ""

    private data class VrCachedData(
        val page: String,
        val account: String,
        val status: String,
        val summary: String,
        val notice: String,
        val footer: String,
        val loading: Boolean,
        val emptyTitle: String,
        val emptyDesc: String,
        val rows: List<EngineApi.Row>,
    )

    /** 桌面输入/页面事件、VR 窗口事件与页面动作统一排队，由 xrUiJob 单线程消费。 */
    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String, val arg: String = "") : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private var xrUiJob: Job? = null
    private var desktopHost: KeelXrDesktopPlugin? = null
    private var desktopRuntime: UiRuntime? = null
    private var desktopScreen: VrcPanelDesktopScreen? = null
    private var desktopRegistered = false
    private var desktopFrameRevision = 0
    private var desktopSubmittedRevision = -1
    private var desktopLookupTicks = 0
    private var desktopLookupAttempts = 0
    private var desktopErrorNoted = false
    private var vrRuntime: UiRuntime? = null
    private var vrScreen: VrcPanelVrScreen? = null
    private var vrWindowReady = false
    private var vrWindowClosed = false
    private var vrWindowInitialized = false
    private var vrOpenRequested = false
    private var vrFrameRevision = 0
    private var vrSubmittedRevision = -1
    private var vrErrorNoted = false
    @Volatile
    private var cachedVrData: VrCachedData? = null
    @Volatile
    private var vrUiAvailable = false

    private val service = object : VrcPanelUiApi {

        override suspend fun state(): VrcPanelSnapshot = buildSnapshot()

        override suspend fun settings(): VrcPanelSettings = this@VrcPanelPlugin.settings

        override suspend fun saveSettings(settings: VrcPanelSettings) {
            val previous = this@VrcPanelPlugin.settings
            applySettings(settings)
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
                engine?.stop()
                startEngine()
            } else {
                if (previous.wheelBoundaryStrength != settings.wheelBoundaryStrength) {
                    engine?.setWheelBoundaryStrength(settings.wheelBoundaryStrength.coerceIn(1, 20).toDouble())
                }
                scheduleWheelItemsPush()
            }
            val oscChanged = previous.oscHost != settings.oscHost ||
                previous.oscPort != settings.oscPort ||
                previous.oscListenPort != settings.oscListenPort
            if (oscChanged) {
                osc?.stop()
                startOsc()
            }
            val proxyChanged = previous.proxyHost != settings.proxyHost ||
                previous.proxyPort != settings.proxyPort
            if (proxyChanged && loggedIn) {
                pipeline?.stop()
                pipeline?.start()
            }
            scheduleUiSync()
        }

        override suspend fun login(request: LoginRequest): String {
            val client = api ?: return "插件尚未就绪"
            if (request.username.isBlank() || request.password.isBlank()) return "请输入账号和密码"
            pendingTwoFactor = false
            twoFactorMethods = emptyList()
            lastError = ""
            noticeText = ""
            return try {
                val outcome = client.login(request.username.trim(), request.password)
                applyAuthOutcome(outcome)
            } catch (e: Throwable) {
                val message = e.message ?: "登录失败"
                lastError = message
                scheduleUiSync()
                message
            }
        }

        override suspend fun verifyTwoFactor(request: TwoFactorRequest): String {
            val client = api ?: return "插件尚未就绪"
            if (request.code.isBlank()) return "请输入验证码"
            return try {
                val outcome = client.verifyTwoFactor(request.code, request.method)
                applyAuthOutcome(outcome)
            } catch (e: Throwable) {
                val message = e.message ?: "验证失败"
                lastError = message
                scheduleUiSync()
                message
            }
        }

        override suspend fun logout(): String {
            api?.clearCookies()
            sessionStore?.clear()
            pipeline?.stop()
            friendService?.clear()
            outfitService?.clear()
            loggedIn = false
            accountId = ""
            accountName = ""
            pendingTwoFactor = false
            twoFactorMethods = emptyList()
            sessionSaved = false
            note = "已退出登录"
            lastError = ""
            noticeText = ""
            oscParamCount = -1
            profileJob?.cancel()
            profileJob = null
            userProfile = VrcPanelUserProfile()
            apiAvatarId = ""
            avatarSource = ""
            profileErrorNoted = false
            currentAvatarId = ""
            scheduleUiSync()
            return ""
        }

        override suspend fun refresh(): String {
            if (page == "outfits") {
                page = "friends"
                scheduleUiSync()
            }
            return refreshFriendsNow()
        }

        override suspend fun outfitState(): OutfitStateDto =
            outfitService?.stateDto() ?: OutfitStateDto(hint = "换装服务尚未就绪")

        override suspend fun applyPreset(request: PresetRef): String = applyPresetNow(request.id)

        override suspend fun deletePreset(request: PresetRef): String = deletePresetNow(request.id)

        override suspend fun savePreset(request: SavePresetRequest): String = savePresetNow(request.name)

        override suspend fun openConsole(): String {
            val ctx = context ?: return "插件尚未就绪"
            return runCatching {
                ctx.server.messenger.post(
                    Message(
                        target = "console",
                        channel = "console",
                        payload = "open".encodeToByteArray(),
                    ),
                )
                ""
            }.getOrElse { it.message ?: "打开终端失败" }
        }

        override suspend fun wheelRegistry(): VrcPanelWheelRegistry = wheelMutex.withLock {
            VrcPanelWheelRegistry(
                items = registryItemsLocked().map { item ->
                    VrcPanelWheelRegistry.Item(
                        id = item.id,
                        label = item.label,
                        description = item.description,
                        icon = item.icon,
                        defaultVisible = item.defaultVisible,
                    )
                },
            )
        }
    }

    private suspend fun buildSnapshot(): VrcPanelSnapshot = VrcPanelSnapshot(
        running = true,
        overlayConnected = engine?.isRunning() == true,
        overlayError = overlayError,
        oscConnected = osc?.listening == true,
        friendsOnline = friendService?.onlineCount() ?: 0,
        note = note,
        lastError = lastError.ifBlank { friendService?.lastError.orEmpty() },
        runtimeMode = settings.runtimeMode,
        loggedIn = loggedIn,
        accountId = accountId,
        accountName = accountName,
        pendingTwoFactor = pendingTwoFactor,
        twoFactorMethods = twoFactorMethods,
        pipelineConnected = pipeline?.connected == true,
        instanceCount = friendService?.instanceCount ?: 0,
        oscNote = oscNote.ifBlank { buildOscNote() },
        sessionSaved = sessionSaved,
    )

    private suspend fun readOutfitState(): OutfitStateDto =
        outfitService?.stateDto() ?: OutfitStateDto(hint = "换装服务尚未就绪")

    private suspend fun currentWheelRegistryItems(): List<VrcPanelWheelRegistry.Item> = wheelMutex.withLock {
        registryItemsLocked().map { item ->
            VrcPanelWheelRegistry.Item(
                id = item.id,
                label = item.label,
                description = item.description,
                icon = item.icon,
                defaultVisible = item.defaultVisible,
            )
        }
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        context.ui.register(PAGE)
        context.ui.provide(VrcPanelUiDispatcher(service))
    }

    override fun onEnable() {
        val ctx = context ?: return
        settings = runCatching { ctx.config.read(VrcPanelSettings.serializer(), SECTION) }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存设置，使用默认值")
                } else {
                    Log.warn("读取设置失败：${it::class.simpleName} ${it.message}")
                }
            }
            .getOrElse { VrcPanelSettings() }

        dataDir = ctx.dataDir
        val nativeDir = runCatching { ctx.materialize("native") }
            .onFailure { Log.warn("物化原生资源失败：${it.message}") }
            .getOrNull()
        uiDir = runCatching { ctx.materialize("native-ui") }
            .onFailure { Log.warn("物化界面资源失败：${it.message}") }
            .getOrNull()
            ?: nativeDir?.let { "$it\\ui" }
            ?: ""
        engineDllPath = if (nativeDir != null) "$nativeDir\\vrcp_engine.dll" else ""
        sessionStore = SessionStore("$dataDir\\session.bin")
        api = VrcApi(ctx) { proxyString() }
        friendService = FriendService(api!!) { scheduleUiSync() }
        pipeline = PipelineClient(
            ctx = ctx,
            api = api!!,
            proxyProvider = { proxyString() },
            onEvent = { type, content -> friendService?.applyPipelineEvent(type, content) },
            onStateChanged = { scheduleUiSync() },
        )
        osc = OscService(
            ctx = ctx,
            host = settings.oscHost,
            port = settings.oscPort,
            listenPort = settings.oscListenPort,
            routesProvider = { settings.oscRoutes },
            onStatusChanged = { scheduleUiSync() },
            onAvatarChanged = { avatarId -> handleAvatarChanged(avatarId) },
            onParameterChanged = { name, value -> outfitService?.onParam(name, value) },
        )
        outfitService = OutfitService(
            storePath = "$dataDir\\osc-presets.json",
            oscProvider = { osc },
            autoReplayProvider = { settings.autoReplayPreset },
            onChanged = { scheduleUiSync() },
        )

        // PublicApi 目录查找只能在 Worker 线程；onEnable 已在 Worker 线程，先取一次代理
        xrUiHost = runCatching { ctx.keelXrUiPluginOrNull }.getOrNull()
        if (xrUiHost != null) {
            Log.info("已接入 keel-xr-ui 宿主：轮盘槽位改由系统轮盘渲染")
        } else {
            Log.info("未检测到 keel-xr-ui 宿主：轮盘使用 vrc-panel 原生渲染")
        }
        EngineApi.setActionSink { action, arg -> nativeActions.trySend(NativeAction(action, arg)) }
        EngineApi.setSurfaceEventSink { key, type, action, arg, x, y, state ->
            surfaceEvents.trySend(SurfaceEvent(key, type, action, arg, x, y, state))
        }
        actionJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (item in nativeActions) handleNativeAction(item)
        }
        surfaceEventJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (event in surfaceEvents) dispatchSurfaceEvent(event)
        }

        startOsc()
        startOscRelay()
        // 插件启用顺序可能早于 keel-xr-ui 注册 PublicApi；先短暂等待宿主再启动引擎（决定是否关闭原生轮盘）
        ctx.scope.launch(ctx.dispatchers.io) {
            awaitXrUiHostIfPending(ctx)
            startEngine()
        }
        startXrUiLoop(ctx)
        scheduleUiSync()
        ctx.scope.launch(ctx.dispatchers.io) { bootstrap() }
        Log.info("VRC Panel 已启用（运行模式：${settings.runtimeMode}）")
    }

    override fun onDisable() {
        val ctx = context
        pipeline?.stop()
        stopOscRelay()
        osc?.stop()
        uiSyncJob?.cancel()
        actionJob?.cancel()
        surfaceEventJob?.cancel()
        xrUiJob?.cancel()
        xrUiJob = null
        profileJob?.cancel()
        profileJob = null
        toastJob?.cancel()
        toastJob = null
        toastReady = false
        runCatching { engine?.stop() }
            .onFailure { Log.warn("停止原生窗口失败：${it.message}") }
        EngineApi.setActionSink(null)
        EngineApi.setSurfaceEventSink(null)
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        val currentDesktopHost = desktopHost
        desktopHost = null
        desktopRuntime = null
        desktopScreen = null
        desktopRegistered = false
        vrRuntime = null
        vrScreen = null
        vrWindowReady = false
        vrWindowClosed = false
        vrWindowInitialized = false
        vrOpenRequested = false
        cachedVrData = null
        vrUiAvailable = false
        xrWheelSignature = ""
        xrWheelErrorNoted = false
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除轮盘声明失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(VR_WINDOW_KEY) }
                    .onFailure { Log.warn("注销 VRC Panel VR 窗口失败：${it.message}") }
            }
        }
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销 VRC Panel 桌面页面失败：${it.message}") }
            }
        }
        ctx?.ui?.unprovide("vrcpanel")
        ctx?.ui?.unregister(PAGE.id)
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
            if (event.key == VR_WINDOW_KEY) uiEvents.trySend(UiEvent.Window(event))
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_INPUT) {
            val event = XrHostProtocol.decodeWindowInputEvent(message.payload) ?: return ByteArray(0)
            if (event.key == VR_WINDOW_KEY) uiEvents.trySend(UiEvent.WindowInput(event))
            return ByteArray(0)
        }
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_INPUT) {
            val event = DesktopHostProtocol.decodeDesktopInputEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == DESKTOP_PAGE_KEY) uiEvents.trySend(UiEvent.DesktopInput(event))
            return ByteArray(0)
        }
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_PAGE_EVENT) {
            val event = DesktopHostProtocol.decodeDesktopPageEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == DESKTOP_PAGE_KEY) uiEvents.trySend(UiEvent.DesktopPage(event))
            return ByteArray(0)
        }
        if (message.channel != VrcPanelOscRelay.CHANNEL) return null
        oscRelayChannel?.trySend(message.payload)
        return ByteArray(0)
    }

    /** 供扩展插件读取当前 VRChat 模型 id（优先 OSC `/avatar/change`，缺失时回退 API 的 currentAvatar）。 */
    @PublicApi
    suspend fun avatarId(): String = effectiveAvatarId()

    /** 当前登录用户的只读资料快照；未登录时字段为空。 */
    @PublicApi
    suspend fun currentUser(): VrcPanelUserProfile = userProfile

    /** 当前使用中的模型信息（只读）。 */
    @PublicApi
    suspend fun currentAvatar(): VrcPanelAvatarInfo {
        val profile = userProfile
        val outfit = outfitService
        val id = effectiveAvatarId()
        val matches = id.isNotBlank() && outfit?.avatarId == id
        return VrcPanelAvatarInfo(
            id = id,
            name = if (matches) outfit?.avatarName.orEmpty() else "",
            imageUrl = if (id.isNotBlank() && profile.currentAvatar == id) profile.currentAvatarImageUrl else "",
            tags = if (id.isNotBlank() && profile.currentAvatar == id) profile.currentAvatarTags else emptyList(),
            source = avatarSource.ifBlank { if (id.isNotBlank()) "api" else "" },
            paramCount = if (matches) (outfit?.paramCount ?: 0) else -1,
            oscConfigAvailable = matches && outfit?.configAvailable == true,
        )
    }

    /** 账号与 OSC / Pipeline 通道的只读状态快照。 */
    @PublicApi
    suspend fun accountState(): VrcPanelAccountState = VrcPanelAccountState(
        loggedIn = loggedIn,
        accountId = accountId,
        accountName = accountName,
        pendingTwoFactor = pendingTwoFactor,
        pipelineConnected = pipeline?.connected == true,
        apiReachable = apiReachable,
        oscListening = osc?.listening == true,
        oscQueryAdvertised = osc?.oscQueryAdvertised == true,
        oscQueryHttpPort = osc?.oscQueryHttpPort ?: 0,
        oscQueryError = osc?.oscQueryError.orEmpty(),
    )

    /**
     * 最近一次从 VRChat `/tracking/vrsystem/` 只读输出收到的头显与左右手腕位姿（VRChat 世界坐标）。
     * 需要 VRChat 开启 OSC 并在客户端允许发送 VR 系统位姿；未收到时各部位为 null。
     */
    @PublicApi
    suspend fun trackingState(): VrcPanelTrackingState = osc?.trackingState() ?: VrcPanelTrackingState()

    /** 在线好友位置的只读快照（来自好友缓存与 Pipeline 增量事件）。 */
    @PublicApi
    suspend fun onlineFriends(): VrcPanelOnlineFriends =
        VrcPanelOnlineFriends(friends = friendService?.snapshot().orEmpty())

    /**
     * 注册或更新一个轮盘「扩展」子项；[VrcPanelWheelEntry.key] 需以「插件 id.名称」命名。
     * 选中时 VRC Panel 通过 Messenger channel `vrc-panel/wheel-event` 把事件回传给所属插件。
     */
    @PublicApi
    suspend fun registerWheelEntry(entry: VrcPanelWheelEntry): String {
        val key = clipUtf8(entry.key.trim(), 120)
        if (key.isBlank() || !key.contains('.')) return "轮盘扩展项 key 需形如「插件 id.名称」"
        val owner = key.substringBefore('.')
        if (owner.isBlank() || owner == key) return "轮盘扩展项 key 缺少插件 id 前缀"
        val label = clipUtf8(entry.label.trim(), 60)
        if (label.isBlank()) return "轮盘扩展项 label 不能为空"
        return wheelMutex.withLock {
            if (key !in wheelEntries && wheelEntries.size >= WHEEL_EXTENSION_LIMIT) {
                return@withLock "轮盘扩展项已达上限（$WHEEL_EXTENSION_LIMIT 项）"
            }
            val normalized = VrcPanelWheelEntry(
                key = key,
                label = label,
                action = clipUtf8(entry.action.trim().ifBlank { "invoke" }, 60),
                arg = clipUtf8(entry.arg.trim(), 120),
                description = clipUtf8(entry.description.trim(), 120),
                icon = clipUtf8(entry.icon.trim(), 120),
                order = entry.order,
            )
            wheelEntries.remove(key)
            wheelEntries[key] = normalized
            pushWheelItemsLocked()
            Log.info("已注册轮盘扩展项：$key（$label）")
            ""
        }
    }

    /** 注销轮盘扩展项（插件停用/卸载时调用）。 */
    @PublicApi
    suspend fun unregisterWheelEntry(key: String): String {
        val normalized = clipUtf8(key.trim(), 120)
        if (normalized.isBlank()) return ""
        wheelMutex.withLock {
            if (wheelEntries.remove(normalized) != null) {
                pushWheelItemsLocked()
                Log.info("已注销轮盘扩展项：$normalized")
            }
        }
        return ""
    }

    /**
     * 更新某个轮盘主项的动态展示与子菜单；[VrcPanelWheelMenu.id] 对应注册表项 id。
     * 用于静音/翻译/面捕等插件同步开关状态、语言选项与多点击子项。
     */
    @PublicApi
    suspend fun updateWheelMenu(menu: VrcPanelWheelMenu): String {
        val id = clipUtf8(menu.id.trim(), 120)
        if (id.isBlank()) return "轮盘菜单 id 不能为空"
        val normalized = menu.copy(
            id = id,
            label = clipUtf8(menu.label.trim(), 60),
            description = clipUtf8(menu.description.trim(), 120),
            icon = clipUtf8(menu.icon.trim(), 120),
            children = menu.children.map { child ->
                child.copy(
                    offset = child.offset.coerceIn(-8, 8),
                    label = clipUtf8(child.label.trim(), 60),
                    description = clipUtf8(child.description.trim(), 120),
                    icon = clipUtf8(child.icon.trim(), 120),
                    action = clipUtf8(child.action.trim().ifBlank { WHEEL_ENTRY_ACTION }, 60),
                    arg = clipUtf8(child.arg.trim(), 120),
                    kind = child.kind.coerceIn(0, 1),
                )
            },
        )
        wheelMutex.withLock {
            wheelMenus[id] = normalized
            pushWheelItemsLocked()
        }
        return ""
    }

    /**
     * 供扩展插件复用 VRC Panel 的 OSC 通道发送消息；空串表示成功。
     *
     * 地址以 `/` 开头按完整地址发送，否则补 `/avatar/parameters/` 前缀。
     */
    @PublicApi
    suspend fun sendOscMessages(messages: List<VrcPanelOscMessage>): String {
        val service = osc ?: return "OSC 服务尚未启动"
        val entries = messages.map { message ->
            val value = when (message.kind) {
                VrcPanelOscKind.BOOL -> OscService.Value.BoolValue(message.boolValue)
                VrcPanelOscKind.INT -> OscService.Value.IntValue(message.intValue)
                VrcPanelOscKind.FLOAT -> OscService.Value.FloatValue(message.floatValue)
                VrcPanelOscKind.STRING -> OscService.Value.StringValue(message.stringValue)
            }
            val address = if (message.address.startsWith("/")) {
                message.address
            } else {
                "/avatar/parameters/${message.address}"
            }
            address to listOf(value)
        }
        return if (service.sendBatch(entries)) "" else service.lastError.ifBlank { "OSC 发送失败" }
    }

    /** 供扩展插件经 VRC Panel 的 OSC 通道发送 VRChat 聊天框消息；空串表示成功。 */
    @PublicApi
    suspend fun sendChatbox(text: String, immediate: Boolean, sound: Boolean): String {
        val service = osc ?: return "OSC 服务尚未启动"
        val ok = service.sendMessage(
            "/chatbox/input",
            listOf(
                OscService.Value.StringValue(text),
                OscService.Value.BoolValue(immediate),
                OscService.Value.BoolValue(sound),
            ),
        )
        return if (ok) "" else service.lastError.ifBlank { "OSC 发送失败" }
    }

    /** 注册或替换一个通用悬浮 UI surface（View = RML/RCSS，后续数据走 overlaySetViewModel）。 */
    @PublicApi
    suspend fun overlayCreate(spec: VrcPanelOverlaySurface): String {
        val desc = spec.descriptor
        if (desc.key.isBlank()) return "surface key 不能为空"
        val api = engine ?: return "原生引擎尚未就绪"
        if (!api.isRunning()) return "原生引擎未运行"
        val transform = desc.transform
        val code = api.createSurface(
            key = desc.key,
            title = desc.title.ifBlank { desc.key },
            width = desc.widthPx.coerceIn(64, 4096),
            height = desc.heightPx.coerceIn(64, 4096),
            rml = spec.rml,
            rcss = spec.rcss,
            visible = desc.visible,
            interactive = desc.interactive,
            clickThrough = desc.clickThrough,
            inputMode = desc.inputMode.cValue,
            offsetX = transform.offsetX,
            offsetY = transform.offsetY,
            distance = transform.distance,
            scale = transform.scale,
            opacity = transform.opacity,
        )
        return if (code == 0) "" else api.lastError().ifBlank { "创建 surface 失败（code=$code）" }
    }

    /** 推送 surface 的完整 ViewModel 快照（差异更新由原生层按变量名比较）。 */
    @PublicApi
    suspend fun overlaySetViewModel(viewModel: VrcPanelOverlayViewModel): String {
        val api = engine ?: return "原生引擎尚未就绪"
        if (viewModel.key.isBlank()) return "surface key 不能为空"
        val rows = viewModel.rows.map {
            EngineApi.SurfaceRow(it.key, it.title, it.meta, it.value, it.state, it.action, it.arg)
        }
        val ok = api.setSurfaceViewModel(
            viewModel.key,
            EngineApi.SurfaceViewModel(viewModel.scalars, rows),
        )
        return if (ok) "" else api.lastError().ifBlank { "更新 surface ViewModel 失败" }
    }

    /** 更新 surface 元数据（文档、尺寸、变换、显隐与输入策略）。 */
    @PublicApi
    suspend fun overlayUpdateSurface(spec: VrcPanelOverlaySurface): String {
        val desc = spec.descriptor
        val api = engine ?: return "原生引擎尚未就绪"
        if (desc.key.isBlank()) return "surface key 不能为空"
        if (spec.rml.isNotBlank()) api.setSurfaceDocument(desc.key, spec.rml, spec.rcss)
        api.resizeSurface(desc.key, desc.widthPx.coerceIn(64, 4096), desc.heightPx.coerceIn(64, 4096))
        api.setSurfaceTransform(
            desc.key,
            desc.transform.offsetX,
            desc.transform.offsetY,
            desc.transform.distance,
            desc.transform.scale,
            desc.transform.opacity,
        )
        api.setSurfaceVisible(desc.key, desc.visible)
        api.setSurfaceInput(desc.key, desc.inputMode.cValue, desc.interactive, desc.clickThrough)
        return ""
    }

    /** 销毁 surface；引擎停止/插件停用时也会自动清理全部 surface。 */
    @PublicApi
    suspend fun overlayRemove(key: String): String {
        val api = engine ?: return "原生引擎尚未就绪"
        if (key.isBlank()) return "surface key 不能为空"
        val code = api.destroySurface(key)
        return if (code == 0 || code == -7) "" else api.lastError().ifBlank { "销毁 surface 失败（code=$code）" }
    }

    /**
     * 在视野下方显示一条跟随视角的 Toast，约 [durationMs] 毫秒后自动淡出/隐藏。
     * 连续调用会替换上一条消息，不堆叠；不接收任何输入。
     */
    @PublicApi
    suspend fun showToast(text: String, durationMs: Int = 1800): String {
        val message = clipUtf8(text.trim(), 80)
        if (message.isBlank()) return ""
        val api = engine ?: return "原生引擎尚未就绪"
        if (!api.isRunning()) return "原生引擎未运行"
        if (!toastReady) {
            val created = overlayCreate(toastSpec(visible = false))
            if (created.isNotBlank()) return created
            toastReady = true
        }
        val setError = overlaySetViewModel(
            VrcPanelOverlayViewModel(
                key = TOAST_KEY,
                scalars = mapOf("title" to message),
                rows = emptyList(),
                revision = ++toastRevision,
            ),
        )
        if (setError.isNotBlank()) return setError
        val showError = overlayUpdateSurface(toastSpec(visible = true))
        if (showError.isNotBlank()) return showError
        toastJob?.cancel()
        val current = context ?: return ""
        toastJob = current.scope.launch(current.dispatchers.io) {
            delay(durationMs.coerceIn(500, 10000).toLong())
            val hideError = runCatching { overlayUpdateSurface(toastSpec(visible = false)) }
                .getOrElse { it.message.orEmpty() }
            if (hideError.isNotBlank()) Log.warn("隐藏 Toast 失败：$hideError")
        }
        return ""
    }

    private fun toastSpec(visible: Boolean): VrcPanelOverlaySurface = VrcPanelOverlaySurface(
        descriptor = OverlaySurfaceDescriptor(
            key = TOAST_KEY,
            title = "VRC Panel Toast",
            widthPx = 1024,
            heightPx = 140,
            visible = visible,
            interactive = false,
            clickThrough = true,
            inputMode = OverlayInputMode.NONE,
            transform = OverlayTransform(
                offsetX = 0.0,
                offsetY = -0.58,
                distance = 1.2,
                scale = 0.72,
                opacity = 0.96,
            ),
        ),
        rml = TOAST_RML,
        rcss = TOAST_RCSS,
    )

    /** 触摸/指针注入：x/y 为归一化坐标（0..1），state 0=move / 1=down / 2=up。 */
    @PublicApi
    suspend fun overlaySimulateTouch(key: String, x: Float, y: Float, state: Int): String {
        val api = engine ?: return "原生引擎尚未就绪"
        if (key.isBlank()) return "surface key 不能为空"
        api.simulateSurfaceTouch(key, x, y, state)
        return ""
    }

    private fun applyAuthOutcome(outcome: VrcApi.Outcome): String {
        if (outcome.error.isNotBlank()) {
            lastError = outcome.error
            noticeText = ""
            scheduleUiSync()
            return outcome.error
        }
        if (outcome.twoFactorMethods.isNotEmpty()) {
            pendingTwoFactor = true
            twoFactorMethods = outcome.twoFactorMethods
            note = "请输入两步验证码"
            lastError = ""
            scheduleUiSync()
            return ""
        }
        val user = outcome.user
        if (user != null) {
            handleLoggedIn(user)
            return ""
        }
        lastError = "登录响应异常"
        scheduleUiSync()
        return lastError
    }

    private fun handleLoggedIn(user: JsonObject) {
        loggedIn = true
        pendingTwoFactor = false
        twoFactorMethods = emptyList()
        val profile = parseUserProfile(user)
        userProfile = profile
        accountId = profile.id
        accountName = profile.displayName.ifBlank { accountId }
        lastError = ""
        noticeText = ""
        note = "已登录 VRChat"
        profileErrorNoted = false
        sessionSaved = sessionStore?.save(api?.cookieSnapshot().orEmpty()) == true
        if (!sessionSaved) Log.warn("未能保存会话 Cookie（下次启动需要重新登录）")
        pipeline?.start()
        adoptApiAvatar(profile.currentAvatar)
        startProfileRefresh()
        scheduleUiSync()
        val ctx = context ?: return
        ctx.scope.launch(ctx.dispatchers.io) {
            val error = refreshFriendsNow()
            if (error.isNotBlank()) {
                lastError = error
                scheduleUiSync()
            }
        }
    }

    private fun effectiveAvatarId(): String = currentAvatarId.ifBlank { apiAvatarId }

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

    /** API 的 currentAvatar 只在当前模型为空或仍是上一次 API 值时采用，避免覆盖更新的 OSC 事件。 */
    private fun adoptApiAvatar(apiAvatar: String) {
        if (apiAvatar.isBlank() || apiAvatar == apiAvatarId) return
        val previous = apiAvatarId
        apiAvatarId = apiAvatar
        if (currentAvatarId.isNotBlank() && currentAvatarId != previous) return
        val ctx = context ?: return
        ctx.scope.launch(ctx.dispatchers.io) {
            if (currentAvatarId.isBlank() || currentAvatarId == previous) {
                handleAvatarChanged(apiAvatar, source = "api")
            }
        }
    }

    /** 定期刷新当前用户资料与 API 侧 currentAvatar；失败只记录一次日志，不打断会话。 */
    private fun startProfileRefresh() {
        val ctx = context ?: return
        profileJob?.cancel()
        profileJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (ctx.scope.isActive) {
                delay(PROFILE_REFRESH_INTERVAL_MS)
                if (!loggedIn) break
                val outcome = runCatching { api?.fetchCurrentUser() }.getOrNull() ?: continue
                if (outcome.error.isNotBlank()) {
                    if (!profileErrorNoted) {
                        profileErrorNoted = true
                        Log.warn("刷新当前用户资料失败：${outcome.error}")
                    }
                    continue
                }
                if (!loggedIn) break
                profileErrorNoted = false
                val user = outcome.user ?: continue
                val profile = parseUserProfile(user)
                userProfile = profile
                accountId = profile.id.ifBlank { accountId }
                accountName = profile.displayName.ifBlank { accountName }
                adoptApiAvatar(profile.currentAvatar)
                scheduleUiSync()
            }
        }
    }

    /** 轮盘注册表：内置项 + 下游插件注册项；排序稳定（内置按预设顺序，动态按 order 与 key）。 */
    private fun registryItemsLocked(): List<WheelRegistryItem> {
        val muteLabel = if (micMuted) "麦克风已关闭" else "麦克风已开启"
        val muteDesc = if (micMuted) "点击开启" else "点击关闭"
        val muteIcon = if (micMuted) "bi-mic-mute" else "bi-mic"
        val builtins = listOf(
            WheelRegistryItem(
                id = "vrc-panel.mute",
                label = muteLabel,
                description = muteDesc,
                icon = muteIcon,
                action = "toggle-mute",
                arg = "",
                defaultVisible = true,
                order = 0,
            ),
            WheelRegistryItem(
                id = "vrc-panel.main-menu",
                label = "主菜单",
                description = "打开 VR 主菜单",
                icon = "bi-grid",
                action = "open-main-menu",
                arg = "",
                defaultVisible = true,
                order = 1,
            ),
            WheelRegistryItem(
                id = "vrc-panel.social",
                label = "社交",
                description = "好友与在线位置",
                icon = "bi-people",
                action = "open-route",
                arg = "vrc-panel/main?tab=friends",
                defaultVisible = true,
                order = 2,
            ),
            WheelRegistryItem(
                id = "vrc-translate.open",
                label = "实时翻译",
                description = "翻译：已关闭",
                icon = "bi-translate",
                action = WHEEL_ENTRY_ACTION,
                arg = "vrc-translate.toggle",
                defaultVisible = true,
                order = 3,
                hasSubmenu = true,
            ),
            WheelRegistryItem(
                id = "vrc-vrcft.open",
                label = "面捕设置",
                description = "面捕：关",
                icon = "bi-emoji-smile",
                action = WHEEL_ENTRY_ACTION,
                arg = "vrc-vrcft.toggle",
                defaultVisible = true,
                order = 4,
            ),
            WheelRegistryItem(
                id = "vrc-panel.outfit",
                label = "服装设置",
                description = "模型换装预设",
                icon = "bi-bag",
                action = "open-route",
                arg = "vrc-panel/main?tab=outfits",
                defaultVisible = true,
                order = 5,
            ),
        )
        val dynamic = wheelEntries.values
            .sortedWith(compareBy<VrcPanelWheelEntry>({ it.order }, { it.key }))
            .map { entry ->
                WheelRegistryItem(
                    id = entry.key,
                    label = entry.label,
                    description = entry.description,
                    icon = entry.icon.ifBlank { "bi-grid" },
                    action = WHEEL_ENTRY_ACTION,
                    arg = entry.key,
                    defaultVisible = false,
                    order = entry.order,
                )
            }
        return (builtins + dynamic).map { item ->
            val menu = wheelMenus[item.id]
            if (menu == null) {
                item
            } else {
                item.copy(
                    label = menu.label.ifBlank { item.label },
                    description = menu.description.ifBlank { item.description },
                    icon = menu.icon.ifBlank { item.icon },
                    hasSubmenu = item.hasSubmenu || menu.children.isNotEmpty(),
                )
            }
        }
    }

    private fun chosenWheelItemsLocked(): List<WheelRegistryItem> {
        val registry = registryItemsLocked().associateBy { it.id }
        val defaultItems = registry.values.filter { it.defaultVisible }.sortedBy { it.order }
        val configured = settings.wheelLayout.mapNotNull { registry[it] }
        return (configured.ifEmpty { defaultItems }).distinctBy { it.id }.take(VRCP_WHEEL_SLOT_COUNT)
    }

    /** 按用户排布（空列表 = 默认可见项自动排布）生成 8 个根扇区槽位。 */
    private fun buildWheelSlotsLocked(chosen: List<WheelRegistryItem>): List<EngineApi.WheelSlot> {
        val slots = MutableList(VRCP_WHEEL_SLOT_COUNT) { EngineApi.WheelSlot() }
        chosen.forEachIndexed { index, item ->
            slots[index] = EngineApi.WheelSlot(
                id = item.id,
                label = item.label,
                description = item.description,
                icon = settings.wheelIcons[item.id]?.trim().orEmpty().ifBlank { item.icon },
                action = item.action,
                arg = item.arg,
                kind = item.kind,
                hasSubmenu = item.hasSubmenu || wheelMenus[item.id]?.children?.isNotEmpty() == true,
            )
        }
        return slots
    }

    private fun buildWheelChildrenLocked(chosen: List<WheelRegistryItem>): List<EngineApi.WheelChild> {
        val result = ArrayList<EngineApi.WheelChild>()
        chosen.forEachIndexed { index, item ->
            val menu = wheelMenus[item.id] ?: return@forEachIndexed
            for (child in menu.children) {
                if (result.size >= VRCP_WHEEL_CHILD_MAX) break
                val offset = child.offset.coerceIn(-8, 8)
                result += EngineApi.WheelChild(
                    parentSlot = index,
                    offset = offset,
                    kind = child.kind.coerceIn(0, 1),
                    id = "${item.id}#$offset",
                    label = clipUtf8(child.label.trim(), 60),
                    description = clipUtf8(child.description.trim(), 120),
                    icon = clipUtf8(child.icon.trim(), 120),
                    action = clipUtf8(child.action.trim().ifBlank { WHEEL_ENTRY_ACTION }, 60),
                    arg = clipUtf8(child.arg.trim(), 120),
                )
            }
        }
        return result
    }

    private fun pushWheelItemsLocked() {
        val chosen = chosenWheelItemsLocked()
        engine?.setWheelSlots(buildWheelSlotsLocked(chosen))
        engine?.setWheelChildren(buildWheelChildrenLocked(chosen))
    }

    private suspend fun pushWheelItems() {
        if (xrUiHost != null) {
            syncXrWheelDeclaration()
            return
        }
        wheelMutex.withLock { pushWheelItemsLocked() }
    }

    /** 把 VRC Panel 自己的轮盘槽位同步到 keel-xr 系统轮盘；声明不变时不重复提交。 */
    private suspend fun syncXrWheelDeclaration() {
        val host = xrUiHost ?: return
        val declaration = xrWheelDeclaration()
        val signature = declaration.toString()
        if (signature == xrWheelSignature) return
        val error = runCatching { host.updateWheelDeclaration(declaration) }
            .getOrElse { it.message ?: "更新轮盘声明失败" }
        if (error.isBlank()) {
            xrWheelSignature = signature
            xrWheelErrorNoted = false
        } else if (!xrWheelErrorNoted) {
            xrWheelErrorNoted = true
            Log.warn("更新轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    private fun xrWheelDeclaration(): WheelDeclaration {
        val visible = settings.wheelEnabled
        val muteTitle = if (micMuted) "麦克风已关闭" else "麦克风已开启"
        return WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-panel.mute",
                    title = muteTitle,
                    sector = WheelSector.LEFT,
                    iconId = xrWheelIcon("vrc-panel.mute", if (micMuted) "mute" else "mic"),
                    order = 0,
                    visible = visible,
                    action = "toggle-mute",
                ),
                WheelSlot(
                    id = "vrc-panel.main-menu",
                    title = "主菜单",
                    iconId = xrWheelIcon("vrc-panel.main-menu", "window"),
                    order = 10,
                    visible = visible,
                    action = "open-main-menu",
                    children = listOf(
                        WheelSlot(
                            id = "vrc-panel.window",
                            title = "设置",
                            iconId = xrWheelIcon("vrc-panel.main-menu", "window"),
                            order = 0,
                            action = "open-window",
                        ),
                    ),
                ),
                WheelSlot(
                    id = "vrc-panel.social",
                    title = "社交",
                    iconId = xrWheelIcon("vrc-panel.social", "default"),
                    order = 20,
                    visible = visible,
                    action = "open-route",
                    payload = "vrc-panel/main?tab=friends",
                    children = listOf(
                        WheelSlot(
                            id = "vrc-panel.social.friends",
                            title = "好友位置",
                            iconId = xrWheelIcon("vrc-panel.social", "default"),
                            order = 0,
                            action = "open-route",
                            payload = "vrc-panel/main?tab=friends",
                        ),
                    ),
                ),
                WheelSlot(
                    id = "vrc-panel.outfit",
                    title = "服装设置",
                    iconId = xrWheelIcon("vrc-panel.outfit", "default"),
                    order = 30,
                    visible = visible,
                    action = "open-route",
                    payload = "vrc-panel/main?tab=outfits",
                ),
            ),
        )
    }

    /** 旧设置里的图标名（bootstrap 图标/TGA 路径）映射到系统轮盘的内置矢量图标 id。 */
    private fun xrWheelIcon(slotId: String, fallback: String): String {
        val raw = settings.wheelIcons[slotId]?.trim().orEmpty().lowercase()
        if (raw.isEmpty()) return fallback
        return when {
            raw.contains("mute") -> "mute"
            raw.contains("mic") -> "mic"
            raw.contains("speaker") || raw.contains("audio") -> "speaker"
            raw.contains("refresh") || raw.contains("reset") -> "reset"
            raw.contains("grid") || raw.contains("window") -> "window"
            else -> fallback
        }
    }

    private fun scheduleWheelItemsPush() {
        val ctx = context ?: return
        ctx.scope.launch(ctx.dispatchers.io) { pushWheelItems() }
    }

    private fun clipUtf8(text: String, maxBytes: Int): String {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return text
        var end = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val pair = ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()
            val byteCount = when {
                pair -> 4
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                else -> 3
            }
            if (end + byteCount > maxBytes) break
            end += byteCount
            index += if (pair) 2 else 1
        }
        return text.substring(0, index)
    }

    private suspend fun refreshFriendsNow(): String {
        if (!loggedIn) return "请先在桌面控制面板登录 VRChat"
        val service = friendService ?: return "好友服务尚未就绪"
        return refreshMutex.withLock {
            val error = service.refresh()
            if (error.isNotBlank()) lastError = error else lastError = ""
            noticeText = if (error.isBlank()) "好友位置已刷新" else ""
            scheduleUiSync()
            error
        }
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

    private suspend fun bootstrap() {
        val client = api ?: return
        val configError = client.checkConfig()
        if (configError.isBlank()) {
            apiReachable = true
            note = "VRChat API 可访问，等待登录"
            Log.info("VRChat 公共接口可访问")
        } else {
            apiReachable = false
            note = "无法连接 VRChat API：$configError"
            Log.warn("VRChat 公共接口检查失败：$configError")
        }
        val store = sessionStore
        val cookies = store?.load()
        if (!cookies.isNullOrEmpty()) {
            client.restoreCookies(cookies)
            val outcome = try {
                client.fetchCurrentUser()
            } catch (e: Throwable) {
                VrcApi.Outcome(error = e.message ?: "自动登录失败")
            }
            if (outcome.user != null) {
                handleLoggedIn(outcome.user)
                return
            }
            if (outcome.error.contains("401")) {
                client.clearCookies()
                store?.clear()
                sessionSaved = false
                note = "会话已过期，请重新登录"
            } else if (outcome.error.isNotBlank()) {
                note = outcome.error
            }
        }
        scheduleUiSync()
    }

    private fun startEngine() {
        if (engineDllPath.isBlank()) {
            overlayError = "缺少原生引擎资源"
            return
        }
        val api = engine ?: EngineApi.load(engineDllPath)
        if (api == null) {
            overlayError = "加载 vrcp_engine.dll 失败：$engineDllPath"
            Log.warn(overlayError)
            scheduleUiSync()
            return
        }
        engine = api
        api.bindActions()
        val desktopMode = settings.runtimeMode.equals("desktop", ignoreCase = true)
        val openvrDll = if (desktopMode) resolveMockOpenVrDll() else ""
        if (desktopMode && openvrDll.isBlank()) {
            overlayError = "桌面调试模式需要 ovr-mock-plugin（未找到 mock openvr_api.dll）"
            Log.warn(overlayError)
            scheduleUiSync()
            // ovr-mock-plugin 可能比 vrc-panel 后启用：有限次重试等待它物化 mock DLL
            if (mockRetryAttempts < 8) {
                mockRetryAttempts += 1
                val ctx = context
                if (ctx != null) {
                    ctx.scope.launch(ctx.dispatchers.io) {
                        delay(1000)
                        if (!api.isRunning() && settings.runtimeMode.equals("desktop", ignoreCase = true)) {
                            startEngine()
                        }
                    }
                }
            }
            return
        }
        // keel-xr-ui 宿主接管系统轮盘时关闭原生叠加轮盘，避免同进程出现两套轮盘
        val engineSettings = if (xrUiHost != null) settings.copy(wheelEnabled = false) else settings
        val code = api.start(engineSettings, dataDir, uiDir, openvrDll)
        if (code == 0) {
            api.setWheelBoundaryStrength(settings.wheelBoundaryStrength.coerceIn(1, 20).toDouble())
            mockRetryAttempts = 0
            overlayError = ""
            toastReady = false
            if (desktopMode) {
                Log.info("桌面调试模拟器悬浮窗已启动（ovr-mock）")
            } else {
                Log.info("SteamVR 悬浮窗已启动")
            }
            scheduleWheelItemsPush()
            scheduleUiSync()
            return
        }
        overlayError = api.lastError().ifBlank { "启动 OpenVR 悬浮窗失败（code=$code）" }
        Log.warn("启动 OpenVR 悬浮窗失败：$overlayError")
        scheduleUiSync()
    }

    /** 桌面调试模式的 mock 运行时路径：环境变量优先，其次同数据根下的 ovr-mock 插件目录。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun resolveMockOpenVrDll(): String {
        val fromEnv = getenv("KEEL_OVR_MOCK_DLL")?.toKString().orEmpty().trim()
        if (fromEnv.isNotBlank() && fileExists(fromEnv)) return fromEnv
        val trimmed = dataDir.trimEnd('\\', '/')
        val separator = trimmed.lastIndexOfAny(charArrayOf('\\', '/'))
        if (separator > 0) {
            val dataRoot = trimmed.substring(0, separator)
            val candidate = "$dataRoot\\ovr-mock\\openvr_api.dll"
            if (fileExists(candidate)) return candidate
        }
        val local = "$dataDir\\..\\ovr-mock\\openvr_api.dll"
        return if (fileExists(local)) local else ""
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun fileExists(path: String): Boolean = memScoped {
        val attributes = platform.windows.GetFileAttributesW(path.wcstr.ptr)
        attributes != 0xFFFFFFFFu
    }

    private fun startOsc() {
        osc?.start()
        scheduleUiSync()
    }

    private fun startOscRelay() {
        val ctx = context ?: return
        stopOscRelay()
        val channel = Channel<ByteArray>(capacity = 16)
        oscRelayChannel = channel
        oscRelayJob = ctx.scope.launch(ctx.dispatchers.io) {
            for (frame in channel) {
                val packets = VrcPanelOscRelay.decode(frame)
                if (packets.isEmpty()) continue
                val service = osc ?: continue
                if (!service.sendRawPackets(packets)) {
                    Log.warn("OSC 原始包转发失败：${service.lastError.ifBlank { "未知错误" }}")
                }
            }
        }
    }

    private fun stopOscRelay() {
        oscRelayJob?.cancel()
        oscRelayJob = null
        oscRelayChannel?.close()
        oscRelayChannel = null
    }

    // ---- keel-xr-ui 桌面主页面与 VR 独立窗口 ----

    /** 创建桌面主页面与 VR 窗口两个运行时，并启动单线程 UI 循环统一处理输入、动作与帧提交。 */
    private fun startXrUiLoop(ctx: PluginContext) {
        val desktop = VrcPanelDesktopScreen(
            onAction = { action, arg -> uiEvents.trySend(UiEvent.Action(action, arg)) },
            onInvalidate = { desktopRuntime?.invalidate() },
        )
        val desktopUi = UiRuntime(vrcPanelXrTheme(), desktop)
        desktopUi.resize(DESKTOP_DEFAULT_WIDTH, DESKTOP_DEFAULT_HEIGHT)
        desktopRuntime = desktopUi
        desktopScreen = desktop
        desktopRegistered = false
        desktopFrameRevision = 0
        desktopSubmittedRevision = -1
        desktopLookupTicks = 0
        desktopLookupAttempts = 0
        desktopErrorNoted = false

        val vr = VrcPanelVrScreen(
            onAction = { action, arg ->
                val routed = if (action.startsWith("vr.")) action else "vr.$action"
                uiEvents.trySend(UiEvent.Action(routed, arg))
            },
            onInvalidate = { vrRuntime?.invalidate() },
        )
        val vrUi = UiRuntime(vrcPanelXrTheme(), vr)
        vrUi.resize(VR_WINDOW_CONTENT_WIDTH, VR_WINDOW_CONTENT_HEIGHT)
        vrRuntime = vrUi
        vrScreen = vr
        vrWindowReady = false
        vrWindowClosed = false
        vrWindowInitialized = false
        vrOpenRequested = false
        vrFrameRevision = 0
        vrSubmittedRevision = -1
        vrErrorNoted = false
        vrUiAvailable = true

        xrUiJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                runCatching { xrUiLoopTick(ctx) }.onFailure { Log.warn("XR 界面同步失败：${it.message}") }
                withTimeoutOrNull(UI_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    runCatching { handleUiEvent(ctx, event) }.onFailure { Log.warn("处理 XR 界面事件失败：${it.message}") }
                }
            }
        }
    }

    private suspend fun xrUiLoopTick(ctx: PluginContext) {
        val snapshot = buildSnapshot()
        val outfit = readOutfitState()
        val registry = currentWheelRegistryItems()
        syncDesktopPage(ctx, snapshot, outfit, registry)
        syncVrWindow(ctx)
    }

    private suspend fun syncDesktopPage(
        ctx: PluginContext,
        snapshot: VrcPanelSnapshot,
        outfit: OutfitStateDto,
        registry: List<VrcPanelWheelRegistry.Item>,
    ) {
        val runtime = desktopRuntime ?: return
        val screen = desktopScreen ?: return
        if (desktopHost == null && desktopLookupAttempts < MAX_DESKTOP_LOOKUPS) {
            if (desktopLookupTicks <= 0) {
                desktopLookupTicks = DESKTOP_LOOKUP_INTERVAL_TICKS
                desktopLookupAttempts += 1
                val found = runCatching { ctx.onWorker { ctx.keelXrDesktopPluginOrNull } }.getOrNull()
                if (found != null) {
                    desktopHost = found
                    Log.info("已接入 keel-xr-desktop 桌面主面板宿主")
                }
            } else {
                desktopLookupTicks -= 1
            }
        }
        val host = desktopHost ?: return
        var dirty = false
        if (screen.updateState(snapshot, outfit, registry)) dirty = true
        if (screen.updateSettings(settings)) dirty = true
        if (!desktopRegistered) {
            val error = runCatching {
                host.registerDesktopPage(
                    DesktopPageDeclaration(
                        key = DESKTOP_PAGE_KEY,
                        title = "VRC Panel",
                        iconId = "user",
                        order = 10,
                        ownerPluginId = PLUGIN_ID,
                    ),
                )
            }.getOrElse { it.message ?: "注册桌面页面失败" }
            if (error.isNotBlank()) {
                if (!desktopErrorNoted) {
                    desktopErrorNoted = true
                    Log.warn("注册 VRC Panel 桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            Log.info("VRC Panel 桌面页面已注册：$DESKTOP_PAGE_KEY")
            dirty = true
        }
        if (dirty) runtime.invalidate()
        submitDesktopFrameIfChanged(ctx, runtime)
    }

    private fun submitDesktopFrameIfChanged(ctx: PluginContext, runtime: UiRuntime) {
        val list = runtime.displayList()
        if (runtime.revision == desktopSubmittedRevision) return
        desktopFrameRevision += 1
        val frame = DesktopHostProtocol.encodeDesktopFrame(
            WindowFramePayload(
                key = DESKTOP_PAGE_KEY,
                revision = desktopFrameRevision,
                displayList = DisplayListCodec.encode(list),
            ),
        )
        val posted = runCatching {
            ctx.server.messenger.post(
                Message(
                    target = DesktopHostProtocol.HOST_PLUGIN_ID,
                    channel = DesktopHostProtocol.CHANNEL_DESKTOP_FRAME,
                    payload = frame,
                ),
            )
            true
        }.getOrElse {
            Log.warn("提交 VRC Panel 桌面页面帧失败：${it.message}")
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    private suspend fun syncVrWindow(ctx: PluginContext) {
        val host = xrUiHost ?: return
        val runtime = vrRuntime ?: return
        val screen = vrScreen ?: return
        if (!vrWindowInitialized) {
            // 启动时不自动弹出 VR 悬浮窗，由轮盘/桌面入口打开；几何由宿主按 key 持久化恢复
            vrWindowInitialized = true
            vrWindowClosed = true
            Log.info("VRC Panel VR 窗口默认关闭，等待轮盘/桌面打开：$VR_WINDOW_KEY")
        }
        if (!vrWindowReady) {
            if (vrWindowClosed && !vrOpenRequested) return
            val declaration = WindowDeclaration(
                key = VR_WINDOW_KEY,
                title = "VRC Panel",
                background = WindowBackground.OPAQUE,
                aspect = WindowAspect.FREE,
                logicalSizePx = WindowSize(
                    VR_WINDOW_CONTENT_WIDTH,
                    VR_WINDOW_CONTENT_HEIGHT + WindowChromeMetrics.titleHeight,
                ),
                widthMetersAtDpi1 = 1.4375f,
                capabilities = WindowCapabilities(
                    resizable = true,
                    dpiAdjustable = true,
                    movable = true,
                    closable = true,
                    gizmoEnabled = true,
                ),
                ownerPluginId = PLUGIN_ID,
            )
            val error = runCatching { host.registerWindow(declaration) }
                .getOrElse { it.message ?: "注册 VRC Panel 窗口失败" }
            if (error.isNotBlank()) {
                if (!vrErrorNoted) {
                    vrErrorNoted = true
                    Log.warn("注册 VRC Panel VR 窗口失败：$error")
                }
                return
            }
            vrWindowReady = true
            vrWindowClosed = false
            vrOpenRequested = false
            vrSubmittedRevision = -1
            vrErrorNoted = false
            Log.info("VRC Panel VR 窗口已注册：$VR_WINDOW_KEY")
        }
        val data = cachedVrData
        val tab = screen.tab
        val matches = data != null && data.page == tab
        val changed = screen.update(
            account = data?.account ?: "",
            status = data?.status ?: "正在加载…",
            summary = data?.summary ?: "",
            notice = data?.notice ?: "",
            footer = data?.footer ?: "",
            loading = !matches || data?.loading == true,
            emptyTitle = data?.emptyTitle ?: "",
            emptyDesc = data?.emptyDesc ?: "",
            rows = if (matches) data.rows else emptyList(),
        )
        if (changed) runtime.invalidate()
        submitVrFrameIfChanged(ctx, runtime)
    }

    private fun submitVrFrameIfChanged(ctx: PluginContext, runtime: UiRuntime) {
        val list = runtime.displayList()
        if (runtime.revision == vrSubmittedRevision) return
        vrFrameRevision += 1
        val frame = XrHostProtocol.encodeWindowFrame(
            WindowFramePayload(
                key = VR_WINDOW_KEY,
                revision = vrFrameRevision,
                displayList = DisplayListCodec.encode(list),
            ),
        )
        val posted = runCatching {
            ctx.server.messenger.post(
                Message(
                    target = XrHostProtocol.HOST_PLUGIN_ID,
                    channel = XrHostProtocol.CHANNEL_WINDOW_FRAME,
                    payload = frame,
                ),
            )
            true
        }.getOrElse {
            Log.warn("提交 VRC Panel VR 窗口帧失败：${it.message}")
            false
        }
        if (posted) vrSubmittedRevision = runtime.revision
    }

    private suspend fun handleUiEvent(ctx: PluginContext, event: UiEvent) {
        when (event) {
            is UiEvent.DesktopInput -> handleDesktopInput(event.event)
            is UiEvent.DesktopPage -> handleDesktopPageEvent(event.event)
            is UiEvent.Window -> handleWindowEvent(event.event)
            is UiEvent.WindowInput -> handleWindowInput(event.event)
            is UiEvent.Action -> handleUiAction(ctx, event.action, event.arg)
        }
    }

    private fun handleWindowInput(event: WindowInputEvent) {
        val runtime = vrRuntime ?: return
        val surfaceW = runtime.viewportWidth + WindowChromeMetrics.dpiColumnWidth
        val surfaceH = runtime.viewportHeight + WindowChromeMetrics.titleHeight + WindowChromeMetrics.stripHeight
        val x = event.x * surfaceW
        val y = event.y * surfaceH - WindowChromeMetrics.titleHeight
        when (event.type) {
            WindowInputType.POINTER_MOVE -> runtime.onPointerMove(x, y)
            WindowInputType.POINTER_DOWN -> runtime.onPointerDown(x, y, event.button)
            WindowInputType.POINTER_UP -> runtime.onPointerUp(x, y, event.button)
            WindowInputType.WHEEL -> runtime.onWheel(x, y, event.wheelDelta)
            WindowInputType.KEY_CHAR -> runtime.onKeyChar(event.codepoint)
            WindowInputType.KEY_BACKSPACE -> runtime.onKeyBackspace()
            WindowInputType.KEY_ENTER -> runtime.onKeyEnter()
            WindowInputType.KEY_CLOSE -> runtime.onKeyClose()
        }
    }

    private fun handleWindowEvent(event: WindowEvent) {
        if (event.type == WindowEventType.CLOSED) {
            vrWindowReady = false
            vrWindowClosed = true
            vrOpenRequested = false
            Log.info("VRC Panel VR 窗口已由用户关闭（位置与大小已持久化）")
        } else {
            val runtime = vrRuntime
            val width = event.state.logicalSize.widthDp
            val height = event.state.logicalSize.heightDp - WindowChromeMetrics.titleHeight
            if (runtime != null && width > 1f && height > 1f &&
                (runtime.viewportWidth != width || runtime.viewportHeight != height)
            ) {
                runtime.resize(width, height)
                runtime.invalidate()
            }
            Log.info("VRC Panel VR 窗口状态：${event.type} visible=${event.state.visible}")
        }
    }

    private fun handleDesktopInput(event: DesktopInputEvent) {
        val runtime = desktopRuntime ?: return
        val width = if (event.widthDp > 0f) event.widthDp else runtime.viewportWidth
        val height = if (event.heightDp > 0f) event.heightDp else runtime.viewportHeight
        if (event.type != DesktopInputType.RESIZE &&
            (width != runtime.viewportWidth || height != runtime.viewportHeight)
        ) {
            runtime.resize(width, height)
        }
        when (event.type) {
            DesktopInputType.RESIZE -> runtime.resize(width, height)
            DesktopInputType.POINTER_MOVE -> runtime.onPointerMove(event.x * width, event.y * height)
            DesktopInputType.POINTER_DOWN -> runtime.onPointerDown(event.x * width, event.y * height, event.button)
            DesktopInputType.POINTER_UP -> runtime.onPointerUp(event.x * width, event.y * height, event.button)
            DesktopInputType.WHEEL -> runtime.onWheel(event.x * width, event.y * height, event.wheelDelta)
            DesktopInputType.KEY_CHAR -> runtime.onKeyChar(event.codepoint)
            DesktopInputType.KEY_BACKSPACE -> runtime.onKeyBackspace()
            DesktopInputType.KEY_ENTER -> runtime.onKeyEnter()
            DesktopInputType.KEY_ESCAPE -> runtime.onKeyEscape()
            DesktopInputType.FOCUS, DesktopInputType.BLUR, DesktopInputType.FILE_DROP -> Unit
        }
    }

    private fun handleDesktopPageEvent(event: DesktopPageEvent) {
        val runtime = desktopRuntime ?: return
        when (event.type) {
            DesktopPageEventType.SELECTED -> {
                if (event.widthDp > 0f && event.heightDp > 0f) runtime.resize(event.widthDp, event.heightDp)
                runtime.invalidate()
                Log.info("VRC Panel 桌面页面已选中（${event.widthDp.toInt()}x${event.heightDp.toInt()}dp）")
            }
            DesktopPageEventType.HIDDEN -> Unit
            DesktopPageEventType.CLOSED -> Log.info("桌面主面板已关闭（保留页面状态）")
        }
    }

    private suspend fun handleUiAction(ctx: PluginContext, action: String, arg: String) {
        val screen = desktopScreen
        when (action) {
            "login" -> if (screen != null) runDesktopAction(screen) {
                val error = service.login(LoginRequest(username = screen.username.trim(), password = screen.password))
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "verify" -> if (screen != null) runDesktopAction(screen) {
                val error = service.verifyTwoFactor(
                    TwoFactorRequest(code = screen.twoFactorCode, method = screen.twoFactorMethod),
                )
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "logout" -> if (screen != null) runDesktopAction(screen) {
                val error = service.logout()
                if (error.isBlank()) screen.clearCredentials()
                error
            }
            "refresh" -> {
                if (screen != null) {
                    runDesktopAction(screen) { service.refresh() }
                } else {
                    val error = runCatching { service.refresh() }.getOrElse { it.message ?: "刷新失败" }
                    if (error.isNotBlank()) Log.warn("刷新好友位置失败：$error")
                }
                if (page == "friends") vrScreen?.setTab("friends")
                vrRuntime?.invalidate()
                scheduleUiSync()
            }
            "vr.refresh" -> {
                val error = runCatching { service.refresh() }.getOrElse { it.message ?: "刷新失败" }
                if (error.isNotBlank()) Log.warn("刷新好友位置失败：$error")
                if (page == "friends") vrScreen?.setTab("friends")
                vrRuntime?.invalidate()
                scheduleUiSync()
            }
            "console" -> if (screen != null) runDesktopAction(screen) { service.openConsole() }
            "save-preset" -> if (screen != null) {
                runDesktopAction(screen) {
                    val error = service.savePreset(SavePresetRequest(name = arg.trim()))
                    if (error.isBlank()) screen.presetName = ""
                    error
                }
            }
            "vr.save-preset" -> {
                val error = runCatching { service.savePreset(SavePresetRequest(name = arg.trim())) }
                    .getOrElse { it.message ?: "保存预设失败" }
                if (error.isNotBlank()) Log.warn("保存换装预设失败：$error")
                scheduleUiSync()
                vrRuntime?.invalidate()
            }
            "apply-preset" -> if (screen != null) runDesktopAction(screen) {
                service.applyPreset(PresetRef(arg))
            }
            "vr.apply-preset" -> {
                val error = runCatching { service.applyPreset(PresetRef(arg)) }
                    .getOrElse { it.message ?: "应用预设失败" }
                if (error.isNotBlank()) Log.warn("应用换装预设失败：$error")
                scheduleUiSync()
                vrRuntime?.invalidate()
            }
            "delete-preset" -> if (screen != null) runDesktopAction(screen) {
                service.deletePreset(PresetRef(arg))
            }
            "vr.delete-preset" -> {
                val error = runCatching { service.deletePreset(PresetRef(arg)) }
                    .getOrElse { it.message ?: "删除预设失败" }
                if (error.isNotBlank()) Log.warn("删除换装预设失败：$error")
                scheduleUiSync()
                vrRuntime?.invalidate()
            }
            "save-settings" -> if (screen != null) runDesktopAction(screen) {
                val next = screen.buildSettingsFromDraft()
                service.saveSettings(next)
                screen.updateSettings(settings)
                ""
            }
            "open-window" -> requestOpenVrWindow(arg.ifBlank { null })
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
                    requestOpenVrWindow(tab)
                } else {
                    Log.warn("轮盘路由目标不是本插件：$arg")
                }
            }
            "vr.switch-tab", "switch-tab" -> {
                val target = if (arg == "outfits") "outfits" else "friends"
                page = target
                vrScreen?.setTab(target)
                vrRuntime?.invalidate()
                scheduleUiSync()
            }
        }
    }

    private suspend fun runDesktopAction(screen: VrcPanelDesktopScreen, block: suspend () -> String) {
        if (screen.busy) return
        screen.busy = true
        screen.setMessage(null)
        desktopRuntime?.invalidate()
        val error = runCatching { block() }.getOrElse { it.message ?: "操作失败" }
        screen.busy = false
        screen.setMessage(error.takeIf { it.isNotBlank() })
        desktopRuntime?.invalidate()
    }

    private fun requestOpenVrWindow(tab: String?) {
        val screen = vrScreen
        if (screen == null) {
            Log.warn("打开 VRC Panel VR 窗口失败：页面尚未初始化")
            return
        }
        if (!tab.isNullOrBlank()) {
            val target = if (tab == "outfits") "outfits" else "friends"
            screen.setTab(target)
            page = target
            scheduleUiSync()
        }
        if (xrUiHost == null) {
            Log.warn("打开 VRC Panel VR 窗口失败：未检测到 keel-xr-ui 宿主")
            return
        }
        vrOpenRequested = true
        vrWindowClosed = false
        vrRuntime?.invalidate()
        Log.info("请求打开 VRC Panel VR 窗口（内页：${screen.tab}）")
    }

    private fun scheduleUiSync() {
        val ctx = context ?: return
        uiSyncJob?.cancel()
        uiSyncJob = ctx.scope.launch(ctx.dispatchers.compute) {
            delay(120)
            updateNativeUi()
        }
    }

    private suspend fun updateNativeUi() {
        val outfitMode = page == "outfits"
        val service = friendService
        val outfit = outfitService
        val rows = if (outfitMode) {
            runCatching { outfit?.buildRows() ?: emptyList() }.getOrElse { emptyList() }
        } else {
            runCatching { service?.buildRows() ?: emptyList() }.getOrElse { emptyList() }
        }
        val online = if (outfitMode) 0 else (runCatching { service?.onlineCount() }.getOrNull() ?: 0)
        val loading = !outfitMode && service?.loading == true
        val oscStatus = buildOscNote()
        oscNote = oscStatus
        val accountText = when {
            loggedIn -> accountName.ifBlank { accountId }.ifBlank { "已登录" }
            pendingTwoFactor -> "等待两步验证"
            else -> "未登录"
        }
        val statusText = if (outfitMode) {
            when {
                outfit == null -> "换装服务尚未就绪"
                outfit.avatarId.isBlank() -> "换装预设 · 等待 VRChat 发送 /avatar/change（需在游戏内开启 OSC）"
                else -> "换装预设 · 当前模型：${outfit.avatarName}（${outfit.paramCount} 个参数）"
            }
        } else {
            when {
                pendingTwoFactor -> "VRChat 需要两步验证，请在桌面控制面板输入验证码"
                loggedIn -> if (pipeline?.connected == true) {
                    "已连接 VRChat API 与实时事件"
                } else {
                    "已登录 VRChat API，实时事件重连中"
                }
                apiReachable -> "VRChat API 可访问 · 请在桌面控制面板登录"
                note.isNotBlank() -> note
                else -> "未登录 VRChat"
            }
        }
        val summaryText = if (outfitMode) "${rows.size} 个预设" else if (loggedIn) {
            "在线 $online · 实例 ${service?.instanceCount ?: 0}"
        } else {
            ""
        }
        val emptyTitle = if (outfitMode) "还没有换装预设" else "暂无在线好友位置"
        val emptyDesc = if (outfitMode) {
            "在 VRChat 中调整好穿着后，点击上方「保存当前穿着」生成预设；之后可一键应用。"
        } else {
            "在桌面控制面板登录 VRChat 后，点击右上角「刷新」。"
        }
        val noticeTextNow = buildNotice()
        val modeLabel = if (settings.runtimeMode.equals("desktop", ignoreCase = true)) {
            "桌面调试模拟器（ovr-mock）"
        } else {
            "SteamVR 悬浮窗"
        }
        val footerText = "$modeLabel · $oscStatus · 由 vrcp_engine.dll 渲染"
        cachedVrData = VrCachedData(
            page = page,
            account = accountText,
            status = statusText,
            summary = summaryText,
            notice = noticeTextNow,
            footer = footerText,
            loading = loading,
            emptyTitle = emptyTitle,
            emptyDesc = emptyDesc,
            rows = rows,
        )
        val api = engine ?: return
        uiMutex.withLock {
            if (!api.isRunning()) return@withLock
            api.setAccount(accountText)
            api.setStatus(statusText)
            api.setSummary(summaryText)
            api.setEmptyHint(emptyTitle, emptyDesc)
            api.setNotice(noticeTextNow)
            api.setFooter(footerText)
            api.setLoading(loading)
            api.setInstances(rows)
        }
    }

    private fun buildNotice(): String = when {
        lastError.isNotBlank() -> lastError
        noticeText.isNotBlank() -> noticeText
        else -> ""
    }

    private fun proxyString(): String {
        val port = settings.proxyPort
        if (port !in 1..65535) return ""
        val host = settings.proxyHost.trim().ifBlank { "127.0.0.1" }
        return "$host:$port"
    }

    private fun buildOscNote(): String {
        val service = osc ?: return ""
        if (!service.listening) {
            return service.lastError.ifBlank { "未启动" }
        }
        val base = "OSC 监听 127.0.0.1:${settings.oscListenPort} · 目标 ${settings.oscHost}:${settings.oscPort}"
        val query = service.oscQueryNote()
        val withQuery = if (query.isBlank()) base else "$base · $query"
        return if (oscParamCount >= 0) "$withQuery · 当前模型参数 $oscParamCount 个" else withQuery
    }

    private suspend fun dispatchSurfaceEvent(event: SurfaceEvent) {
        val ctx = context ?: return
        val owner = event.key.substringBefore('.', event.key)
        if (owner.isBlank() || owner == event.key) {
            Log.warn("surface 事件缺少插件命名空间前缀：${event.key}")
            return
        }
        val payload = json.encodeToString(
            OverlaySurfaceEvent(
                type = event.type,
                key = event.key,
                action = event.action,
                arg = event.arg,
                x = event.x,
                y = event.y,
                state = event.state,
            ),
        ).encodeToByteArray()
        runCatching {
            ctx.server.messenger.post(
                Message(target = owner, channel = "vrc-panel/overlay-event", payload = payload),
            )
        }.onFailure { Log.warn("转发 surface 事件到 $owner 失败：${it.message}") }
    }

    private suspend fun handleNativeAction(item: NativeAction) {
        Log.info("悬浮窗动作：${item.action}")
        when (item.action) {
            "refresh" -> {
                if (page == "outfits") {
                    page = "friends"
                    scheduleUiSync()
                }
                val error = refreshFriendsNow()
                if (error.isNotBlank()) {
                    lastError = error
                    scheduleUiSync()
                }
            }
            "join" -> handleJoin(item.arg)
            "request-invite" -> handleRequestInvite(item.arg)
            "show-friends" -> switchPage("friends")
            "show-outfits" -> switchPage("outfits")
            "open-main-menu" -> openMainMenu()
            "open-route" -> openWheelRoute(item.arg)
            "toggle-translate" -> dispatchWheelEntry("vrc-translate.toggle")
            "toggle-vrcft" -> dispatchWheelEntry("vrc-vrcft.toggle")
            "translate-cycle-remote" -> dispatchWheelEntry("vrc-translate.remote-language")
            "translate-cycle-output" -> dispatchWheelEntry("vrc-translate.output-language")
            "save-preset" -> {
                savePresetNow("")
            }
            "toggle-mute" -> {
                toggleMute()
            }
            "apply-preset-index" -> {
                applyPresetByIndex(item.arg)
            }
            "apply-preset" -> {
                applyPresetNow(item.arg)
            }
            "delete-preset" -> {
                deletePresetNow(item.arg)
            }
            WHEEL_ENTRY_ACTION -> {
                dispatchWheelEntry(item.arg)
            }
        }
    }

    /** 把轮盘扩展项/子项的选择转发给所属插件（Messenger channel `vrc-panel/wheel-event`）。 */
    private suspend fun dispatchWheelEntry(key: String) {
        val entry = wheelMutex.withLock { wheelEntries[key] }
        val owner = key.substringBefore('.')
        if (owner.isBlank() || owner == key) {
            Log.warn("轮盘项缺少插件前缀：$key")
            return
        }
        val payload = json.encodeToString(
            VrcPanelWheelEvent.serializer(),
            VrcPanelWheelEvent(key = key, action = entry?.action ?: "invoke", arg = entry?.arg.orEmpty()),
        ).encodeToByteArray()
        runCatching {
            context?.server?.messenger?.post(
                Message(target = owner, channel = WHEEL_EVENT_CHANNEL, payload = payload),
            )
        }.onFailure { Log.warn("转发轮盘事件到 $owner 失败：${it.message}") }
        Log.info("轮盘子项：${entry?.label ?: key} → $owner")
    }

    /** 轮盘「主菜单」：宿主存在时打开 VRC Panel 独立 VR 窗口；缺失时回退旧 Dashboard/WebView 链路。 */
    private fun openMainMenu() {
        if (xrUiHost != null && vrUiAvailable) {
            uiEvents.trySend(UiEvent.Action("open-window", ""))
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
        if (xrUiHost != null && vrUiAvailable) {
            if (pluginId == PLUGIN_ID) {
                uiEvents.trySend(UiEvent.Action("open-window", tab.orEmpty()))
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
        val api = engine ?: return
        val code = api.showDashboard()
        if (code != 0) {
            Log.warn("请求显示 SteamVR 主面板失败：${api.lastError().ifBlank { "code=$code" }}")
        }
    }

    /** 经 Messenger 驱动 keel-plugin-webview 壳切到指定页面（不重载 iframe）。 */
    private fun navigateWebView(pluginId: String, pageId: String) {
        val ctx = context ?: return
        val payload = buildJsonObject {
            put("type", "navigate")
            put("pluginId", pluginId)
            put("pageId", pageId)
            put("params", "")
        }.toString().encodeToByteArray()
        ctx.scope.launch(ctx.dispatchers.io) {
            runCatching {
                ctx.server.messenger.post(Message(target = WEBVIEW_ID, channel = WEBVIEW_COMMAND_CHANNEL, payload = payload))
            }.onFailure { Log.warn("通知 WebView 切换页面失败：${it.message}") }
        }
    }

    private fun switchPage(target: String) {
        page = target
        lastError = ""
        noticeText = ""
        scheduleUiSync()
    }

    private suspend fun savePresetNow(name: String): String {
        val service = outfitService ?: return "换装服务尚未就绪"
        val error = service.saveCurrent(name)
        if (error.isBlank()) {
            lastError = ""
            noticeText = service.lastNote
        } else {
            lastError = error
            noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    /** 轮盘右方向：通过 VRChat OSC `/input/Voice` 脉冲切换静音。 */
    private suspend fun toggleMute() {
        val service = osc
        if (service == null) {
            lastError = "OSC 服务尚未就绪"
            noticeText = ""
            scheduleUiSync()
            return
        }
        if (service.toggleMute()) {
            micMuted = !micMuted
            lastError = ""
            noticeText = if (micMuted) "麦克风已关闭" else "麦克风已开启"
            Log.info("OSC 静音切换已发送：/input/Voice → ${if (micMuted) "静音" else "开启"}")
            pushWheelItems()
            showToast(noticeText)
        } else {
            lastError = "OSC 静音切换发送失败：${service.lastError.ifBlank { "请确认游戏内已开启 OSC" }}"
            noticeText = ""
            Log.warn("OSC 静音切换发送失败：${service.lastError}")
            showToast(lastError)
        }
        scheduleUiSync()
    }

    /** 轮盘「预设 N」：取当前模型第 index 个预设并应用。 */
    private suspend fun applyPresetByIndex(rawIndex: String): String {
        val index = rawIndex.toIntOrNull() ?: return "无效的预设序号"
        val service = outfitService ?: return "换装服务尚未就绪"
        val presetId = service.presetIdByIndex(index)
        if (presetId == null) {
            lastError = "当前模型没有第 ${index + 1} 个预设"
            noticeText = ""
            scheduleUiSync()
            return lastError
        }
        return applyPresetNow(presetId)
    }

    private suspend fun applyPresetNow(presetId: String): String {
        val service = outfitService ?: return "换装服务尚未就绪"
        val error = service.applyPreset(presetId)
        if (error.isBlank()) {
            lastError = ""
            noticeText = service.lastNote
            val osc = osc
            if (osc != null && osc.receivedCount == 0) {
                Log.warn("已发送预设 OSC，但尚未收到 VRChat 回显（请确认游戏内已开启 OSC）")
            }
        } else {
            lastError = error
            noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    private suspend fun deletePresetNow(presetId: String): String {
        val service = outfitService ?: return "换装服务尚未就绪"
        val error = service.deletePreset(presetId)
        if (error.isBlank()) {
            lastError = ""
            noticeText = service.lastNote
        } else {
            lastError = error
            noticeText = ""
        }
        scheduleUiSync()
        return error
    }

    private suspend fun handleJoin(location: String) {
        if (!loggedIn) {
            lastError = "请先在桌面控制面板登录 VRChat"
            scheduleUiSync()
            return
        }
        val trimmed = location.trim()
        if (trimmed.isBlank() || trimmed == "private" || trimmed == "traveling" || trimmed == "active") {
            noticeText = when (trimmed) {
                "private" -> "私人房间需要房主邀请，可点击「求邀」"
                "traveling" -> "好友正在切换世界，请稍后刷新"
                "active" -> "好友尚未进入世界，无法直接加入"
                else -> "无效的实例地址"
            }
            lastError = ""
            scheduleUiSync()
            return
        }
        val url = "vrchat://launch?ref=vrc.panel&id=$trimmed"
        if (openExternalUrl(url)) {
            noticeText = "已调用 vrchat:// 深链请求加入"
            lastError = ""
            scheduleUiSync()
            return
        }
        val error = api?.inviteMyself(trimmed).orEmpty()
        if (error.isBlank()) {
            noticeText = "深链不可用，已向自己发送邀请，请在游戏内接受"
            lastError = ""
        } else {
            lastError = "加入失败：$error"
            noticeText = ""
        }
        scheduleUiSync()
    }

    private suspend fun handleRequestInvite(userId: String) {
        if (!loggedIn) {
            lastError = "请先在桌面控制面板登录 VRChat"
            scheduleUiSync()
            return
        }
        if (userId.isBlank()) {
            noticeText = "该实例没有可请求邀请的好友"
            lastError = ""
            scheduleUiSync()
            return
        }
        val error = api?.requestInvite(userId).orEmpty()
        if (error.isBlank()) {
            noticeText = "已向好友发送请求邀请"
            lastError = ""
        } else {
            lastError = "请求邀请失败：$error"
            noticeText = ""
        }
        scheduleUiSync()
    }

    private suspend fun handleAvatarChanged(avatarId: String, source: String = "osc") {
        currentAvatarId = avatarId
        avatarSource = source
        if (source == "osc") {
            Log.info("OSC 收到 /avatar/change：$avatarId")
        } else {
            Log.info("API 同步当前模型：$avatarId")
        }
        val service = outfitService
        if (service == null) {
            oscNote = "OSC 收到 /avatar/change $avatarId"
            scheduleUiSync()
            return
        }
        val userId = accountId
        val profile = getenv("USERPROFILE")?.toKString().orEmpty()
        val path = if (userId.isNotBlank() && profile.isNotBlank()) {
            "$profile\\AppData\\LocalLow\\VRChat\\VRChat\\OSC\\$userId\\Avatars\\$avatarId.json"
        } else {
            ""
        }
        val text = if (path.isNotBlank()) WinFile.readBytes(path)?.decodeToString() else null
        val note = service.loadAvatar(avatarId, text)
        oscParamCount = service.paramCount
        Log.info("OSC $note")
        val replay = service.autoReplay()
        if (replay.isNotBlank()) {
            noticeText = replay
            lastError = ""
            Log.info("OSC $replay")
        } else if (text == null) {
            noticeText = "未找到当前模型参数配置：请确认游戏内已开启 OSC"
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
            Log.warn("保存设置失败：${it.message}")
        }
        scheduleWheelItemsPush()
    }

    @OptIn(ExperimentalForeignApi::class)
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

    companion object {
        const val SECTION = "vrcpanel"
        const val PLUGIN_ID = "vrc-panel"
        const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_ENTRY_ACTION = "wheel-entry"
        private const val TOAST_KEY = "vrc-panel.toast"
        private val TOAST_RML = """
            <rml>
            <head>
                <title>VRC Panel Toast</title>
                <!--STYLE-->
            </head>
            <body data-model="surface">
                <div class="toast">
                    <div class="toast-text">{{ title }}</div>
                </div>
            </body>
            </rml>
        """.trimIndent()
        private val TOAST_RCSS = """
            body {
                margin: 0;
                padding: 0;
                width: 100%;
                height: 100%;
                font-family: vrcpanel-ui;
                background-color: transparent;
            }
            .toast {
                position: absolute;
                left: 28dp;
                right: 28dp;
                top: 14dp;
                bottom: 14dp;
                border-radius: 28dp;
                background-color: rgba(45, 27, 58, 224);
                display: flex;
                align-items: center;
                justify-content: center;
            }
            .toast-text {
                font-size: 26dp;
                color: #fff9fd;
                text-align: center;
            }
        """.trimIndent()
        private const val WHEEL_EXTENSION_LIMIT = 8
        private const val WEBVIEW_ID = "webview"
        private const val WEBVIEW_COMMAND_CHANNEL = "webview.command"
        private const val PROFILE_REFRESH_INTERVAL_MS = 30_000L
        private const val DESKTOP_PAGE_KEY = "vrc-panel/main"
        private const val VR_WINDOW_KEY = "vrc-panel.main"
        private const val UI_LOOP_INTERVAL_MS = 150L
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 10
        private const val MAX_DESKTOP_LOOKUPS = 40
        private const val VR_WINDOW_CONTENT_WIDTH = 960f
        private const val VR_WINDOW_CONTENT_HEIGHT = 600f

        val PAGE = UiPage(
            id = "main",
            title = "VRC Panel",
            order = 30,
            entry = "index.html",
        )
    }
}
