package moe.lolosia.vrcpanel.xr

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.DesktopInputEvent
import moe.lolosia.keelxr.api.DesktopInputType
import moe.lolosia.keelxr.api.DesktopPageDeclaration
import moe.lolosia.keelxr.api.DesktopPageEvent
import moe.lolosia.keelxr.api.DesktopPageEventType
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
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.friend.FriendService
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.outfit.OutfitService
import moe.lolosia.vrcpanel.state.VrcPanelState

/**
 * 桌面主页面与 VR 独立窗口的运行时宿主（keel-xr-desktop / keel-xr-ui）。
 * 单线程 UI 循环统一处理输入、页面事件、动作转发、帧提交，并同步旧原生 RML 界面快照。
 */
internal class VrcPanelXrUi(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    private val settingsProvider: () -> VrcPanelSettings,
    private val engineProvider: () -> EngineApi?,
    private val friendsProvider: () -> FriendService?,
    private val outfitProvider: () -> OutfitService?,
    private val pipelineConnectedProvider: () -> Boolean,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
    private val snapshotProvider: suspend () -> VrcPanelSnapshot,
    private val outfitStateProvider: suspend () -> OutfitStateDto,
    private val wheelRegistryProvider: suspend () -> List<VrcPanelWheelRegistry.Item>,
    private val oscNoteProvider: () -> String,
    private val onChanged: () -> Unit,
    private val onAction: suspend (String, String) -> Unit,
) {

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
        class Action(val action: String, val arg: String) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private val uiMutex = Mutex()
    private var xrUiJob: Job? = null
    private var uiSyncJob: Job? = null
    private var loopErrorSignature = ""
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

    val desktopScreenRef: VrcPanelDesktopScreen?
        get() = desktopScreen

    val useXrWindow: Boolean
        get() = xrHostProvider() != null && vrUiAvailable

    /** 创建桌面主页面与 VR 窗口两个运行时，并启动单线程 UI 循环统一处理输入、动作与帧提交。 */
    fun start() {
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
                try {
                    xrUiLoopTick()
                    loopErrorSignature = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logLoopFailure("XR 界面同步失败", e)
                }
                withTimeoutOrNull(UI_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    try {
                        handleUiEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logLoopFailure("处理 XR 界面事件失败", e)
                    }
                }
            }
        }
    }

    fun stop() {
        uiSyncJob?.cancel()
        uiSyncJob = null
        xrUiJob?.cancel()
        xrUiJob = null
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
        if (currentDesktopHost != null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销 VRC Panel 桌面页面失败：${it.message}") }
            }
        }
    }

    fun postDesktopInput(event: DesktopInputEvent) {
        uiEvents.trySend(UiEvent.DesktopInput(event))
    }

    fun postDesktopPage(event: DesktopPageEvent) {
        uiEvents.trySend(UiEvent.DesktopPage(event))
    }

    fun postWindow(event: WindowEvent) {
        uiEvents.trySend(UiEvent.Window(event))
    }

    fun postWindowInput(event: WindowInputEvent) {
        uiEvents.trySend(UiEvent.WindowInput(event))
    }

    fun setVrTab(tab: String) {
        vrScreen?.setTab(tab)
    }

    fun invalidateVr() {
        vrRuntime?.invalidate()
    }

    fun invalidateDesktop() {
        desktopRuntime?.invalidate()
    }

    /** 打开 VR 独立窗口并切到指定内页；页面尚未初始化或宿主缺席时只记录告警。 */
    fun requestOpenWindow(tab: String?) {
        val screen = vrScreen
        if (screen == null) {
            Log.warn("打开 VRC Panel VR 窗口失败：页面尚未初始化")
            return
        }
        if (!tab.isNullOrBlank()) {
            val target = if (tab == "outfits") "outfits" else "friends"
            screen.setTab(target)
            state.page = target
            scheduleSync()
        }
        if (xrHostProvider() == null) {
            Log.warn("打开 VRC Panel VR 窗口失败：未检测到 keel-xr-ui 宿主")
            return
        }
        vrOpenRequested = true
        vrWindowClosed = false
        vrRuntime?.invalidate()
        Log.info("请求打开 VRC Panel VR 窗口（内页：${screen.tab}）")
    }

    suspend fun runDesktopAction(label: String = "桌面操作", block: suspend () -> String) {
        val screen = desktopScreen ?: return
        if (screen.busy) return
        screen.busy = true
        screen.setMessage(null)
        desktopRuntime?.invalidate()
        val error = try {
            block()
        } catch (e: CancellationException) {
            screen.busy = false
            throw e
        } catch (e: Throwable) {
            Log.error("桌面操作失败（$label）", cause = e)
            e.message ?: "操作失败"
        }
        screen.busy = false
        screen.setMessage(error.takeIf { it.isNotBlank() })
        desktopRuntime?.invalidate()
    }

    /** 延迟 120ms 合并频繁触发，刷新旧原生 RML 界面与 VR 窗口缓存数据。 */
    fun scheduleSync() {
        uiSyncJob?.cancel()
        uiSyncJob = ctx.scope.launch(ctx.dispatchers.compute) {
            delay(120)
            updateNativeUi()
        }
    }

    private fun logLoopFailure(label: String, error: Throwable) {
        val signature = "$label|${error::class.simpleName}|${error.message}"
        if (signature == loopErrorSignature) return
        loopErrorSignature = signature
        Log.error(label, cause = error)
    }

    private suspend fun xrUiLoopTick() {
        val snapshot = snapshotProvider()
        val outfit = outfitStateProvider()
        val registry = wheelRegistryProvider()
        syncDesktopPage(snapshot, outfit, registry)
        syncVrWindow()
    }

    private suspend fun syncDesktopPage(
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
        val settings = settingsProvider()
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
        submitDesktopFrameIfChanged(runtime)
    }

    private fun submitDesktopFrameIfChanged(runtime: UiRuntime) {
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

    private suspend fun syncVrWindow() {
        val host = xrHostProvider() ?: return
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
        submitVrFrameIfChanged(runtime)
    }

    private fun submitVrFrameIfChanged(runtime: UiRuntime) {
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

    private suspend fun handleUiEvent(event: UiEvent) {
        when (event) {
            is UiEvent.DesktopInput -> handleDesktopInput(event.event)
            is UiEvent.DesktopPage -> handleDesktopPageEvent(event.event)
            is UiEvent.Window -> handleWindowEvent(event.event)
            is UiEvent.WindowInput -> handleWindowInput(event.event)
            is UiEvent.Action -> onAction(event.action, event.arg)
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
            WindowInputType.TEXT_INPUT -> runtime.insertText(event.text)
            WindowInputType.KEY_DELETE -> runtime.onKeyDelete()
            WindowInputType.KEY_TAB -> runtime.focusNextTextField()
            WindowInputType.KEY_ESCAPE -> runtime.onKeyEscape()
            WindowInputType.CARET_LEFT -> runtime.moveCaret(-1)
            WindowInputType.CARET_RIGHT -> runtime.moveCaret(1)
            WindowInputType.CARET_UP -> runtime.moveCaretVertical(-1)
            WindowInputType.CARET_DOWN -> runtime.moveCaretVertical(1)
            WindowInputType.KEY_HOME -> runtime.onKeyHome()
            WindowInputType.KEY_END -> runtime.onKeyEnd()
            WindowInputType.IME_COMPOSITION -> runtime.setImeComposition(event.text, event.codepoint)
            WindowInputType.IME_CLEAR_COMPOSITION -> runtime.clearImeComposition()
            WindowInputType.IME_COMMIT_TEXT -> runtime.commitImeText(event.text)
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
            DesktopInputType.KEY_DELETE -> runtime.onKeyDelete()
            DesktopInputType.KEY_LEFT -> runtime.moveCaret(-1)
            DesktopInputType.KEY_RIGHT -> runtime.moveCaret(1)
            DesktopInputType.KEY_UP -> runtime.moveCaretVertical(-1)
            DesktopInputType.KEY_DOWN -> runtime.moveCaretVertical(1)
            DesktopInputType.KEY_HOME -> runtime.onKeyHome()
            DesktopInputType.KEY_END -> runtime.onKeyEnd()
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

    private suspend fun updateNativeUi() {
        val outfitMode = state.page == "outfits"
        val friendService = friendsProvider()
        val outfit = outfitProvider()
        val rows = if (outfitMode) {
            runCatching { outfit?.buildRows() ?: emptyList<EngineApi.Row>() }
                .onFailure { Log.error("构建换装预设列表失败", cause = it) }
                .getOrElse { emptyList() }
        } else {
            runCatching { friendService?.buildRows() ?: emptyList<EngineApi.Row>() }
                .onFailure { Log.error("构建好友位置列表失败", cause = it) }
                .getOrElse { emptyList() }
        }
        val online = if (outfitMode) 0 else {
            runCatching { friendService?.onlineCount() }
                .onFailure { Log.error("读取在线好友数失败", cause = it) }
                .getOrNull() ?: 0
        }
        val loading = !outfitMode && friendService?.loading == true
        val oscStatus = oscNoteProvider()
        state.oscNote = oscStatus
        val accountText = when {
            state.loggedIn -> state.accountName.ifBlank { state.accountId }.ifBlank { "已登录" }
            state.pendingTwoFactor -> "等待两步验证"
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
                state.pendingTwoFactor -> "VRChat 需要两步验证，请在桌面控制面板输入验证码"
                state.loggedIn -> if (pipelineConnectedProvider()) {
                    "已连接 VRChat API 与实时事件"
                } else {
                    "已登录 VRChat API，实时事件重连中"
                }
                state.apiReachable -> "VRChat API 可访问 · 请在桌面控制面板登录"
                state.note.isNotBlank() -> state.note
                else -> "未登录 VRChat"
            }
        }
        val summaryText = if (outfitMode) "${rows.size} 个预设" else if (state.loggedIn) {
            "在线 $online · 实例 ${friendService?.instanceCount ?: 0}"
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
        val settings = settingsProvider()
        val modeLabel = if (settings.runtimeMode.equals("desktop", ignoreCase = true)) {
            "桌面调试模拟器（ovr-mock）"
        } else {
            "SteamVR 悬浮窗"
        }
        val footerText = "$modeLabel · $oscStatus · 由 vrcp_engine.dll 渲染"
        cachedVrData = VrCachedData(
            page = state.page,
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
        val api = engineProvider() ?: return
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
        state.lastError.isNotBlank() -> state.lastError
        state.noticeText.isNotBlank() -> state.noticeText
        else -> ""
    }

    companion object {
        private const val PLUGIN_ID = "vrc-panel"
        private const val DESKTOP_PAGE_KEY = "vrc-panel/main"
        private const val VR_WINDOW_KEY = "vrc-panel.main"
        private const val UI_LOOP_INTERVAL_MS = 150L
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 10
        private const val MAX_DESKTOP_LOOKUPS = 40
        private const val VR_WINDOW_CONTENT_WIDTH = 960f
        private const val VR_WINDOW_CONTENT_HEIGHT = 600f
    }
}
