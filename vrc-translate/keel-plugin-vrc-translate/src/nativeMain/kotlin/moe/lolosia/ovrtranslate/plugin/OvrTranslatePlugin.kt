package moe.lolosia.ovrtranslate.plugin

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import moe.lolosia.keel.api.*
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.*
import moe.lolosia.keel.api.messaging.*
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keel.ui.UiPage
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
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.ovrtranslate.api.TranslationUiApi
import moe.lolosia.ovrtranslate.api.TranslationUiDispatcher
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.EngineStatus
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.vrcpanel.api.*
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPlugin

/**
 * OVR Translate 的 keel 入口：
 * - 向通用 WebView 壳登记配置页面（资源在 `ui/`）并提供 `TranslationUiApi` 分发器；
 * - 把 `.keel` 里的原生 DLL 与 whisper 运行器物化，拉起 `ovrt_engine.dll`；
 * - 强依赖 vrc-panel：聊天框消息走其 OSC 通道，翻译悬浮窗注册为通用 overlay surface（MVVM）；
 * - 持久化配置，并在模型缺失时自动下载。
 */
@KeelPluginMain
class OvrTranslatePlugin : Plugin {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var context: PluginContext? = null
    private var engine: EngineApi? = null
    private var settings = TranslationSettings()
    private var nativeDir = ""
    private var whisperDir = ""
    private var segmentDir = ""
    private var modelPath = ""
    @Volatile
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var surfaceReady = false
    @Volatile
    private var surfaceError = ""
    @Volatile
    private var wheelLabel = ""
    @Volatile
    private var wheelMenuSig = ""
    @Volatile
    private var wheelErrorNoted = false
    private var xrWheelSign = ""
    private var chatboxJob: Job? = null
    private var overlayJob: Job? = null
    private var modelJob: Job? = null
    private var surfaceRevision = 0L
    private var lastOverlayVisible: Boolean? = null
    private var lastOverlayTransform: OverlayTransform? = null
    /** keel-xr-ui 宿主插件（存在时优先用声明式窗口渲染字幕，缺失时回退 vrc-panel 旧 surface）。 */
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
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
    /** 桌面主面板宿主（keel-plugin-xr-desktop）；缺席时桌面端仍由 legacy webview 承载旧页面。 */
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
    private val chatboxQueue = Channel<String>(Channel.UNLIMITED)

