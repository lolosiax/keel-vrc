package moe.lolosia.ovrtranslate

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.OverlaySurfaceEvent
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.ovrtranslate.action.TranslateActions
import moe.lolosia.ovrtranslate.api.TranslationUiApi
import moe.lolosia.ovrtranslate.api.TranslationUiDispatcher
import moe.lolosia.ovrtranslate.chatbox.ChatboxBridge
import moe.lolosia.ovrtranslate.engine.EngineHost
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.ovrtranslate.surface.TranslateOverlay
import moe.lolosia.ovrtranslate.wheel.TranslateWheel
import moe.lolosia.ovrtranslate.xr.TranslateXrUi
import moe.lolosia.vrcpanel.api.VrcPanelWheelEvent
import moe.lolosia.vrcpanel.VrcPanelPlugin
import moe.lolosia.vrcpanel.vrcPanelPlugin

/**
 * OVR Translate 的 keel 入口：
 * - 向通用 WebView 壳登记配置页面（资源在 `ui/`）并提供 `TranslationUiApi` 分发器；
 * - 组装原生引擎宿主、聊天框桥、字幕窗口/桌面页面、轮盘与动作服务；
 * - 强依赖 vrc-panel：聊天框消息走其 OSC 通道，翻译悬浮窗注册为通用 overlay surface（MVVM）。
 */
@KeelPluginMain
class OvrTranslatePlugin : Plugin {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var context: PluginContext? = null
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
    private var engineHost: EngineHost? = null
    private var chatbox: ChatboxBridge? = null
    private var wheel: TranslateWheel? = null
    private var overlay: TranslateOverlay? = null
    private var xrUi: TranslateXrUi? = null
    private var actions: TranslateActions? = null

    private val service = object : TranslationUiApi {

        override suspend fun state(): TranslationSnapshot = readSnapshot()

        override suspend fun settings(): TranslationSettings =
            engineHost?.settings ?: TranslationSettings()

        override suspend fun saveSettings(settings: TranslationSettings) {
            applySettings(settings)
        }

        override suspend fun start(): String = startTranslation()

        override suspend fun stop() {
            stopTranslation()
        }

        override suspend fun openConsole(): String = openConsoleInternal()
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        context.ui.register(PAGE)
        context.ui.provide(TranslationUiDispatcher(service))
    }

    override fun onEnable() {
        val context = this.context ?: return
        if (engineHost != null) return
        val vrcPanel = runCatching { context.vrcPanelPlugin }.getOrElse {
            throw IllegalStateException("OVR Translate 需要同进程加载 vrc-panel 插件：${it.message}")
        }
        panel = vrcPanel
        xrUiHost = runCatching { context.keelXrUiPluginOrNull }.getOrNull()

        val host = EngineHost(context)
        host.initialize()
        engineHost = host

        val wheelService = TranslateWheel(
            settingsProvider = { host.settings },
            panelProvider = { panel },
            xrHostProvider = { xrUiHost },
            panelShownProvider = { xrUi?.isPanelShown ?: false },
            settingsShownProvider = { xrUi?.isSettingsShown ?: false },
        )
        wheel = wheelService
        val overlayService = TranslateOverlay()
        overlay = overlayService
        val chatboxBridge = ChatboxBridge(context)
        chatbox = chatboxBridge
        val ui = TranslateXrUi(
            ctx = context,
            settingsProvider = { host.settings },
            stageSettings = { host.stageSettings(it) },
            applySettings = { applySettings(it) },
            xrHostProvider = { xrUiHost },
            snapshotProvider = { readSnapshot() },
            scalarsProvider = { snapshot -> overlayService.scalars(snapshot) },
            overlaySync = { snapshot ->
                panel?.let { target -> overlayService.sync(target, snapshot, host.settings) }
            },
            wheelSync = { running -> wheelService.sync(running) },
            onAction = { action -> actions?.handleUiAction(action) },
        )
        xrUi = ui
        actions = TranslateActions(
            settingsProvider = { host.settings },
            panelProvider = { panel },
            wheel = wheelService,
            xrUiProvider = { ui },
            hasEngineProvider = { host.engine != null },
            isRunningProvider = { host.isRunning() },
            startTranslation = { startTranslation() },
            stopTranslation = { stopTranslation() },
            applySettings = { applySettings(it) },
            openConsole = { openConsoleInternal() },
        )

        val engineApi = host.engine
            ?: throw IllegalStateException("原生引擎尚未就绪")
        chatboxBridge.attach(engineApi, vrcPanel)
        ui.start()
        Log.info("OVR Translate 引擎与界面已启动")
    }

