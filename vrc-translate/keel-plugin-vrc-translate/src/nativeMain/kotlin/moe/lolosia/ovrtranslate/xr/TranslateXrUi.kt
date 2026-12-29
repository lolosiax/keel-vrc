package moe.lolosia.ovrtranslate.xr

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import moe.lolosia.keelxr.api.WindowFrame
import moe.lolosia.keelxr.api.WindowFramePayload
import moe.lolosia.keelxr.api.WindowInputEvent
import moe.lolosia.keelxr.api.WindowInputType
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrDesktopPlugin
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrDesktopPluginOrNull
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.TranslationSettings

/**
 * 翻译界面宿主：桌面主页面与 VR 字幕窗口两个运行时，单线程同步协程串行处理输入、动作、
 * 帧提交与设置防抖；字幕窗口优先走 keel-xr-ui 声明式窗口，回退逻辑由外部回调处理。
 */
internal class TranslateXrUi(
    private val ctx: PluginContext,
    private val settingsProvider: () -> TranslationSettings,
    private val stageSettings: (TranslationSettings) -> Unit,
    private val applySettings: (TranslationSettings) -> Unit,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
    private val snapshotProvider: () -> TranslationSnapshot,
    private val scalarsProvider: (TranslationSnapshot) -> Map<String, String>,
    private val overlaySync: suspend (TranslationSnapshot) -> Unit,
    private val wheelSync: suspend (Boolean) -> Unit,
    private val onAction: suspend (String) -> Unit,
) {

    /** 桌面输入/页面事件、窗口事件与页面动作统一排队，由 UI 同步协程单线程消费。 */
    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private var overlayJob: Job? = null
    private var loopErrorSignature = ""

    @Volatile
    private var xrUiWindowReady = false
    @Volatile
    private var xrUiVisible: Boolean? = null
    private var xrUiFrameRevision = 0
    private var xrUiErrorNoted = false
    private var xrUiRuntime: UiRuntime? = null
    private var xrUiScreen: TranslationSubtitleScreen? = null
    private var xrUiWindowClosed = false
    private var xrUiWindowInitialized = false
    private var xrUiOpenRequested = false
    private var lastPanelDeclaration: WindowDeclaration? = null

    private var settingsRuntime: UiRuntime? = null
    private var settingsWindowReady = false
    private var settingsWindowClosed = true
    private var settingsWindowInitialized = false
    private var settingsWindowDesiredVisible = false
    private var settingsWindowVisible: Boolean? = null
    private var settingsWindowErrorNoted = false
    private var settingsFrameRevision = 0
    private var settingsSubmittedRevision = -1

    private var desktopHost: KeelXrDesktopPlugin? = null
    private var desktopRuntime: UiRuntime? = null
    private var desktopScreen: TranslationDesktopScreen? = null
    private var desktopRegistered = false
    private var desktopFrameRevision = 0
    private var desktopSubmittedRevision = -1
    private var desktopLookupTicks = 0
    private var desktopLookupAttempts = 0
    private var desktopErrorNoted = false

    private var pendingApplySettings: TranslationSettings? = null
    private var pendingApplyTicks = 0

    val isWindowClosed: Boolean
        get() = xrUiWindowClosed

    val isWindowReady: Boolean
        get() = xrUiWindowReady

    /** 翻译面板当前是否实际显示（已注册、未被关闭且可见）。 */
    val isPanelShown: Boolean
        get() = xrUiWindowReady && !xrUiWindowClosed && xrUiVisible != false

    /** 设置面板当前是否实际显示。 */
    val isSettingsShown: Boolean
        get() = settingsWindowReady && !settingsWindowClosed && settingsWindowVisible == true

    val desktopScreenRef: TranslationDesktopScreen?
        get() = desktopScreen

    fun invalidateDesktop() {
        desktopRuntime?.invalidate()
    }

    fun start() {
        val xrUi = xrHostProvider()
        if (xrUi != null) {
            val runtime = UiRuntime(translateXrTheme(), TranslationSubtitleScreen())
            runtime.resize(XR_UI_CONTENT_WIDTH, XR_UI_CONTENT_HEIGHT)
            runtime.setBackgroundOverride(UiColor.Transparent)
            xrUiRuntime = runtime
            xrUiScreen = runtime.screen as TranslationSubtitleScreen
            Log.info("已接入 keel-xr-ui 宿主：翻译字幕将使用声明式窗口")
        } else {
            Log.info("未检测到 keel-xr-ui 宿主：翻译字幕回退 vrc-panel 通用 surface")
        }
        val screen = TranslationDesktopScreen(
            onSettingsChange = { next -> handleScreenSettings(next) },
            onAction = { action -> uiEvents.trySend(UiEvent.Action(action)) },
            onInvalidate = {
                desktopRuntime?.invalidate()
                settingsRuntime?.invalidate()
            },
        )
        val desktopUi = UiRuntime(translateXrTheme(), screen)
        desktopUi.resize(DESKTOP_DEFAULT_WIDTH, DESKTOP_DEFAULT_HEIGHT)
        desktopRuntime = desktopUi
        desktopScreen = screen
        desktopRegistered = false
        desktopLookupTicks = 0
        desktopLookupAttempts = 0
        desktopSubmittedRevision = -1
        val settingsUi = UiRuntime(translateXrTheme(), screen)
        settingsUi.resize(XR_SETTINGS_CONTENT_WIDTH, XR_SETTINGS_CONTENT_HEIGHT)
        settingsRuntime = settingsUi
        settingsWindowReady = false
        settingsWindowClosed = true
        settingsWindowInitialized = false
        settingsWindowDesiredVisible = false
        settingsWindowVisible = null
        settingsWindowErrorNoted = false
        settingsFrameRevision = 0
        settingsSubmittedRevision = -1
        lastPanelDeclaration = null

        overlayJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                try {
                    uiLoopTick()
                    loopErrorSignature = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logLoopFailure("同步翻译界面失败", e)
                }
                withTimeoutOrNull(UI_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    try {
                        handleUiEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logLoopFailure("处理翻译界面事件失败", e)
                    }
                }
            }
        }
    }

    fun stop() {
        overlayJob?.cancel()
        overlayJob = null
        xrUiWindowReady = false
        xrUiVisible = null
        xrUiWindowClosed = false
        xrUiWindowInitialized = false
        xrUiOpenRequested = false
        lastPanelDeclaration = null
        xrUiRuntime = null
        xrUiScreen = null
        settingsRuntime = null
        settingsWindowReady = false
        settingsWindowClosed = true
        settingsWindowInitialized = false
        settingsWindowDesiredVisible = false
        settingsWindowVisible = null
        settingsWindowErrorNoted = false
        settingsFrameRevision = 0
        settingsSubmittedRevision = -1
        pendingApplySettings = null
        val currentDesktopHost = desktopHost
        desktopHost = null
        desktopRuntime = null
        desktopScreen = null
        desktopRegistered = false
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销翻译桌面页面失败：${it.message}") }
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

    fun postAction(action: String) {
        uiEvents.trySend(UiEvent.Action(action))
    }

    /** 更新并持久化翻译面板显隐设置（overlayEnabled），同时刷新两个设置视图。 */
    private fun stageOverlayEnabled(enabled: Boolean) {
        val current = settingsProvider()
        if (current.overlayEnabled == enabled) return
        val next = current.copy(overlayEnabled = enabled)
        stageSettings(next)
        desktopScreen?.updateSettings(next)
        pendingApplySettings = next
        pendingApplyTicks = 1
        desktopRuntime?.invalidate()
        settingsRuntime?.invalidate()
    }

    private fun handleScreenSettings(next: TranslationSettings) {
        val reopening = !settingsProvider().overlayEnabled && next.overlayEnabled
        stageSettings(next)
        if (reopening && xrHostProvider() != null && xrUiWindowClosed) {
            xrUiOpenRequested = true
            xrUiWindowClosed = false
        }
        pendingApplySettings = next
        pendingApplyTicks = 2
    }

    fun requestReopenWindow() {
        if (xrHostProvider() == null) {
            desktopScreen?.message = "未检测到 keel-xr-ui 宿主"
            desktopRuntime?.invalidate()
            settingsRuntime?.invalidate()
            return
        }
        xrUiOpenRequested = true
        xrUiWindowClosed = false
        stageOverlayEnabled(true)
        desktopRuntime?.invalidate()
        settingsRuntime?.invalidate()
    }

    /** 轮盘「翻译面板」子项：切换翻译面板显隐并持久化到 overlayEnabled。 */
    fun togglePanelVisible(): Boolean {
        val show = !isPanelShown
        if (show) {
            requestReopenWindow()
            return true
        }
        xrUiOpenRequested = false
        stageOverlayEnabled(false)
        desktopRuntime?.invalidate()
        settingsRuntime?.invalidate()
        return false
    }

    /** 轮盘「设置」子项：显示/隐藏独立设置面板窗口（与翻译面板互不干扰）。 */
    fun toggleSettingsWindow(): Boolean {
        if (xrHostProvider() == null) {
            desktopScreen?.message = "未检测到 keel-xr-ui 宿主"
            desktopRuntime?.invalidate()
            settingsRuntime?.invalidate()
            return false
        }
        val show = !isSettingsShown
        settingsWindowDesiredVisible = show
        if (show) settingsWindowClosed = false
        desktopRuntime?.invalidate()
        settingsRuntime?.invalidate()
        return show
    }

    private fun logLoopFailure(label: String, error: Throwable) {
        val signature = "$label|${error::class.simpleName}|${error.message}"
        if (signature == loopErrorSignature) return
        loopErrorSignature = signature
        Log.error(label, cause = error)
    }

    private fun flushPendingSettings() {
        val pending = pendingApplySettings ?: return
        pendingApplyTicks -= 1
        if (pendingApplyTicks > 0) return
        pendingApplySettings = null
        runCatching { applySettings(pending) }
            .onFailure { Log.error("应用翻译设置失败", cause = it) }
        desktopRuntime?.invalidate()
        settingsRuntime?.invalidate()
    }

    private suspend fun uiLoopTick() {
        flushPendingSettings()
        val snapshot = snapshotProvider()
        // 桌面与 VR 设置面板共用同一页面状态，先刷新页面再提交各宿主帧
        syncDesktopPage(snapshot)
        // 上游 keel-xr-ui 宿主存在时，字幕窗口改走声明式 UI（KXDL 内容帧）；否则保持旧 overlay surface
        if (xrHostProvider() != null) {
            syncXrUiWindow(snapshot)
            syncSettingsWindow()
        } else {
            overlaySync(snapshot)
        }
        wheelSync(snapshot.running)
    }

    private suspend fun handleUiEvent(event: UiEvent) {
        when (event) {
            is UiEvent.DesktopInput -> handleDesktopInput(event.event)
            is UiEvent.DesktopPage -> handleDesktopPageEvent(event.event)
            is UiEvent.Window -> handleWindowEvent(event.event)
            is UiEvent.WindowInput -> handleWindowInput(event.event)
            is UiEvent.Action -> onAction(event.action)
        }
    }

    private fun handleWindowInput(event: WindowInputEvent) {
        val runtime = if (event.key == SETTINGS_WINDOW_KEY) settingsRuntime else xrUiRuntime
        runtime ?: return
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
        if (event.key == SETTINGS_WINDOW_KEY) {
            handleSettingsWindowEvent(event)
            return
        }
        if (event.type == WindowEventType.CLOSED) {
            xrUiWindowReady = false
            xrUiWindowClosed = true
            xrUiOpenRequested = false
            xrUiVisible = null
            stageOverlayEnabled(false)
            Log.info("翻译面板已由用户关闭（位置与大小已持久化）")
        } else {
            val runtime = xrUiRuntime
            val width = event.state.logicalSize.widthDp
            val height = event.state.logicalSize.heightDp - WindowChromeMetrics.titleHeight
            if (runtime != null && width > 1f && height > 1f &&
                (runtime.viewportWidth != width || runtime.viewportHeight != height)
            ) {
                runtime.resize(width, height)
                runtime.invalidate()
            }
            Log.info("翻译面板状态：${event.type} visible=${event.state.visible}")
        }
    }

    private fun handleSettingsWindowEvent(event: WindowEvent) {
        if (event.type == WindowEventType.CLOSED) {
            settingsWindowReady = false
            settingsWindowClosed = true
            settingsWindowDesiredVisible = false
            settingsWindowVisible = null
            settingsSubmittedRevision = -1
            Log.info("翻译设置窗口已由用户关闭（位置与大小已持久化）")
            return
        }
        val runtime = settingsRuntime
        val width = event.state.logicalSize.widthDp
        val height = event.state.logicalSize.heightDp - WindowChromeMetrics.titleHeight
        if (runtime != null && width > 1f && height > 1f &&
            (runtime.viewportWidth != width || runtime.viewportHeight != height)
        ) {
            runtime.resize(width, height)
            runtime.invalidate()
        }
        Log.info("翻译设置窗口状态：${event.type} visible=${event.state.visible}")
    }

    private fun handleDesktopInput(event: DesktopInputEvent) {
        val runtime = desktopRuntime ?: return
        val width = if (event.widthDp > 0f) event.widthDp else runtime.viewportWidth
        val height = if (event.heightDp > 0f) event.heightDp else runtime.viewportHeight
        if (event.type != DesktopInputType.RESIZE && (width != runtime.viewportWidth || height != runtime.viewportHeight)) {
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
                Log.info("翻译桌面页面已选中（${event.widthDp.toInt()}x${event.heightDp.toInt()}dp）")
            }
            DesktopPageEventType.HIDDEN -> Unit
            DesktopPageEventType.CLOSED -> Log.info("桌面主面板已关闭（保留页面状态）")
        }
    }

    /** 翻译面板声明：主题/背景不透明度/只读（隐藏控件并禁用移动缩放）均只由翻译设置控制。 */
    private fun panelWindowDeclaration(settings: TranslationSettings): WindowDeclaration {
        val readOnly = settings.panelReadOnly
        return WindowDeclaration(
            key = SURFACE_KEY,
            title = "OVR Translate",
            background = WindowBackground.OPAQUE,
            frame = if (readOnly) WindowFrame.NONE else WindowFrame.BASELINE,
            aspect = WindowAspect.FREE,
            logicalSizePx = WindowSize(XR_UI_CONTENT_WIDTH, XR_UI_CONTENT_HEIGHT + WindowChromeMetrics.titleHeight),
            widthMetersAtDpi1 = 1.375f,
            capabilities = if (readOnly) {
                WindowCapabilities(
                    resizable = false,
                    dpiAdjustable = false,
                    movable = false,
                    closable = false,
                    gizmoEnabled = false,
                )
            } else {
                WindowCapabilities()
            },
            ownerPluginId = PLUGIN_ID,
            themeId = settings.panelThemeId,
            backgroundOpacity = settings.panelBackgroundOpacity.coerceIn(0f, 1f),
        )
    }

    /** 把字幕状态同步到 keel-xr-ui 外部窗口：首次注册窗口，内容变化时经 Messenger 提交 KXDL 帧。 */
    private suspend fun syncXrUiWindow(snapshot: TranslationSnapshot) {
        val host = xrHostProvider() ?: return
        val runtime = xrUiRuntime ?: return
        val screen = xrUiScreen ?: return
        if (!xrUiWindowInitialized) {
            // 启动时不自动弹出翻译面板，由轮盘/设置入口打开；几何由宿主按 key 持久化恢复
            xrUiWindowInitialized = true
            xrUiWindowClosed = true
            stageOverlayEnabled(false)
            Log.info("翻译面板默认关闭，等待轮盘/设置打开：$SURFACE_KEY")
        }
        if (!xrUiWindowReady) {
            if (xrUiWindowClosed && !xrUiOpenRequested) return
            val declaration = panelWindowDeclaration(settingsProvider())
            val error = try {
                host.registerWindow(declaration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("注册翻译面板窗口异常", cause = e)
                e.message ?: "注册 keel-xr-ui 窗口失败"
            }
            if (error.isNotBlank()) {
                if (!xrUiErrorNoted) {
                    xrUiErrorNoted = true
                    Log.error("注册翻译面板到 keel-xr-ui 失败：$error")
                }
                return
            }
            xrUiWindowReady = true
            xrUiWindowClosed = false
            xrUiOpenRequested = false
            xrUiVisible = null
            xrUiErrorNoted = false
            lastPanelDeclaration = declaration
            Log.info("翻译面板已注册到 keel-xr-ui：$SURFACE_KEY")
        }
        val settings = settingsProvider()
        val declaration = panelWindowDeclaration(settings)
        if (lastPanelDeclaration != declaration) {
            val error = try {
                host.updateWindow(declaration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("更新翻译面板窗口声明异常", cause = e)
                e.message ?: "更新 keel-xr-ui 窗口失败"
            }
            if (error.isBlank()) {
                lastPanelDeclaration = declaration
            } else if (!xrUiErrorNoted) {
                xrUiErrorNoted = true
                Log.error("更新翻译面板窗口声明失败：$error")
            }
        }
        val visible = settings.overlayEnabled
        if (xrUiVisible != visible) {
            val error = try {
                host.setWindowVisible(SURFACE_KEY, visible)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("切换翻译面板显隐异常", cause = e)
                e.message ?: "切换翻译面板显隐失败"
            }
            if (error.isBlank()) {
                xrUiVisible = visible
            } else if (!xrUiErrorNoted) {
                xrUiErrorNoted = true
                Log.error("切换翻译面板显隐失败：$error")
            }
        }
        val panelTheme = translatePanelTheme(settings.panelThemeId, settings.panelBackgroundOpacity)
        val themeChanged = runtime.theme.colors != panelTheme.colors
        if (themeChanged) runtime.setTheme(panelTheme.colors)
        val scalars = scalarsProvider(snapshot)
        val changed = screen.update(
            status = scalars["status"].orEmpty(),
            original = scalars["original"].orEmpty(),
            translated = scalars["translated"].orEmpty(),
            previous = scalars["previous"].orEmpty(),
            error = scalars["error"].orEmpty(),
            note = scalars["note"].orEmpty(),
            hasContent = scalars["translated"].isNullOrBlank().not(),
            hasPrevious = scalars["previous"].isNullOrBlank().not(),
            hasError = scalars["error"].isNullOrBlank().not(),
        )
        if (!changed && !themeChanged) return
        runtime.invalidate()
        val bytes = DisplayListCodec.encode(runtime.displayList())
        xrUiFrameRevision += 1
        val frame = XrHostProtocol.encodeWindowFrame(
            WindowFramePayload(
                key = SURFACE_KEY,
                revision = xrUiFrameRevision,
                displayList = bytes,
            ),
        )
        runCatching {
            ctx.server.messenger.post(
                Message(
                    target = XrHostProtocol.HOST_PLUGIN_ID,
                    channel = XrHostProtocol.CHANNEL_WINDOW_FRAME,
                    payload = frame,
                ),
            )
        }.onFailure { Log.error("提交翻译面板内容帧失败", cause = it) }
    }

    /** 独立翻译设置面板窗口：按需注册、显示/隐藏，并提交设置页面的 KXDL 帧。 */
    private suspend fun syncSettingsWindow() {
        val host = xrHostProvider() ?: return
        val runtime = settingsRuntime ?: return
        if (!settingsWindowInitialized) {
            settingsWindowInitialized = true
            settingsWindowClosed = true
            settingsWindowDesiredVisible = false
            settingsWindowVisible = null
            settingsSubmittedRevision = -1
            Log.info("翻译设置窗口默认关闭，等待轮盘打开：$SETTINGS_WINDOW_KEY")
        }
        if (!settingsWindowReady) {
            if (!settingsWindowDesiredVisible) return
            val declaration = WindowDeclaration(
                key = SETTINGS_WINDOW_KEY,
                title = "翻译设置",
                background = WindowBackground.OPAQUE,
                aspect = WindowAspect.FREE,
                logicalSizePx = WindowSize(
                    XR_SETTINGS_CONTENT_WIDTH,
                    XR_SETTINGS_CONTENT_HEIGHT + WindowChromeMetrics.titleHeight,
                ),
                widthMetersAtDpi1 = 1.4375f,
                capabilities = WindowCapabilities(),
                ownerPluginId = PLUGIN_ID,
            )
            val error = try {
                host.registerWindow(declaration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("注册翻译设置窗口异常", cause = e)
                e.message ?: "注册 keel-xr-ui 窗口失败"
            }
            if (error.isNotBlank()) {
                if (!settingsWindowErrorNoted) {
                    settingsWindowErrorNoted = true
                    Log.error("注册翻译设置窗口到 keel-xr-ui 失败：$error")
                }
                return
            }
            settingsWindowReady = true
            settingsWindowClosed = false
            settingsWindowVisible = null
            settingsWindowErrorNoted = false
            settingsSubmittedRevision = -1
            Log.info("翻译设置窗口已注册到 keel-xr-ui：$SETTINGS_WINDOW_KEY")
        }
        if (settingsWindowVisible != settingsWindowDesiredVisible) {
            val error = try {
                host.setWindowVisible(SETTINGS_WINDOW_KEY, settingsWindowDesiredVisible)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("切换翻译设置窗口显隐异常", cause = e)
                e.message ?: "切换翻译设置窗口显隐失败"
            }
            if (error.isBlank()) {
                settingsWindowVisible = settingsWindowDesiredVisible
            } else if (!settingsWindowErrorNoted) {
                settingsWindowErrorNoted = true
                Log.error("切换翻译设置窗口显隐失败：$error")
            }
        }
        submitSettingsFrameIfChanged(runtime)
    }

    private fun submitSettingsFrameIfChanged(runtime: UiRuntime) {
        val list = runtime.displayList()
        if (runtime.revision == settingsSubmittedRevision) return
        settingsFrameRevision += 1
        val frame = XrHostProtocol.encodeWindowFrame(
            WindowFramePayload(
                key = SETTINGS_WINDOW_KEY,
                revision = settingsFrameRevision,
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
            Log.error("提交翻译设置窗口帧失败", cause = it)
            false
        }
        if (posted) settingsSubmittedRevision = runtime.revision
    }

    /** 把翻译页面同步到桌面主面板宿主：登记页面、刷新快照/设置，内容变化时提交 KXDL 帧。 */
    private suspend fun syncDesktopPage(snapshot: TranslationSnapshot) {
        val runtime = desktopRuntime ?: return
        val screen = desktopScreen ?: return
        var dirty = false
        if (screen.updateSnapshot(snapshot)) dirty = true
        if (screen.updateSettings(settingsProvider())) dirty = true
        if (dirty) {
            runtime.invalidate()
            settingsRuntime?.invalidate()
        }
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
        if (!desktopRegistered) {
            val error = runCatching {
                host.registerDesktopPage(
                    DesktopPageDeclaration(
                        key = DESKTOP_PAGE_KEY,
                        title = "实时翻译",
                        iconId = "globe",
                        order = 20,
                        ownerPluginId = PLUGIN_ID,
                    ),
                )
            }.getOrElse { it.message ?: "注册桌面页面失败" }
            if (error.isNotBlank()) {
                if (!desktopErrorNoted) {
                    desktopErrorNoted = true
                    Log.error("注册翻译桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            Log.info("翻译桌面页面已注册：$DESKTOP_PAGE_KEY")
        }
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
            Log.error("提交翻译桌面页面帧失败", cause = it)
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    companion object {
        const val SURFACE_KEY = "vrc-translate.main"
        const val SETTINGS_WINDOW_KEY = "vrc-translate.settings"
        const val DESKTOP_PAGE_KEY = "vrc-translate.main"
        private const val PLUGIN_ID = "vrc-translate"
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val UI_LOOP_INTERVAL_MS = 150L
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 10
        private const val MAX_DESKTOP_LOOKUPS = 40
        // keel-xr-ui 翻译面板窗口：逻辑卡片 1024×(478+标题栏 34)，内容区为 1024×478
        private const val XR_UI_CONTENT_WIDTH = 1024f
        private const val XR_UI_CONTENT_HEIGHT = 478f
        // keel-xr-ui 翻译设置窗口：内容区 1024×640
        private const val XR_SETTINGS_CONTENT_WIDTH = 1024f
        private const val XR_SETTINGS_CONTENT_HEIGHT = 640f
    }
}
