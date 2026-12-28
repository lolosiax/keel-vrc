package moe.lolosia.vrcft

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.vrcft.action.VrcftActions
import moe.lolosia.vrcft.api.VrcftUiApi
import moe.lolosia.vrcft.api.VrcftUiDispatcher
import moe.lolosia.vrcft.host.HostSupervisor
import moe.lolosia.vrcft.host.VrcftDotnet
import moe.lolosia.vrcft.model.VrcftRegistryState
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.osc.OscBridge
import moe.lolosia.vrcft.registry.RegistryService
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcft.wheel.VrcftWheel
import moe.lolosia.vrcft.xr.VrcftXrUi
import moe.lolosia.vrcpanel.api.VrcPanelWheelEvent
import moe.lolosia.vrcpanel.VrcPanelPlugin
import moe.lolosia.vrcpanel.vrcPanelPluginOrNull

/**
 * VRC VRCFT 的 keel 入口：作为 vrc-panel 的扩展插件加载。
 *
 * 启用时从插件资源释放薄 C# 宿主（加载官方 VRCFaceTracking.Core.dll），必要时先自动下载安装 .NET 运行时，
 * 自动分配本机 OSC 端口经启动参数传给宿主（不读写 VRCFT 的 LocalSettings.json），再把收到的
 * `/avatar/parameters/` 参数经 vrc-panel-api（@PublicApi）复用 VRC Panel 的 OSC 通道转发给 VRChat；
 * 具体宿主/OSC/注册表/界面/动作逻辑分布在对应子包服务中，本类只保留生命周期与契约门面。
 */
@KeelPluginMain
class VrcftPlugin : Plugin {

    private val json = Json { ignoreUnknownKeys = true }

    private var context: PluginContext? = null
    private var state = VrcftState()
    @Volatile
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
    private var supervisor: HostSupervisor? = null
    private var osc: OscBridge? = null
    private var registry: RegistryService? = null
    private var wheel: VrcftWheel? = null
    private var xrUi: VrcftXrUi? = null
    private var actions: VrcftActions? = null
    private var pollJob: Job? = null
    private var stateErrorSignature = ""

    private val service = object : VrcftUiApi {

        override suspend fun state(): VrcftSnapshot = buildSnapshot()

        override suspend fun settings(): VrcftSettings = state.settings

        override suspend fun saveSettings(settings: VrcftSettings) {
            saveSettingsInternal(settings)
        }

        override suspend fun openConsole(): String = openConsoleInternal()

        override suspend fun moduleAction(command: String): String =
            registry?.moduleAction(command) ?: "模块库通道尚未就绪"
    }

    private suspend fun buildSnapshot(): VrcftSnapshot {
        val supervisorRef = supervisor
        val oscRef = osc
        val registryRef = registry
        val liveRuntime = supervisorRef?.currentRuntime?.takeIf { it.isRunning() }
        val hostStatus = registryRef?.loadHostStatus(liveRuntime)
        val logs = buildList {
            addAll(state.logLines())
            val tail = registryRef?.hostLogTail().orEmpty()
            if (tail.isNotEmpty()) {
                add("──── VRCFT 运行时日志 ────")
                addAll(tail)
            }
        }
        val parameters = oscRef?.parameterView() ?: OscBridge.ParameterView(0, emptyList(), emptyList())
        return VrcftSnapshot(
            enabled = state.settings.enabled,
            panelAvailable = state.panelAvailable,
            avatarId = state.avatarId,
            status = state.status,
            lastError = listOf(
                state.avatarError,
                state.runtimeError,
                state.forwardError,
                oscRef?.receiverLastError.orEmpty(),
            ).firstOrNull { it.isNotBlank() }.orEmpty(),
            provisioning = state.provisioning,
            provisioningMessage = state.provisioningMessage,
            provisioningProgress = state.provisioningProgress,
            dotnetRuntime = state.dotnetLabel,
            runtimeRunning = liveRuntime != null,
            runtimePid = liveRuntime?.pid ?: 0,
            listening = oscRef?.listening == true,
            listenPort = oscRef?.boundPort ?: 0,
            packetsReceived = oscRef?.receiverPacketsReceived ?: 0L,
            lastPacketAgeMs = oscRef?.lastPacketAgeMs ?: -1L,
            parameterCount = parameters.count,
            parametersReceived = oscRef?.parametersReceived ?: 0L,
            parametersForwarded = oscRef?.parametersForwarded ?: 0L,
            recentParameters = parameters.recent,
            parameters = parameters.all,
            logs = logs,
            modules = hostStatus?.modules.orEmpty(),
            hostStatusReady = hostStatus != null,
            trackingActive = hostStatus?.trackingActive == true,
            eyeTrackingActive = hostStatus?.eyeTrackingActive == true,
            faceTrackingActive = hostStatus?.faceTrackingActive == true,
            moduleImages = registryRef?.loadModuleImages(liveRuntime != null).orEmpty(),
            registry = registryRef?.loadRegistry(liveRuntime != null) ?: VrcftRegistryState(loading = false),
        )
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        context.ui.register(PAGE)
        context.ui.provide(VrcftUiDispatcher(service))
    }