    /** 桌面输入/页面事件、窗口事件与页面动作统一排队，由 UI 同步协程单线程消费。 */
    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)

    private val service = object : TranslationUiApi {

        override suspend fun state(): TranslationSnapshot = readSnapshot()

        override suspend fun settings(): TranslationSettings = this@OvrTranslatePlugin.settings

        override suspend fun saveSettings(settings: TranslationSettings) {
            applySettings(settings)
        }

        override suspend fun start(): String {
            val api = engine ?: return "原生引擎尚未就绪"
            if (api.isRunning()) api.stop()
            val code = api.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
            if (code != 0) {
                val error = api.lastError()
                Log.warn("启动引擎失败 code=$code message=$error")
                api.setNote("启动引擎失败：$error")
                return "启动引擎失败：$error"
            }
            api.setNote("")
            Log.info("引擎已重新启动")
            syncWheelEntry(true)
            return ""
        }

        override suspend fun stop() {
            val api = engine ?: return
            api.stop()
            api.setNote("引擎已停止")
            Log.info("OVR Translate 引擎已停止")
            syncWheelEntry(false)
        }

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
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        context.ui.register(PAGE)
        context.ui.provide(TranslationUiDispatcher(service))
    }

    override fun onEnable() {
        val context = this.context ?: return
        if (engine != null) return
        val vrcPanel = runCatching { context.vrcPanelPlugin }.getOrElse {
            throw IllegalStateException("OVR Translate 需要同进程加载 vrc-panel 插件：${it.message}")
        }
        panel = vrcPanel
        val xrUi = runCatching { context.keelXrUiPluginOrNull }.getOrNull()
        xrUiHost = xrUi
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
            onInvalidate = { desktopRuntime?.invalidate() },
        )
        val desktopUi = UiRuntime(translateXrTheme(), screen)
        desktopUi.resize(DESKTOP_DEFAULT_WIDTH, DESKTOP_DEFAULT_HEIGHT)
        desktopRuntime = desktopUi
        desktopScreen = screen
        desktopRegistered = false
        desktopLookupTicks = 0
        desktopLookupAttempts = 0
        desktopSubmittedRevision = -1

        val native = context.materialize("native")
        val whisper = context.materialize("whisper")
        nativeDir = native
        whisperDir = whisper

        val stored = runCatching { context.config.read<TranslationSettings>("translate") }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存翻译设置，使用默认 AUTODL DeepSeek 配置")
                } else {
                    Log.warn("读取翻译设置失败：${it::class.simpleName} ${it.message}")
                }
            }
            .getOrElse { TranslationSettings() }
        settings = stored

        val dataDir = context.dataDir
        segmentDir = "$dataDir\\segments"
        val whisperDataDir = "$dataDir\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        modelPath = "$whisperDataDir\\$modelFile"

        val engineApi = EngineApi.load("$native\\ovrt_engine.dll")
            ?: throw IllegalStateException("加载 ovrt_engine.dll 失败（$native）")
        engineApi.ensureDirectory(segmentDir)
        engineApi.ensureDirectory(whisperDataDir)
        val engineCode = engineApi.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
        if (engineCode != 0) {
            val message = engineApi.lastError()
            engineApi.close()
            throw IllegalStateException("原生引擎启动失败 code=$engineCode message=$message")
        }
        engine = engineApi
        Log.info("原生引擎已启动：segment=$segmentDir model=$modelPath")

        setupChatboxSink(context, engineApi, vrcPanel)
        startOverlaySync(context, vrcPanel)
        ensureModel(context, whisperDataDir, modelFile)
    }

    override fun onDisable() {
        val ctx = context
        ctx?.ui?.unprovide("translation")
        ctx?.ui?.unregister(PAGE.id)
        chatboxJob?.cancel()
        chatboxJob = null
        overlayJob?.cancel()
        overlayJob = null
        modelJob?.cancel()
        modelJob = null
        surfaceReady = false
        xrUiWindowReady = false
        xrUiVisible = null
        xrUiWindowClosed = false
        xrUiWindowInitialized = false
        xrUiOpenRequested = false
        xrUiRuntime = null
        xrUiScreen = null
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        val currentDesktopHost = desktopHost
        desktopHost = null
        desktopRuntime = null
        desktopScreen = null
        desktopRegistered = false
        pendingApplySettings = null
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销翻译桌面页面失败：${it.message}") }
            }
        }
        val currentEngine = engine
        engine = null
        if (currentEngine != null) {
            currentEngine.setChatboxSink(null)
            Log.info("正在停止原生引擎")
            runCatching { currentEngine.stop() }
                .onFailure { Log.warn("停止原生引擎失败：${it.message}") }
            Log.info("原生引擎已停止")
        }
        val currentPanel = panel
        panel = null
        wheelLabel = ""
        wheelMenuSig = ""
        wheelErrorNoted = false
        xrWheelSign = ""
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.unregisterWindow(SURFACE_KEY) }
                    .onFailure { Log.warn("注销翻译字幕窗口失败：${it.message}") }
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除翻译轮盘声明失败：${it.message}") }
            }
        }
        if (currentPanel != null) {
            // 插件 scope 正在停止，不能挂在它下面移除 surface / 轮盘项；用独立作用域完成一次清理
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentPanel.overlayRemove(SURFACE_KEY) }
                    .onFailure { Log.warn("移除翻译悬浮窗失败：${it.message}") }
                runCatching { currentPanel.unregisterWheelEntry(WHEEL_KEY) }
                    .onFailure { Log.warn("注销翻译轮盘项失败：${it.message}") }
            }
        }
        Log.info("OVR Translate 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_EVENT) {
            val event = XrHostProtocol.decodeWindowEvent(message.payload) ?: return ByteArray(0)
            if (event.key == SURFACE_KEY) uiEvents.trySend(UiEvent.Window(event))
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
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_INPUT) {
            val event = XrHostProtocol.decodeWindowInputEvent(message.payload)
            if (event != null && event.key == SURFACE_KEY) {
                uiEvents.trySend(UiEvent.WindowInput(event))
            }
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}）")
                when {
                    event.action == "toggle" || event.slotId == WHEEL_KEY || event.slotId == "vrc-translate.open" ->
                        uiEvents.trySend(UiEvent.Action("wheel-toggle"))
                    event.action == "cycle-remote" -> uiEvents.trySend(UiEvent.Action("wheel-remote"))
                    event.action == "cycle-output" -> uiEvents.trySend(UiEvent.Action("wheel-output"))
                    event.action == "open-window" -> uiEvents.trySend(UiEvent.Action("open-window"))
                }
            }
            return ByteArray(0)
        }
        if (message.channel == WHEEL_EVENT_CHANNEL) {
            val event = runCatching {
                json.decodeFromString(VrcPanelWheelEvent.serializer(), message.payload.decodeToString())
            }.getOrNull() ?: return ByteArray(0)
            when (event.key) {
                WHEEL_KEY, "vrc-translate.open" -> uiEvents.trySend(UiEvent.Action("wheel-toggle"))
                "vrc-translate.remote-language" -> uiEvents.trySend(UiEvent.Action("wheel-remote"))
                "vrc-translate.output-language" -> uiEvents.trySend(UiEvent.Action("wheel-output"))
            }
            return ByteArray(0)
        }
        if (message.channel != "vrc-panel/overlay-event") return null
        return runCatching {
            val event = json.decodeFromString(OverlaySurfaceEvent.serializer(), message.payload.decodeToString())
            Log.info("翻译悬浮窗事件：type=${event.type} action=${event.action} arg=${event.arg}")
            ByteArray(0)
        }.getOrElse {
            Log.warn("解析翻译悬浮窗事件失败：${it.message}")
            ByteArray(0)
        }
    }

    /** 轮盘「扩展」扇区被选中：切换翻译引擎启停并同步标签。 */
    private suspend fun toggleFromWheel() {
        val api = engine
        if (api == null) {
            Log.warn("轮盘切换翻译失败：原生引擎尚未就绪")
            return
        }
        if (api.isRunning()) {
            service.stop()
            Log.info("轮盘切换翻译：关闭")
        } else {
            val error = service.start()
            if (error.isNotBlank()) {
                Log.warn("轮盘启动翻译失败：$error")
            } else {
                Log.info("轮盘切换翻译：开启")
            }
        }
        val running = engine?.isRunning() == true
        syncWheelEntry(running)
        runCatching { panel?.showToast(if (running) "翻译：已开启" else "翻译：已关闭", 1800) }
            .onFailure { Log.warn("显示翻译 Toast 失败：${it.message}") }
    }

    /** 轮盘多点击语言项：轮到下一个选项并持久化。 */
    private suspend fun cycleLanguageFromWheel(remote: Boolean) {
        val next = if (remote) {
            val options = listOf("auto", "zh", "en", "ja")
            val current = settings.systemLanguage.lowercase().let { if (it in options) it else "auto" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            settings.copy(systemLanguage = target)
        } else {
            val options = listOf("ja", "en")
            val current = settings.micTargetLanguage.lowercase().let { if (it in options) it else "en" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            settings.copy(micTargetLanguage = target)
        }
        applySettings(next)
        Log.info(
            if (remote) "轮盘切换远端语言：${remoteLanguageLabel(settings.systemLanguage)}"
            else "轮盘切换输出语言：${outputLanguageLabel(settings.micTargetLanguage)}",
        )
    }

    private fun remoteLanguageLabel(code: String): String = when (code.lowercase()) {
        "zh", "cn" -> "中文"
        "en" -> "英文"
        "ja", "jp" -> "日语"
        else -> "自动"
    }

    private fun outputLanguageLabel(code: String): String = when (code.lowercase()) {
        "ja", "jp" -> "日语"
        else -> "英语"
    }

    /** 注册/更新轮盘扩展项标签（翻译：开/关）以及「实时翻译」主项的子菜单与状态。 */
    private suspend fun syncWheelEntry(running: Boolean) {
        if (xrUiHost != null) {
            syncXrWheelDeclaration(running)
            return
        }
        val target = panel ?: return
        val label = if (running) "翻译：开" else "翻译：关"
        if (label != wheelLabel) {
            val error = runCatching {
                target.registerWheelEntry(
                    VrcPanelWheelEntry(key = WHEEL_KEY, label = label, action = WHEEL_ACTION),
                )
            }.getOrElse { it.message ?: "注册轮盘项失败" }
            if (error.isBlank()) {
                wheelLabel = label
                wheelErrorNoted = false
            } else if (!wheelErrorNoted) {
                wheelErrorNoted = true
                Log.warn("注册翻译轮盘项失败：$error")
            }
        }
        syncWheelMenu(running)
    }

    /** 把翻译轮盘声明（根槽位 + 四个子项）同步到 keel-xr 系统轮盘。 */
    private suspend fun syncXrWheelDeclaration(running: Boolean) {
        val host = xrUiHost ?: return
        val state = if (running) "已开启" else "已关闭"
        val remote = remoteLanguageLabel(settings.systemLanguage)
        val output = outputLanguageLabel(settings.micTargetLanguage)
        val windowState = if (xrUiWindowClosed) "已关闭" else "显示中"
        val signature = "$state|$remote|$output|$windowState"
        if (signature == xrWheelSign) return
        val declaration = WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-translate.open",
                    title = "实时翻译",
                    iconId = "default",
                    order = 40,
                    action = "toggle",
                    payload = state,
                    children = listOf(
                        WheelSlot(
                            id = WHEEL_KEY,
                            title = "翻译开关",
                            iconId = "default",
                            order = 0,
                            action = "toggle",
                            payload = state,
                        ),
                        WheelSlot(
                            id = "vrc-translate.remote-language",
                            title = "远端语言：$remote",
                            iconId = "default",
                            order = 1,
                            action = "cycle-remote",
                            payload = remote,
                        ),
                        WheelSlot(
                            id = "vrc-translate.output-language",
                            title = "输出语言：$output",
                            iconId = "default",
                            order = 2,
                            action = "cycle-output",
                            payload = output,
                        ),
                        WheelSlot(
                            id = "vrc-translate.window",
                            title = "设置",
                            iconId = "default",
                            order = 3,
                            action = ACTION_OPEN_WINDOW,
                            payload = windowState,
                        ),
                    ),
                ),
            ),
        )
        val error = runCatching { host.updateWheelDeclaration(declaration) }
            .getOrElse { it.message ?: "更新轮盘声明失败" }
        if (error.isBlank()) {
            xrWheelSign = signature
            wheelErrorNoted = false
        } else if (!wheelErrorNoted) {
            wheelErrorNoted = true
            Log.warn("更新翻译轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    private suspend fun syncWheelMenu(running: Boolean) {
        val target = panel ?: return
        val state = if (running) "已开启" else "已关闭"
        val remote = remoteLanguageLabel(settings.systemLanguage)
        val output = outputLanguageLabel(settings.micTargetLanguage)
        val signature = "$state|$remote|$output"
        if (signature == wheelMenuSig) return
        val menu = VrcPanelWheelMenu(
            id = "vrc-translate.open",
            label = "实时翻译",
            description = "翻译：$state",
            icon = "bi-translate",
            children = listOf(
                VrcPanelWheelChild(
                    offset = 0,
                    label = "翻译开关",
                    description = state,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.toggle",
                    kind = 0,
                ),
                VrcPanelWheelChild(
                    offset = 1,
                    label = "远端语言",
                    description = remote,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.remote-language",
                    kind = 1,
                ),
                VrcPanelWheelChild(
                    offset = -1,
                    label = "输出语言",
                    description = output,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.output-language",
                    kind = 1,
                ),
            ),
        )
        val error = runCatching { target.updateWheelMenu(menu) }.getOrElse { it.message ?: "更新轮盘菜单失败" }
        if (error.isBlank()) {
            wheelMenuSig = signature
        } else {
            Log.warn("更新翻译轮盘菜单失败：$error")
        }
    }

    /** 聊天框译文统一交给 vrc-panel 的 OSC 通道（强依赖，无原生 UDP 回退）。 */
    private fun setupChatboxSink(context: PluginContext, api: EngineApi, target: VrcPanelPlugin) {
        api.setChatboxSink { text -> chatboxQueue.trySend(text) }
        chatboxJob = context.scope.launch(context.dispatchers.io) {
            Log.info("聊天框 OSC 已接入 VRC Panel 通道")
            for (text in chatboxQueue) {
                val error = runCatching { target.sendChatbox(text, true, false) }
                    .getOrElse { it.message ?: "经 VRC Panel 发送聊天框消息失败" }
                if (error.isNotBlank()) {
                    Log.warn("经 VRC Panel 发送聊天框消息失败：$error")
                }
            }
        }
    }

    /** 单个 UI 同步协程拥有字幕窗口与桌面页面两个运行时，并串行处理输入事件、动作与周期同步。 */
    private fun startOverlaySync(context: PluginContext, target: VrcPanelPlugin) {
        overlayJob = context.scope.launch(context.dispatchers.io) {
            while (isActive) {
                runCatching { uiLoopTick(target) }
                    .onFailure { Log.warn("同步翻译界面失败：${it.message}") }
                withTimeoutOrNull(UI_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    runCatching { handleUiEvent(event) }
                        .onFailure { Log.warn("处理翻译界面事件失败：${it.message}") }
                }
            }
        }
    }

    private suspend fun uiLoopTick(target: VrcPanelPlugin) {
        flushPendingSettings()
        syncOverlayOnce(target)
    }

    private fun flushPendingSettings() {
        val pending = pendingApplySettings ?: return
        pendingApplyTicks -= 1
        if (pendingApplyTicks > 0) return
        pendingApplySettings = null
        runCatching { applySettings(pending) }
            .onFailure { Log.warn("保存翻译设置失败：${it.message}") }
        desktopRuntime?.invalidate()
    }

    private suspend fun handleUiEvent(event: UiEvent) {
        when (event) {
            is UiEvent.DesktopInput -> handleDesktopInput(event.event)
            is UiEvent.DesktopPage -> handleDesktopPageEvent(event.event)
            is UiEvent.Window -> handleWindowEvent(event.event)
            is UiEvent.WindowInput -> handleWindowInput(event.event)
            is UiEvent.Action -> handleUiAction(event.action)
        }
    }

    private fun handleWindowInput(event: WindowInputEvent) {
        val runtime = xrUiRuntime ?: return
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

    private suspend fun handleUiAction(action: String) {
        when (action) {
            ACTION_START -> startFromUi()
            ACTION_STOP -> stopFromUi()
            ACTION_CONSOLE -> openConsoleFromUi()
            ACTION_OPEN_WINDOW -> requestReopenWindow()
            ACTION_WHEEL_TOGGLE -> toggleFromWheel()
            ACTION_WHEEL_REMOTE -> cycleLanguageFromWheel(true)
            ACTION_WHEEL_OUTPUT -> cycleLanguageFromWheel(false)
        }
    }

    private suspend fun startFromUi() {
        val screen = desktopScreen ?: return
        if (screen.busy) return
        screen.busy = true
        screen.message = null
        desktopRuntime?.invalidate()
        val error = runCatching { service.start() }.getOrElse { it.message ?: "启动引擎失败" }
        screen.busy = false
        screen.message = error.ifBlank { null }
        desktopRuntime?.invalidate()
    }

    private suspend fun stopFromUi() {
        val screen = desktopScreen ?: return
        if (screen.busy) return
        screen.busy = true
        screen.message = null
        desktopRuntime?.invalidate()
        val error = runCatching { service.stop() }.onFailure {
            Log.warn("停止引擎失败：${it.message}")
        }.exceptionOrNull()?.message
        screen.busy = false
        screen.message = error
        desktopRuntime?.invalidate()
    }

    private suspend fun openConsoleFromUi() {
        val screen = desktopScreen ?: return
        val error = runCatching { service.openConsole() }.getOrElse { it.message ?: "打开终端失败" }
        screen.message = error.ifBlank { null }
        desktopRuntime?.invalidate()
    }

    private fun handleScreenSettings(next: TranslationSettings) {
        val reopening = !settings.overlayEnabled && next.overlayEnabled
        settings = next
        if (reopening && xrUiHost != null && xrUiWindowClosed) {
            xrUiOpenRequested = true
            xrUiWindowClosed = false
        }
        pendingApplySettings = next
        pendingApplyTicks = 2
    }

    private fun requestReopenWindow() {
        if (xrUiHost == null) {
            desktopScreen?.message = "未检测到 keel-xr-ui 宿主"
            desktopRuntime?.invalidate()
            return
        }
        xrUiOpenRequested = true
        xrUiWindowClosed = false
        if (!settings.overlayEnabled) {
            val next = settings.copy(overlayEnabled = true)
            settings = next
            desktopScreen?.updateSettings(next)
            pendingApplySettings = next
            pendingApplyTicks = 1
        }
        desktopRuntime?.invalidate()
    }

    private fun handleWindowEvent(event: WindowEvent) {
        if (event.type == WindowEventType.CLOSED) {
            xrUiWindowReady = false
            xrUiWindowClosed = true
            xrUiOpenRequested = false
            xrUiVisible = null
            Log.info("翻译字幕窗口已由用户关闭（位置与大小已持久化）")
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
            Log.info("翻译字幕窗口状态：${event.type} visible=${event.state.visible}")
        }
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

    private fun readSnapshot(): TranslationSnapshot {
        val api = engine ?: return TranslationSnapshot(note = "引擎尚未启动")
        val text = runCatching { api.statusJson() }.getOrNull().orEmpty()
        val status = runCatching {
            json.decodeFromString(EngineStatus.serializer(), text)
        }.getOrElse { EngineStatus() }
        val running = status.running
        return TranslationSnapshot(
            running = running,
            overlayConnected = surfaceReady || xrUiWindowReady,
            overlayError = surfaceError,
            systemCapturing = status.systemCapturing && running,
            micCapturing = status.micCapturing && running,
            systemError = if (running) status.systemError else "",
            micError = if (running) status.micError else "",
            segments = status.segments,
            translations = status.translations,
            oscSent = status.oscSent,
            note = status.note,
            lastError = if (running) status.lastError else "",
            history = status.history,
        )
    }

    private suspend fun syncOverlayOnce(target: VrcPanelPlugin) {
        val snapshot = readSnapshot()
        // 上游 keel-xr-ui 宿主存在时，字幕窗口改走声明式 UI（KXDL 内容帧）；否则保持旧 overlay surface
        if (xrUiHost != null) {
            syncXrUiWindow(snapshot)
        } else {
            syncLegacySurface(target, snapshot)
        }
        syncWheelEntry(snapshot.running)
        syncDesktopPage(snapshot)
    }

    private suspend fun syncLegacySurface(target: VrcPanelPlugin, snapshot: TranslationSnapshot) {
        val api = engine
        val running = snapshot.running
        // 引擎停止时自动隐藏悬浮窗，避免停在旧画面/旧错误上
        val spec = overlaySpec(visible = settings.overlayEnabled && running)
        if (!surfaceReady) {
            val error = runCatching { target.overlayCreate(spec) }
                .getOrElse { it.message ?: "创建翻译悬浮窗失败" }
            if (error.isNotBlank()) {
                surfaceError = error
                return
            }
            surfaceReady = true
            surfaceError = ""
            lastOverlayVisible = spec.descriptor.visible
            lastOverlayTransform = spec.descriptor.transform
            Log.info("翻译悬浮窗 surface 已注册：$SURFACE_KEY")
        }
        if (lastOverlayVisible != spec.descriptor.visible || lastOverlayTransform != spec.descriptor.transform) {
            val error = runCatching { target.overlayUpdateSurface(spec) }
                .getOrElse { it.message ?: "更新翻译悬浮窗失败" }
            if (error.isBlank()) {
                lastOverlayVisible = spec.descriptor.visible
                lastOverlayTransform = spec.descriptor.transform
            } else {
                surfaceError = error
            }
        }
        if (api == null) return
        val scalars = buildScalars(snapshot)
        surfaceRevision += 1
        val error = runCatching {
            target.overlaySetViewModel(
                VrcPanelOverlayViewModel(
                    key = SURFACE_KEY,
                    scalars = scalars,
                    rows = emptyList(),
                    revision = surfaceRevision,
                ),
            )
        }.getOrElse { it.message ?: "推送翻译悬浮窗 ViewModel 失败" }
        if (error.isNotBlank()) {
            // 引擎重启后 surface 会丢失，清掉标记让下一轮重新注册
            surfaceReady = false
            surfaceError = error
        }
    }

    private fun buildScalars(snapshot: TranslationSnapshot): Map<String, String> {
        val running = snapshot.running
        val systemItems = snapshot.history.filter { it.channel == "system" }
        val newest = systemItems.getOrNull(0)
        val previous = systemItems.getOrNull(1)
        return buildMap {
            put("title", "OVR Translate")
            put("subtitle", "实时同传 · 系统音频 → 中文")
            put(
                "status",
                when {
                    !running -> "引擎已停止"
                    snapshot.systemCapturing -> "正在聆听系统音频…"
                    snapshot.micCapturing -> "麦克风采集中…"
                    else -> "等待系统音频…"
                },
            )
            put("original", if (running) newest?.original.orEmpty() else "")
            put("translated", if (running) newest?.translated.orEmpty() else "")
            put("previous", if (running) previous?.translated.orEmpty() else "")
            put("error", if (running) snapshot.lastError.ifBlank { snapshot.systemError } else "")
            put(
                "note",
                if (running) "分段 ${snapshot.segments} · 译文 ${snapshot.translations} · OSC ${snapshot.oscSent}" else "引擎已停止",
            )
        }
    }

    /** 把字幕状态同步到 keel-xr-ui 外部窗口：首次注册窗口，内容变化时经 Messenger 提交 KXDL 帧。 */
    private suspend fun syncXrUiWindow(snapshot: TranslationSnapshot) {
        val host = xrUiHost ?: return
        val ctx = context ?: return
        val runtime = xrUiRuntime ?: return
        val screen = xrUiScreen ?: return
        if (!xrUiWindowInitialized) {
            // 启动时不自动弹出字幕悬浮窗，由轮盘/设置入口打开；几何由宿主按 key 持久化恢复
            xrUiWindowInitialized = true
            xrUiWindowClosed = true
            Log.info("翻译字幕窗口默认关闭，等待轮盘/设置打开：$SURFACE_KEY")
        }
        if (!xrUiWindowReady) {
            if (xrUiWindowClosed && !xrUiOpenRequested) return
            val declaration = WindowDeclaration(
                key = SURFACE_KEY,
                title = "OVR Translate",
                background = WindowBackground.OPAQUE,
                aspect = WindowAspect.FREE,
                logicalSizePx = WindowSize(XR_UI_CONTENT_WIDTH, XR_UI_CONTENT_HEIGHT + WindowChromeMetrics.titleHeight),
                widthMetersAtDpi1 = 1.375f,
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
                .getOrElse { it.message ?: "注册 keel-xr-ui 窗口失败" }
            if (error.isNotBlank()) {
                if (!xrUiErrorNoted) {
                    xrUiErrorNoted = true
                    Log.warn("注册翻译字幕窗口到 keel-xr-ui 失败：$error")
                }
                surfaceError = error
                return
            }
            xrUiWindowReady = true
            xrUiWindowClosed = false
            xrUiOpenRequested = false
            xrUiVisible = null
            xrUiErrorNoted = false
            surfaceError = ""
            Log.info("翻译字幕窗口已注册到 keel-xr-ui：$SURFACE_KEY")
        }
        val visible = settings.overlayEnabled
        if (xrUiVisible != visible) {
            val error = runCatching { host.setWindowVisible(SURFACE_KEY, visible) }
                .getOrElse { it.message ?: "切换翻译字幕窗口显隐失败" }
            if (error.isBlank()) {
                xrUiVisible = visible
            } else if (!xrUiErrorNoted) {
                xrUiErrorNoted = true
                Log.warn("切换翻译字幕窗口显隐失败：$error")
            }
        }
        val scalars = buildScalars(snapshot)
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
        if (!changed) return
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
        }.onFailure { Log.warn("提交翻译字幕内容帧失败：${it.message}") }
    }

    /** 把翻译页面同步到桌面主面板宿主：登记页面、刷新快照/设置，内容变化时提交 KXDL 帧。 */
    private suspend fun syncDesktopPage(snapshot: TranslationSnapshot) {
        val ctx = context ?: return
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
        if (screen.updateSnapshot(snapshot)) dirty = true
        if (screen.updateSettings(settings)) dirty = true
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
                    Log.warn("注册翻译桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            Log.info("翻译桌面页面已注册：$DESKTOP_PAGE_KEY")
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
            Log.warn("提交翻译桌面页面帧失败：${it.message}")
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    private fun overlaySpec(visible: Boolean): VrcPanelOverlaySurface = VrcPanelOverlaySurface(
        descriptor = OverlaySurfaceDescriptor(
            key = SURFACE_KEY,
            title = "OVR Translate",
            widthPx = SURFACE_WIDTH,
            heightPx = SURFACE_HEIGHT,
            visible = visible,
            interactive = false,
            clickThrough = true,
            inputMode = OverlayInputMode.NONE,
            transform = OverlayTransform(
                offsetX = settings.overlayOffsetX,
                offsetY = settings.overlayOffsetY,
                distance = settings.overlayDistance,
                scale = settings.overlayScale,
                opacity = settings.overlayOpacity,
            ),
        ),
        rml = SURFACE_RML,
        rcss = SURFACE_RCSS,
    )

    private fun applySettings(next: TranslationSettings) {
        val context = this.context ?: return
        settings = next
        runCatching {
            context.config.write(TranslationSettings.serializer(), settings, "translate")
            context.config.save()
        }.onFailure {
            Log.warn("保存翻译设置失败：${it.message}")
        }

        val whisperDataDir = "${context.dataDir}\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        val nextModelPath = "$whisperDataDir\\$modelFile"
        val modelChanged = nextModelPath != modelPath
        modelPath = nextModelPath
        val api = engine
        if (api != null) {
            api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
        }
        if (modelChanged) {
            ensureModel(context, whisperDataDir, modelFile)
        }
        context.scope.launch(context.dispatchers.io) {
            runCatching { syncWheelEntry(engine?.isRunning() == true) }
                .onFailure { Log.warn("同步翻译轮盘状态失败：${it.message}") }
        }
    }

    private fun ensureModel(context: PluginContext, whisperDataDir: String, modelFile: String) {
        val api = engine ?: return
        if (api.pathExists(modelPath)) {
            Log.info("ASR 模型已就绪：$modelPath")
            api.setNote("")
            return
        }
        val url = settings.whisperModelUrl
        if (url.isBlank()) {
            api.setNote("未配置 ASR 模型下载地址，无法启用语音识别")
            return
        }
        api.setNote("ASR 模型缺失，开始下载：$modelFile")
        Log.info("开始下载 ASR 模型：$url -> $modelPath")
        modelJob?.cancel()
        modelJob = context.scope.launch(context.dispatchers.io) {
            val result = runCatching {
                api.ensureDirectory(whisperDataDir)
                val out = ByteArray(512)
                val code = api.downloadFile(url, modelPath, settings.proxy, out)
                code to out.toCString()
            }.getOrElse { -1 to (it.message ?: "下载异常") }
            val (code, detail) = result
            if (code == 0) {
                Log.info("ASR 模型下载完成：$modelPath")
                api.setNote("ASR 模型下载完成")
                api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
            } else {
                Log.warn("ASR 模型下载失败：$detail")
                api.setNote("ASR 模型下载失败：$detail")
            }
        }
    }

    private fun ByteArray.toCString(): String {
        val end = indexOf(0.toByte()).let { if (it < 0) size else it }
        return copyOf(end).decodeToString()
    }

    companion object {
        const val SURFACE_KEY = "vrc-translate.main"
        private const val DESKTOP_PAGE_KEY = "vrc-translate.main"
        private const val PLUGIN_ID = "vrc-translate"
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_KEY = "vrc-translate.toggle"
        private const val WHEEL_ACTION = "toggle"
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_CONSOLE = "console"
        private const val ACTION_OPEN_WINDOW = "open-window"
        private const val ACTION_WHEEL_TOGGLE = "wheel-toggle"
        private const val ACTION_WHEEL_REMOTE = "wheel-remote"
        private const val ACTION_WHEEL_OUTPUT = "wheel-output"
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val UI_LOOP_INTERVAL_MS = 150L
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 10
        private const val MAX_DESKTOP_LOOKUPS = 40
        private const val SURFACE_WIDTH = 1024
        private const val SURFACE_HEIGHT = 512
        // keel-xr-ui 窗口：逻辑卡片 1024×(478+标题栏 34)，内容区为 1024×478
        private const val XR_UI_CONTENT_WIDTH = 1024f
        private const val XR_UI_CONTENT_HEIGHT = 478f

        // 默认位于屏幕中下方（与原先独立悬浮窗一致），可在 OVR Translate 控制面板实时调节
        private val SURFACE_RML = """
            <rml>
            <head>
                <title>OVR Translate</title>
                <!--STYLE-->
            </head>
            <body data-model="surface">
                <div class="shell">
                    <div class="header">
                        <div class="title">{{ title }}</div>
                        <div class="subtitle">{{ subtitle }}</div>
                    </div>
                    <div class="error" data-if="hasError">{{ error }}</div>
                    <div class="content" data-if="hasContent">
                        <div class="original">{{ original }}</div>
                        <div class="translated">{{ translated }}</div>
                        <div class="previous" data-if="hasPrevious">{{ previous }}</div>
                    </div>
                    <div class="empty" data-if="!hasContent">{{ status }}</div>
                    <div class="footer">{{ note }}</div>
                </div>
            </body>
            </rml>
        """.trimIndent()

        private val SURFACE_RCSS = """
            body {
                position: absolute;
                left: 0;
                top: 0;
                right: 0;
                bottom: 0;
                width: 100%;
                height: 100%;
                margin: 0;
                padding: 0;
                font-family: vrcpanel-ui;
                font-size: 18dp;
                color: #f3f5fb;
                background-color: transparent;
            }
            .shell {
                display: flex;
                flex-direction: column;
                position: relative;
                width: 100%;
                height: 100%;
                box-sizing: border-box;
                padding: 26dp 34dp 20dp 34dp;
                background-color: rgba(16, 18, 26, 230);
            }
            .header {
                display: flex;
                flex-direction: row;
                align-items: center;
                margin-bottom: 14dp;
            }
            .title {
                flex: 1;
                display: block;
                font-size: 30dp;
                font-weight: bold;
                color: #9db5ff;
            }
            .subtitle {
                display: inline-block;
                font-size: 18dp;
                color: #8a93a8;
            }
            .error {
                display: block;
                margin-top: 8dp;
                font-size: 20dp;
                color: #ff8a8a;
            }
            .content {
                display: block;
                margin-top: 18dp;
            }
            .original {
                display: block;
                font-size: 26dp;
                color: #b4bfd4;
            }
            .translated {
                display: block;
                margin-top: 12dp;
                font-size: 44dp;
                font-weight: bold;
                color: #ffffff;
            }
            .previous {
                display: block;
                margin-top: 16dp;
                font-size: 24dp;
                color: #8f9bb3;
            }
            .empty {
                display: block;
                margin-top: 120dp;
                text-align: center;
                font-size: 42dp;
                color: #97a2b8;
            }
            .footer {
                position: absolute;
                left: 34dp;
                bottom: 18dp;
                display: block;
                font-size: 16dp;
                color: #6f7a90;
            }
        """.trimIndent()

        val PAGE = UiPage(
            id = "main",
            title = "OVR Translate",
            order = 20,
            entry = "index.html",
        )
    }
}
