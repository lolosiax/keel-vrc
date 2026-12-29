package moe.lolosia.vrcft.xr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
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
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.registry.RegistryService
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcft.util.VrcftTextFile

/**
 * VRCFT 桌面主页面与 VR 独立窗口宿主：单线程 UI 循环刷新快照/开关状态、
 * 处理输入与拖入安装包、提交 KXDL 帧；页面动作交给外部回调处理。
 */
internal class VrcftXrUi(
    private val ctx: PluginContext,
    private val state: VrcftState,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
    private val snapshotProvider: suspend () -> VrcftSnapshot,
    private val moduleAction: suspend (String) -> String,
    private val onAction: suspend (String, String) -> Unit,
) {

    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String, val arg: String) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private var xrUiJob: Job? = null
    private var loopErrorSignature = ""
    private var desktopHost: KeelXrDesktopPlugin? = null
    private var desktopRuntime: UiRuntime? = null
    private var desktopScreen: VrcftDesktopScreen? = null
    private var desktopRegistered = false
    private var desktopFrameRevision = 0
    private var desktopSubmittedRevision = -1
    private var desktopLookupTicks = 0
    private var desktopLookupAttempts = 0
    private var desktopErrorNoted = false
    private var lastSyncedEnabled: Boolean? = null
    private var vrRuntime: UiRuntime? = null
    private var vrScreen: VrcftDesktopScreen? = null
    private var vrWindowReady = false
    private var vrWindowClosed = false
    private var vrWindowInitialized = false
    private var vrOpenRequested = false
    private var vrFrameRevision = 0
    private var vrSubmittedRevision = -1
    private var vrErrorNoted = false

    val desktopScreenRef: VrcftDesktopScreen?
        get() = desktopScreen

    val vrScreenRef: VrcftDesktopScreen?
        get() = vrScreen

    val isVrWindowClosed: Boolean
        get() = vrWindowClosed

    fun start() {
        val screen = VrcftDesktopScreen(
            onAction = { action, arg -> uiEvents.trySend(UiEvent.Action(action, arg)) },
            onInvalidate = { desktopRuntime?.invalidate() },
        )
        val runtime = UiRuntime(vrcftXrTheme(), screen)
        runtime.resize(DESKTOP_DEFAULT_WIDTH, DESKTOP_DEFAULT_HEIGHT)
        desktopRuntime = runtime
        desktopScreen = screen
        desktopRegistered = false
        desktopFrameRevision = 0
        desktopSubmittedRevision = -1
        desktopLookupTicks = 0
        desktopLookupAttempts = 0
        desktopErrorNoted = false
        lastSyncedEnabled = null
        val vr = VrcftDesktopScreen(
            onAction = { action, arg ->
                val routed = if (action.startsWith("vr.")) action else "vr.$action"
                uiEvents.trySend(UiEvent.Action(routed, arg))
            },
            onInvalidate = { vrRuntime?.invalidate() },
        )
        val vrUi = UiRuntime(vrcftXrTheme(), vr)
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
        xrUiJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                try {
                    desktopLoopTick()
                    loopErrorSignature = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logLoopFailure("VRCFT 桌面界面同步失败", e)
                }
                withTimeoutOrNull(DESKTOP_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    try {
                        handleUiEvent(event)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logLoopFailure("处理 VRCFT 桌面界面事件失败", e)
                    }
                }
            }
        }
    }

    fun stop() {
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
        lastSyncedEnabled = null
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销 VRCFT 桌面页面失败：${it.message}") }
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

    fun invalidateAll() {
        desktopRuntime?.invalidate()
        vrRuntime?.invalidate()
    }

    fun requestOpenVrWindow() {
        vrOpenRequested = true
        vrWindowClosed = false
    }

    fun markSettingsSavedAll() {
        desktopScreen?.markSettingsSaved()
        vrScreen?.markSettingsSaved()
    }

    fun syncEnabledNow(enabled: Boolean) {
        lastSyncedEnabled = enabled
        if (desktopScreen?.syncSettings(enabled) == true) desktopRuntime?.invalidate()
        if (vrScreen?.syncSettings(enabled) == true) vrRuntime?.invalidate()
    }

    /** 复制日志到剪贴板；只在出错或宿主缺席时打日志，返回展示文案。 */
    suspend fun copyLogs(logs: String): String {
        val host = desktopHost
        if (host == null) {
            Log.warn("复制日志失败：桌面宿主不可用")
            return "桌面宿主不可用"
        }
        val error = try {
            host.desktopClipboardSet(logs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("写入剪贴板失败", cause = e)
            e.message ?: "写入剪贴板失败"
        }
        if (error.isNotBlank()) Log.error("复制日志失败：$error")
        return if (error.isBlank()) "已复制到剪贴板" else error
    }

    suspend fun openExternalUrl(url: String, screen: VrcftDesktopScreen) {
        val host = desktopHost
        if (host != null) {
            val error = try {
                host.desktopOpenUrl(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("打开链接失败：$url", cause = e)
                e.message ?: "打开链接失败"
            }
            if (error.isNotBlank()) {
                Log.error("打开链接失败：$url：$error")
                screen.setMessage(error)
            }
        }
        invalidateAll()
    }

    private fun logLoopFailure(label: String, error: Throwable) {
        val signature = "$label|${error::class.simpleName}|${error.message}"
        if (signature == loopErrorSignature) return
        loopErrorSignature = signature
        Log.error(label, cause = error)
    }

    private suspend fun desktopLoopTick() {
        val runtime = desktopRuntime ?: return
        val screen = desktopScreen ?: return
        val snapshot = runCatching { snapshotProvider() }
            .onFailure { logLoopFailure("读取 VRCFT 界面快照失败", it) }
            .getOrNull()
        if (snapshot != null) {
            if (screen.updateSnapshot(snapshot)) runtime.invalidate()
            vrScreen?.let { if (it.updateSnapshot(snapshot)) vrRuntime?.invalidate() }
        }
        val enabledNow = state.settings.enabled
        if (lastSyncedEnabled != enabledNow) {
            lastSyncedEnabled = enabledNow
            if (screen.syncSettings(enabledNow)) runtime.invalidate()
            vrScreen?.let { if (it.syncSettings(enabledNow)) vrRuntime?.invalidate() }
        } else {
            screen.syncSettings(enabledNow)
            vrScreen?.syncSettings(enabledNow)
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
        val host = desktopHost ?: return
        if (!desktopRegistered) {
            val error = runCatching {
                host.registerDesktopPage(
                    DesktopPageDeclaration(
                        key = DESKTOP_PAGE_KEY,
                        title = "VRCFaceTracking",
                        iconId = "star",
                        order = 30,
                        ownerPluginId = PLUGIN_ID,
                    ),
                )
            }.getOrElse { it.message ?: "注册桌面页面失败" }
            if (error.isNotBlank()) {
                if (!desktopErrorNoted) {
                    desktopErrorNoted = true
                    Log.error("注册 VRCFT 桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            runtime.invalidate()
            Log.info("VRCFT 桌面页面已注册：$DESKTOP_PAGE_KEY")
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
            Log.error("提交 VRCFT 桌面页面帧失败", cause = it)
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    private suspend fun syncVrWindow() {
        val host = xrHostProvider() ?: return
        val runtime = vrRuntime ?: return
        if (!vrWindowInitialized) {
            // 启动时不自动弹出 VR 悬浮窗，由轮盘入口打开；几何由宿主按 key 持久化恢复
            vrWindowInitialized = true
            vrWindowClosed = true
            Log.info("VRCFT VR 窗口默认关闭，等待轮盘打开：$VR_WINDOW_KEY")
        }
        if (!vrWindowReady) {
            if (vrWindowClosed && !vrOpenRequested) return
            val declaration = WindowDeclaration(
                key = VR_WINDOW_KEY,
                title = "VRCFaceTracking",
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
                .getOrElse { it.message ?: "注册 VRCFT VR 窗口失败" }
            if (error.isNotBlank()) {
                if (!vrErrorNoted) {
                    vrErrorNoted = true
                    Log.error("注册 VRCFT VR 窗口失败：$error")
                }
                return
            }
            vrWindowReady = true
            vrWindowClosed = false
            vrOpenRequested = false
            vrSubmittedRevision = -1
            vrErrorNoted = false
            Log.info("VRCFT VR 窗口已注册：$VR_WINDOW_KEY")
        }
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
            Log.error("提交 VRCFT VR 窗口帧失败", cause = it)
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
            Log.info("VRCFT VR 窗口已由用户关闭（位置与大小已持久化）")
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
            Log.info("VRCFT VR 窗口状态：${event.type} visible=${event.state.visible}")
        }
    }

    private fun handleDesktopPageEvent(event: DesktopPageEvent) {
        val runtime = desktopRuntime ?: return
        when (event.type) {
            DesktopPageEventType.SELECTED -> {
                if (event.widthDp > 0f && event.heightDp > 0f) runtime.resize(event.widthDp, event.heightDp)
                runtime.invalidate()
                Log.info("VRCFT 桌面页面已选中（${event.widthDp.toInt()}x${event.heightDp.toInt()}dp）")
            }
            DesktopPageEventType.HIDDEN -> Unit
            DesktopPageEventType.CLOSED -> Log.info("桌面主面板已关闭（保留页面状态）")
        }
    }

    private suspend fun handleDesktopInput(event: DesktopInputEvent) {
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
            DesktopInputType.FILE_DROP -> handleFileDrop(event.files)
            DesktopInputType.FOCUS, DesktopInputType.BLUR -> Unit
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun handleFileDrop(files: List<String>) {
        val screen = desktopScreen ?: return
        val zip = files.firstOrNull { it.endsWith(".zip", ignoreCase = true) } ?: return
        val name = zip.substringAfterLast('\\').substringAfterLast('/')
        val bytes = VrcftTextFile.readBytes(zip, MAX_UPLOAD_ZIP_BYTES)
        if (bytes == null) {
            Log.error("读取拖入的模块安装包失败或文件过大：$zip")
            screen.setMessage("读取安装包失败或文件过大：$name")
            desktopRuntime?.invalidate()
            return
        }
        Log.info("收到拖入的模块安装包：$name（${bytes.size} 字节）")
        val base64 = Base64.Default.encode(bytes)
        val error = try {
            moduleAction("${RegistryService.UPLOAD_ZIP_PREFIX}$name|$base64")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("提交本地模块安装失败：$name", cause = e)
            e.message ?: "安装本地模块失败"
        }
        screen.setMessage(error.ifBlank { "已提交模块安装：$name" })
        desktopRuntime?.invalidate()
    }

    companion object {
        private const val PLUGIN_ID = "vrc-vrcft"
        private const val DESKTOP_PAGE_KEY = "vrc-vrcft/main"
        const val VR_WINDOW_KEY = "vrc-vrcft.main"
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val VR_WINDOW_CONTENT_WIDTH = 1000f
        private const val VR_WINDOW_CONTENT_HEIGHT = 660f
        private const val DESKTOP_LOOP_INTERVAL_MS = 700L
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 2
        private const val MAX_DESKTOP_LOOKUPS = 15
        private const val MAX_UPLOAD_ZIP_BYTES = 32 * 1024 * 1024
    }
}