    override fun onEnable() {
        val ctx = context ?: return
        state = VrcftState()
        state.settings = runCatching { ctx.config.read(VrcftSettings.serializer(), SECTION) }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存设置，使用默认值")
                } else {
                    Log.error("读取 VRCFT 设置失败", cause = it)
                }
            }
            .getOrElse { VrcftSettings() }
        // PublicApi 目录查找只能在 Worker 线程做；onEnable 已在 Worker 线程，先取一次代理，
        // 后续 suspend 方法自身走异步桥，可以在 IO 协程里轮询。
        panel = runCatching { ctx.vrcPanelPluginOrNull }
            .onFailure { Log.error("查找 VRC Panel 插件代理失败", cause = it) }
            .getOrNull()
        xrUiHost = runCatching { ctx.keelXrUiPluginOrNull }
            .onFailure { Log.error("查找 keel-xr-ui 宿主代理失败", cause = it) }
            .getOrNull()
        if (xrUiHost != null) {
            Log.info("已接入 keel-xr-ui 宿主：面捕轮盘项改由系统轮盘渲染")
        }
        state.disabled = false
        state.dotnetLabel = VrcftDotnet.findInstalled(ctx.dataDir)?.let { runtimeLabel(it) }
            ?: "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时（启用后自动下载 ${VrcftDotnet.RUNTIME_VERSION}）"

        val oscBridge = OscBridge(ctx, state) { panel }
        osc = oscBridge
        val registryService = RegistryService { supervisor?.isRuntimeRunning() == true }
        registry = registryService
        val wheelService = VrcftWheel(state, { panel }, { xrUiHost })
        wheel = wheelService
        val hostSupervisor = HostSupervisor(
            ctx = ctx,
            state = state,
            osc = oscBridge,
            registry = registryService,
            wheel = wheelService,
            panelProvider = { panel },
            onPanelResolved = { panel = it },
        )
        supervisor = hostSupervisor
        val xr = VrcftXrUi(
            ctx = ctx,
            state = state,
            xrHostProvider = { xrUiHost },
            snapshotProvider = { buildSnapshot() },
            moduleAction = { command -> registryService.moduleAction(command) },
            onAction = { action, arg -> actions?.handleUiAction(action, arg) },
        )
        xrUi = xr
        actions = VrcftActions(
            state = state,
            registry = registryService,
            supervisor = hostSupervisor,
            panelProvider = { panel },
            xrUiProvider = { xr },
            applySettings = { applySettings(it) },
            saveSettings = { saveSettingsInternal(it) },
            openConsole = { openConsoleInternal() },
        )

        pollJob?.cancel()
        pollJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                try {
                    supervisor?.refreshPanelState()
                    stateErrorSignature = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val signature = "${e::class.simpleName}|${e.message}"
                    if (signature != stateErrorSignature) {
                        stateErrorSignature = signature
                        Log.error("刷新 VRCFT 插件状态失败", cause = e)
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
        xr.start()
        Log.info("VRC VRCFT 已启用（enabled=${state.settings.enabled}）")
        state.appendLog("VRC VRCFT 已启用（enabled=${state.settings.enabled}）")
    }

    override fun onDisable() {
        state.disabled = true
        pollJob?.cancel()
        pollJob = null
        xrUi?.stop()
        xrUi = null
        actions = null
        val hostSupervisor = supervisor
        supervisor = null
        osc?.stop()
        osc = null
        val registryRef = registry
        registry = null
        val wheelService = wheel
        wheel = null
        val currentPanel = panel
        panel = null
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除面捕轮盘声明失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(VrcftXrUi.VR_WINDOW_KEY) }
                    .onFailure { Log.warn("注销 VRCFT VR 窗口失败：${it.message}") }
            }
        }
        if (currentPanel != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentPanel.unregisterWheelEntry(VrcftWheel.WHEEL_KEY) }
                    .onFailure { Log.warn("注销面捕轮盘项失败：${it.message}") }
            }
        }
        hostSupervisor?.shutdown()
        registryRef?.clear()
        wheelService?.reset()
        context?.ui?.unprovide("vrcft")
        context?.ui?.unregister(PAGE.id)
        Log.info("VRC VRCFT 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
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
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}）")
                val ctx = context
                if (ctx != null) {
                    if (event.action == ACTION_OPEN_WINDOW) {
                        ctx.scope.launch(ctx.dispatchers.io) {
                            xrUi?.requestOpenVrWindow()
                            Log.info("已请求打开 VRCFT VR 窗口：${VrcftXrUi.VR_WINDOW_KEY}")
                        }
                    } else {
                        ctx.scope.launch(ctx.dispatchers.io) { actions?.toggleEnabledFromWheel() }
                    }
                } else {
                    Log.warn("轮盘切换面捕失败：插件尚未就绪")
                }
            }
            return ByteArray(0)
        }
        if (message.channel != WHEEL_EVENT_CHANNEL) return null
        val event = runCatching {
            json.decodeFromString(VrcPanelWheelEvent.serializer(), message.payload.decodeToString())
        }.getOrNull() ?: return ByteArray(0)
        if (event.key == WHEEL_KEY && event.action == WHEEL_ACTION) {
            val ctx = context
            if (ctx != null) {
                ctx.scope.launch(ctx.dispatchers.io) { actions?.toggleEnabledFromWheel() }
            } else {
                Log.warn("轮盘切换面捕失败：插件尚未就绪")
            }
        }
        return ByteArray(0)
    }

    private fun applySettings(next: VrcftSettings) {
        val ctx = context ?: return
        state.settings = next
        runCatching {
            ctx.config.write(VrcftSettings.serializer(), state.settings, SECTION)
            ctx.config.save()
        }.onFailure {
            Log.error("保存 VRCFT 设置失败", cause = it)
        }
    }

    private suspend fun saveSettingsInternal(next: VrcftSettings) {
        applySettings(next)
        supervisor?.refreshPanelState()
        wheel?.sync()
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
        } catch (e: Throwable) {
            Log.error("打开 Keel 终端失败", cause = e)
            e.message ?: "打开终端失败"
        }
    }

    private fun runtimeLabel(install: VrcftDotnet.Install): String =
        if (install.local) "本地安装 .NET ${install.version}" else "系统 .NET ${install.version}"

    companion object {
        const val SECTION = "vrcft"
        private const val PLUGIN_ID = "vrc-vrcft"
        private const val DESKTOP_PAGE_KEY = "vrc-vrcft/main"
        private const val VR_WINDOW_KEY = "vrc-vrcft.main"
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_KEY = "vrc-vrcft.toggle"
        private const val WHEEL_ACTION = "toggle"
        private const val ACTION_OPEN_WINDOW = "open-window"
        private const val POLL_INTERVAL_MS = 2000L

        val PAGE = UiPage(
            id = "main",
            title = "VRC VRCFT",
            order = 40,
            entry = "index.html",
        )
    }
}
