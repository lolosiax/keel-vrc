package moe.lolosia.vrcls.xr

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
import moe.lolosia.keelxr.api.WindowFramePayload
import moe.lolosia.keelxr.api.WindowInputEvent
import moe.lolosia.keelxr.api.WindowInputType
import moe.lolosia.keelxr.api.WindowSize
import moe.lolosia.keelxr.api.WindowTextInputState
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrDesktopPlugin
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrDesktopPluginOrNull
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.vrcls.model.VrclsSettings
import moe.lolosia.vrcls.model.VrclsSnapshot

/**
 * VRCLS 界面宿主：桌面主页面（keel-xr-desktop）与 VR 独立悬浮窗（keel-xr-ui）共用同一页面，
 * 单线程同步协程串行处理输入、动作、设置保存与 KXDL 帧提交。
 */
internal class VrclsXrUi(
    private val ctx: PluginContext,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
    private val snapshotProvider: suspend () -> VrclsSnapshot,
    private val onAction: suspend (String, String) -> Unit,
    private val onSettingsChange: suspend (VrclsSettings) -> Unit,
) {

    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String, val arg: String) : UiEvent
        class Settings(val settings: VrclsSettings) : UiEvent
        class OpenWindow(val page: String?) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private var uiJob: Job? = null
    private var loopErrorSignature = ""

    private var desktopHost: KeelXrDesktopPlugin? = null
    private var desktopRuntime: UiRuntime? = null
    private var desktopScreen: VrclsMainScreen? = null
    private var desktopRegistered = false
    private var desktopFrameRevision = 0
    private var desktopSubmittedRevision = -1
    private var desktopLookupTicks = 0
    private var desktopLookupAttempts = 0
    private var desktopErrorNoted = false

    private var vrRuntime: UiRuntime? = null
    private var vrScreen: VrclsMainScreen? = null
    private var vrWindowReady = false
    private var vrWindowClosed = false
    private var vrWindowInitialized = false
    private var vrOpenRequested = false
    private var vrFrameRevision = 0
    private var vrSubmittedRevision = -1
    private var vrErrorNoted = false
    private var lastReportedTextInput: Boolean? = null

    val desktopScreenRef: VrclsMainScreen?
        get() = desktopScreen

    val isVrWindowClosed: Boolean
        get() = vrWindowClosed

    fun start() {
        val screen = VrclsMainScreen(
            onAction = { action, arg -> uiEvents.trySend(UiEvent.Action(action, arg)) },
            onSettingsChange = { next -> uiEvents.trySend(UiEvent.Settings(next)) },
            onInvalidate = {
                desktopRuntime?.invalidate()
                vrRuntime?.invalidate()
            },
        )
        val desktopUi = UiRuntime(vrclsXrTheme(), screen)
        desktopUi.resize(DESKTOP_DEFAULT_WIDTH, DESKTOP_DEFAULT_HEIGHT)
        desktopRuntime = desktopUi
        desktopScreen = screen
        desktopRegistered = false
        desktopFrameRevision = 0
        desktopSubmittedRevision = -1
        desktopLookupTicks = 0
        desktopLookupAttempts = 0
        desktopErrorNoted = false
        val vrUi = UiRuntime(vrclsXrTheme(), screen)
        vrUi.resize(VR_WINDOW_CONTENT_WIDTH, VR_WINDOW_CONTENT_HEIGHT)
        vrRuntime = vrUi
        vrScreen = screen
        vrWindowReady = false
        vrWindowClosed = false
        vrWindowInitialized = false
        vrOpenRequested = false
        vrFrameRevision = 0
        vrSubmittedRevision = -1
        vrErrorNoted = false
        lastReportedTextInput = null
        uiJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                try {
                    loopTick()
                    loopErrorSignature = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logLoopFailure("同步 VRCLS 界面失败", e)
                }
                withTimeoutOrNull(UI_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    try {
                        handleUiEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logLoopFailure("处理 VRCLS 界面事件失败", e)
                    }
                }
            }
        }
    }

    fun stop() {
        uiJob?.cancel()
        uiJob = null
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
        lastReportedTextInput = null
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销 VRCLS 桌面页面失败：${it.message}") }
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

    /** 打开 VRCLS VR 悬浮窗口；[page] 非空时同时切到对应页面（系统轮盘入口）。 */
    fun requestOpenVrWindow(page: String? = null) {
        uiEvents.trySend(UiEvent.OpenWindow(page))
    }

    private fun openVrWindowInternal(page: String?) {
        if (page != null) {
            val screen = desktopScreen ?: vrScreen
            if (screen != null && screen.page != page) {
                screen.page = page
                screen.message = null
                desktopRuntime?.invalidate()
                vrRuntime?.invalidate()
            }
        }
        vrOpenRequested = true
        vrWindowClosed = false
    }

    private fun logLoopFailure(label: String, error: Throwable) {
        val signature = "$label|${error::class.simpleName}|${error.message}"
        if (signature == loopErrorSignature) return
        loopErrorSignature = signature
        Log.error(label, cause = error)
    }

    private suspend fun loopTick() {
        val runtime = desktopRuntime ?: return
        val screen = desktopScreen ?: return
        val snapshot = runCatching { snapshotProvider() }
            .onFailure { logLoopFailure("读取 VRCLS 界面快照失败", it) }
            .getOrNull()
        if (snapshot != null && screen.updateSnapshot(snapshot)) {
            runtime.invalidate()
            vrRuntime?.invalidate()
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
        syncVrWindow()
        syncVrTextInputState()
        val host = desktopHost ?: return
        if (!desktopRegistered) {
            val error = runCatching {
                host.registerDesktopPage(
                    DesktopPageDeclaration(
                        key = DESKTOP_PAGE_KEY,
                        title = "VRCLS",
                        iconId = "globe",
                        order = 25,
                        ownerPluginId = PLUGIN_ID,
                    ),
                )
            }.getOrElse { it.message ?: "注册桌面页面失败" }
            if (error.isNotBlank()) {
                if (!desktopErrorNoted) {
                    desktopErrorNoted = true
                    Log.error("注册 VRCLS 桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            runtime.invalidate()
            Log.info("VRCLS 桌面页面已注册：$DESKTOP_PAGE_KEY")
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
            Log.error("提交 VRCLS 桌面页面帧失败", cause = it)
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    private suspend fun syncVrWindow() {
        val host = xrHostProvider() ?: return
        val runtime = vrRuntime ?: return
        if (!vrWindowInitialized) {
            vrWindowInitialized = true
            vrWindowClosed = true
            Log.info("VRCLS VR 窗口默认关闭，等待“打开 VR 窗口”入口：$VR_WINDOW_KEY")
        }
        if (!vrWindowReady) {
            if (vrWindowClosed && !vrOpenRequested) return
            val declaration = WindowDeclaration(
                key = VR_WINDOW_KEY,
                title = "VRCLS",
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
                .getOrElse { it.message ?: "注册 VRCLS VR 窗口失败" }
            if (error.isNotBlank()) {
                if (!vrErrorNoted) {
                    vrErrorNoted = true
                    Log.error("注册 VRCLS VR 窗口失败：$error")
                }
                return
            }
            vrWindowReady = true
            vrWindowClosed = false
            vrOpenRequested = false
            vrSubmittedRevision = -1
            vrErrorNoted = false
            Log.info("VRCLS VR 窗口已注册：$VR_WINDOW_KEY")
        }
        submitVrFrameIfChanged(runtime)
    }

    /** 向 keel-xr-ui 宿主上报 VR 窗口的文本输入焦点；宿主据此弹出/收起 3D 虚拟键盘 Overlay。 */
    private fun syncVrTextInputState() {
        val runtime = vrRuntime ?: return
        val focused = vrWindowReady && runtime.isTextInputFocused()
        if (focused == lastReportedTextInput) return
        lastReportedTextInput = focused
        val state = WindowTextInputState(key = VR_WINDOW_KEY, focused = focused)
        runCatching {
            ctx.server.messenger.post(
                Message(
                    target = XrHostProtocol.HOST_PLUGIN_ID,
                    channel = XrHostProtocol.CHANNEL_WINDOW_TEXT_INPUT,
                    payload = XrHostProtocol.encodeWindowTextInputState(state),
                ),
            )
        }.onFailure { Log.warn("上报 VRCLS 文本输入焦点失败：${it.message}") }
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
            Log.error("提交 VRCLS VR 窗口帧失败", cause = it)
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
            is UiEvent.Action -> handleAction(event.action, event.arg)
            is UiEvent.Settings -> onSettingsChange(event.settings)
            is UiEvent.OpenWindow -> {
                openVrWindowInternal(event.page)
                Log.info("已请求打开 VRCLS VR 窗口：$VR_WINDOW_KEY（page=${event.page ?: "current"}）")
            }
        }
    }

    private suspend fun handleAction(action: String, arg: String) {
        if (action != VrclsMainScreen.ACTION_OPEN_VR_WINDOW) {
            onAction(action, arg)
            return
        }
        if (xrHostProvider() == null) {
            desktopScreen?.setMessage("未检测到 keel-xr-ui 宿主，VR 悬浮窗口不可用")
            desktopRuntime?.invalidate()
            vrRuntime?.invalidate()
            return
        }
        openVrWindowInternal(null)
        Log.info("已请求打开 VRCLS VR 窗口：$VR_WINDOW_KEY")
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
            vrRuntime?.clearFocus()
            Log.info("VRCLS VR 窗口已由用户关闭（位置与大小已持久化）")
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
            Log.info("VRCLS VR 窗口状态：${event.type} visible=${event.state.visible}")
        }
    }

    private fun handleDesktopPageEvent(event: DesktopPageEvent) {
        val runtime = desktopRuntime ?: return
        when (event.type) {
            DesktopPageEventType.SELECTED -> {
                if (event.widthDp > 0f && event.heightDp > 0f) runtime.resize(event.widthDp, event.heightDp)
                runtime.invalidate()
                Log.info("VRCLS 桌面页面已选中（${event.widthDp.toInt()}x${event.heightDp.toInt()}dp）")
            }
            DesktopPageEventType.HIDDEN -> Unit
            DesktopPageEventType.CLOSED -> Log.info("桌面主面板已关闭（保留页面状态）")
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

    companion object {
        const val DESKTOP_PAGE_KEY = "vrc-vrcls/main"
        const val VR_WINDOW_KEY = "vrc-vrcls.main"
        private const val PLUGIN_ID = "vrc-vrcls"
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val VR_WINDOW_CONTENT_WIDTH = 1000f
        private const val VR_WINDOW_CONTENT_HEIGHT = 660f
        private const val UI_LOOP_INTERVAL_MS = 200L
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 2
        private const val MAX_DESKTOP_LOOKUPS = 30
    }
}

/** 插件页面主题：沿用 VrcTheme 云母配色，把阴影改为低透明度中性色，避免桌面后端分层阴影发蓝。 */
internal fun vrclsXrTheme(): VrcTheme = VrcTheme(
    colors = VrcColorSchemePresets.default.copy(shadow = UiColor.opaque(0x000000).withAlpha(0.08f)),
)