    override fun onDisable() {
        val ctx = context
        xrUi?.stop()
        xrUi = null
        actions = null
        chatbox?.stop()
        chatbox = null
        overlay?.reset()
        overlay = null
        val currentHost = engineHost
        engineHost = null
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        val currentPanel = panel
        panel = null
        wheel?.reset()
        wheel = null
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.unregisterWindow(SURFACE_KEY) }
                    .onFailure { Log.warn("注销翻译面板窗口失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(SETTINGS_WINDOW_KEY) }
                    .onFailure { Log.warn("注销翻译设置窗口失败：${it.message}") }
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
        currentHost?.shutdown()
        ctx?.ui?.unprovide("translation")
        ctx?.ui?.unregister(PAGE.id)
        Log.info("OVR Translate 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_EVENT) {
            val event = XrHostProtocol.decodeWindowEvent(message.payload) ?: return ByteArray(0)
            if (event.key == SURFACE_KEY || event.key == SETTINGS_WINDOW_KEY) xrUi?.postWindow(event)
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
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_INPUT) {
            val event = XrHostProtocol.decodeWindowInputEvent(message.payload)
            if (event != null && (event.key == SURFACE_KEY || event.key == SETTINGS_WINDOW_KEY)) {
                xrUi?.postWindowInput(event)
            }
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}）")
                when {
                    event.action == "toggle" || event.slotId == WHEEL_KEY || event.slotId == "vrc-translate.open" ->
                        xrUi?.postAction(ACTION_WHEEL_TOGGLE)
                    event.action == "cycle-remote" -> xrUi?.postAction(ACTION_WHEEL_REMOTE)
                    event.action == "cycle-output" -> xrUi?.postAction(ACTION_WHEEL_OUTPUT)
                    event.action == "toggle-panel" || event.slotId == TranslateWheel.PANEL_SLOT_ID ->
                        xrUi?.postAction(ACTION_TOGGLE_PANEL)
                    event.action == "toggle-settings" || event.slotId == TranslateWheel.SETTINGS_SLOT_ID ->
                        xrUi?.postAction(ACTION_TOGGLE_SETTINGS)
                    event.action == "open-window" -> xrUi?.postAction(ACTION_TOGGLE_SETTINGS)
                }
            }
            return ByteArray(0)
        }
        if (message.channel == WHEEL_EVENT_CHANNEL) {
            val event = runCatching {
                json.decodeFromString(VrcPanelWheelEvent.serializer(), message.payload.decodeToString())
            }.getOrNull() ?: return ByteArray(0)
            when (event.key) {
                WHEEL_KEY, "vrc-translate.open" -> xrUi?.postAction(ACTION_WHEEL_TOGGLE)
                "vrc-translate.remote-language" -> xrUi?.postAction(ACTION_WHEEL_REMOTE)
                "vrc-translate.output-language" -> xrUi?.postAction(ACTION_WHEEL_OUTPUT)
                TranslateWheel.PANEL_SLOT_ID -> xrUi?.postAction(ACTION_TOGGLE_PANEL)
                TranslateWheel.SETTINGS_SLOT_ID -> xrUi?.postAction(ACTION_TOGGLE_SETTINGS)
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

    private fun readSnapshot(): TranslationSnapshot {
        val host = engineHost ?: return TranslationSnapshot(note = "引擎尚未启动")
        if (host.engine == null) return TranslationSnapshot(note = "引擎尚未启动")
        val base = host.snapshot()
        return base.copy(
            overlayConnected = (overlay?.overlayConnected == true) || (xrUi?.isWindowReady == true),
            overlayError = overlay?.error.orEmpty(),
        )
    }

    private suspend fun startTranslation(): String {
        val host = engineHost ?: return "原生引擎尚未就绪"
        val error = host.startEngine()
        if (error.isNotBlank()) return error
        wheel?.sync(true)
        return ""
    }

    private suspend fun stopTranslation() {
        val host = engineHost ?: return
        host.stopEngine()
        wheel?.sync(false)
    }

    private fun applySettings(next: TranslationSettings) {
        val host = engineHost ?: return
        host.applySettings(next)
        val ctx = context ?: return
        ctx.scope.launch(ctx.dispatchers.io) {
            runCatching { wheel?.sync(host.isRunning()) }
                .onFailure { Log.error("同步翻译轮盘状态失败", cause = it) }
        }
    }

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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("打开 Keel 终端失败", cause = e)
            e.message ?: "打开终端失败"
        }
    }

    companion object {
        const val SURFACE_KEY = "vrc-translate.main"
        const val SETTINGS_WINDOW_KEY = "vrc-translate.settings"
        private const val DESKTOP_PAGE_KEY = "vrc-translate.main"
        private const val PLUGIN_ID = "vrc-translate"
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_KEY = "vrc-translate.toggle"
        private const val ACTION_TOGGLE_PANEL = "toggle-panel"
        private const val ACTION_TOGGLE_SETTINGS = "toggle-settings"
        private const val ACTION_WHEEL_TOGGLE = "wheel-toggle"
        private const val ACTION_WHEEL_REMOTE = "wheel-remote"
        private const val ACTION_WHEEL_OUTPUT = "wheel-output"

        val PAGE = UiPage(
            id = "main",
            title = "OVR Translate",
            order = 20,
            entry = "index.html",
        )
    }
}
