package moe.lolosia.vrcft.plugin

import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.round
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.DesktopInputEvent
import moe.lolosia.keelxr.api.DesktopInputType
import moe.lolosia.keelxr.api.DesktopPageDeclaration
import moe.lolosia.keelxr.api.DesktopPageEvent
import moe.lolosia.keelxr.api.DesktopPageEventType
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
import moe.lolosia.keelxr.ui.window.WindowChromeMetrics
import moe.lolosia.keelxr.plugin.KeelXrDesktopPlugin
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrDesktopPluginOrNull
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.keelxr.ui.graphics.DisplayListCodec
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.vrcft.api.VrcftUiApi
import moe.lolosia.vrcft.api.VrcftUiDispatcher
import moe.lolosia.vrcft.model.VrcftHostStatus
import moe.lolosia.vrcft.model.VrcftParameterValue
import moe.lolosia.vrcft.model.VrcftRegistryState
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcpanel.api.VrcPanelAvatarInfo
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.api.VrcPanelWheelEvent
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPluginOrNull

/**
 * VRC VRCFT 的 keel 入口：作为 vrc-panel 的扩展插件加载。
 *
 * 启用时从插件资源释放薄 C# 宿主（加载官方 VRCFaceTracking.Core.dll），必要时先自动下载安装 .NET 运行时，
 * 自动分配本机 OSC 端口经启动参数传给宿主（不读写 VRCFT 的 LocalSettings.json），再把收到的
 * `/avatar/parameters/` 参数经 vrc-panel-api（@PublicApi）复用 VRC Panel 的 OSC 通道转发给 VRChat；
 * 控制面板统一在 Keel 控制台。
 */
@KeelPluginMain
class VrcftPlugin : Plugin {

    private var context: PluginContext? = null
    @Volatile
    private var settings = VrcftSettings()
    @Volatile
    private var status = ""
    @Volatile
    private var avatarError = ""
    @Volatile
    private var runtimeError = ""
    @Volatile
    private var forwardError = ""
    @Volatile
    private var avatarId = ""
    @Volatile
    private var avatarName = ""
    @Volatile
    private var wheelLabel = ""
    @Volatile
    private var wheelErrorNoted = false
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
    @Volatile
    private var xrWheelErrorNoted = false
    private var xrWheelSign = ""
    @Volatile
    private var panelAvailable = false
    @Volatile
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var receiver: VrcftOscReceiver? = null
    @Volatile
    private var runtime: VrcftRuntime? = null
    @Volatile
    private var bridgeLogged = false
    @Volatile
    private var firstPacketLogged = false
    @Volatile
    private var parametersReceived = 0L
    @Volatile
    private var parametersForwarded = 0L
    @Volatile
    private var forceRelevantSent = false
    @Volatile
    private var disabled = false
    @Volatile
    private var provisioning = false
    @Volatile
    private var provisioningMessage = ""
    @Volatile
    private var provisioningProgress = -1
    @Volatile
    private var dotnetLabel = ""
    @Volatile
    private var runtimeDir = ""
    @Volatile
    private var hostLogFile = ""
    @Volatile
    private var moduleImageFile = ""
    @Volatile
    private var hostStatusFile = ""
    @Volatile
    private var cachedModuleImages: Map<String, String> = emptyMap()
    @Volatile
    private var moduleImagesSize: Long = -1L
    @Volatile
    private var moduleImagesCheckedAt: TimeMark? = null
    @Volatile
    private var registryFile = ""
    @Volatile
    private var registryCommandsDir = ""
    @Volatile
    private var registryUploadsDir = ""
    @Volatile
    private var logBuffer: List<String> = emptyList()
    private var installer: VrcftDotnetInstaller? = null
    private var runtimeStartedAt: TimeMark? = null
    private var provisionFailedAt: TimeMark? = null
    private var runtimeFailCount = 0
    private var restartNotBefore: TimeMark? = null
    private var restartDelayMs = 0L
    private var commandSeq = 0L
    private val lifecycleMutex = Mutex()
    private val pendingMutex = Mutex()
    private val commandMutex = Mutex()
    private val pendingPackets = LinkedHashMap<String, ByteArray>()
    private val latest = LinkedHashMap<String, VrcPanelOscMessage>()
    private var pollJob: Job? = null
    private var flushJob: Job? = null
    private var provisionJob: Job? = null

    private sealed interface UiEvent {
        class DesktopInput(val event: DesktopInputEvent) : UiEvent
        class DesktopPage(val event: DesktopPageEvent) : UiEvent
        class Window(val event: WindowEvent) : UiEvent
        class WindowInput(val event: WindowInputEvent) : UiEvent
        class Action(val action: String, val arg: String) : UiEvent
    }

    private val uiEvents = Channel<UiEvent>(Channel.UNLIMITED)
    private var xrUiJob: Job? = null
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

    private val service = object : VrcftUiApi {

        override suspend fun state(): VrcftSnapshot {
            val current = receiver
            val (count, recentLines, allValues) = pendingMutex.withLock {
                val entries = latest.entries.toList()
                val recent = entries.takeLast(RECENT_LIMIT).map { (address, message) ->
                    formatParameter(address, message)
                }
                val all = entries
                    .map { (address, message) -> VrcftParameterValue(parameterName(address), formatValue(message)) }
                    .sortedBy { it.name }
                Triple(latest.size, recent, all)
            }
            val liveRuntime = runtime?.takeIf { it.isRunning() }
            val hostStatus = loadHostStatus(liveRuntime)
            val logs = buildList {
                addAll(logBuffer)
                val tail = VrcftTextFile.readTail(hostLogFile, HOST_LOG_TAIL_BYTES, HOST_LOG_TAIL_LINES)
                if (tail.isNotEmpty()) {
                    add("──── VRCFT 运行时日志 ────")
                    addAll(tail)
                }
            }
            return VrcftSnapshot(
                enabled = settings.enabled,
                panelAvailable = panelAvailable,
                avatarId = avatarId,
                status = status,
                lastError = listOf(avatarError, runtimeError, forwardError, current?.lastError.orEmpty())
                    .firstOrNull { it.isNotBlank() }
                    .orEmpty(),
                provisioning = provisioning,
                provisioningMessage = provisioningMessage,
                provisioningProgress = provisioningProgress,
                dotnetRuntime = dotnetLabel,
                runtimeRunning = liveRuntime != null,
                runtimePid = liveRuntime?.pid ?: 0,
                listening = current?.listening == true,
                listenPort = current?.boundPort ?: 0,
                packetsReceived = current?.packetsReceived ?: 0L,
                lastPacketAgeMs = current?.lastPacketAgeMs() ?: -1L,
                parameterCount = count,
                parametersReceived = parametersReceived,
                parametersForwarded = parametersForwarded,
                recentParameters = recentLines,
                parameters = allValues,
                logs = logs,
                modules = hostStatus?.modules.orEmpty(),
                hostStatusReady = hostStatus != null,
                trackingActive = hostStatus?.trackingActive == true,
                eyeTrackingActive = hostStatus?.eyeTrackingActive == true,
                faceTrackingActive = hostStatus?.faceTrackingActive == true,
                moduleImages = loadModuleImages(liveRuntime != null),
                registry = loadRegistry(liveRuntime != null),
            )
        }

        override suspend fun settings(): VrcftSettings = this@VrcftPlugin.settings

        override suspend fun saveSettings(settings: VrcftSettings) {
            applySettings(settings)
            refreshPanelState()
            updateWheelEntry()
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

        @OptIn(ExperimentalEncodingApi::class)
        override suspend fun moduleAction(command: String): String {
            val text = command.trim()
            if (text.isEmpty()) return "命令为空"
            if (runtime?.isRunning() != true) return "内嵌 VRCFT 未运行"
            val dir = registryCommandsDir
            if (dir.isBlank()) return "模块库通道尚未就绪"
            VrcftTextFile.mkdirs(dir)
            val payload = if (text.startsWith(UPLOAD_ZIP_PREFIX)) {
                val parts = text.split('|', limit = 3)
                if (parts.size < 3) return "安装包数据不完整"
                val name = sanitizeZipName(parts[1])
                val bytes = runCatching { Base64.Default.decode(parts[2]) }.getOrElse { return "安装包解码失败" }
                val uploads = registryUploadsDir
                if (uploads.isBlank()) return "上传目录尚未就绪"
                VrcftTextFile.mkdirs(uploads)
                val zipPath = "$uploads\\$name"
                if (!VrcftTextFile.writeBytes(zipPath, bytes)) return "写入安装包失败"
                "installzip|$zipPath"
            } else {
                text
            }
            return commandMutex.withLock {
                commandSeq += 1
                // 每个命令一个唯一文件，宿主按文件名顺序消费，避免连续操作互相覆盖
                val file = "$dir\\${commandSeq.toString().padStart(8, '0')}.txt"
                if (VrcftTextFile.writeTextAtomic(file, payload)) "" else "写入模块库命令失败"
            }
        }
    }

    override fun onLoad(context: PluginContext) {
        this.context = context
        context.ui.register(PAGE)
        context.ui.provide(VrcftUiDispatcher(service))
    }

    override fun onEnable() {
        val ctx = context ?: return
        settings = runCatching { ctx.config.read(VrcftSettings.serializer(), SECTION) }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存设置，使用默认值")
                } else {
                    Log.warn("读取设置失败：${it::class.simpleName} ${it.message}")
                }
            }
            .getOrElse { VrcftSettings() }
        // PublicApi 目录查找只能在 Worker 线程做；onEnable 已在 Worker 线程，先取一次代理，
        // 后续 suspend 方法自身走异步桥，可以在 IO 协程里轮询。
        panel = runCatching { ctx.vrcPanelPluginOrNull }.getOrNull()
        xrUiHost = runCatching { ctx.keelXrUiPluginOrNull }.getOrNull()
        if (xrUiHost != null) {
            Log.info("已接入 keel-xr-ui 宿主：面捕轮盘项改由系统轮盘渲染")
        }
        disabled = false
        provisioning = false
        provisioningMessage = ""
        provisioningProgress = -1
        runtimeDir = ""
        hostLogFile = ""
        moduleImageFile = ""
        hostStatusFile = ""
        cachedModuleImages = emptyMap()
        moduleImagesSize = -1L
        moduleImagesCheckedAt = null
        registryFile = ""
        registryCommandsDir = ""
        registryUploadsDir = ""
        logBuffer = emptyList()
        commandSeq = 0L
        resetRestartBackoff()
        dotnetLabel = VrcftDotnet.findInstalled(ctx.dataDir)?.let { runtimeLabel(it) }
            ?: "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时（启用后自动下载 ${VrcftDotnet.RUNTIME_VERSION}）"
        pollJob?.cancel()
        pollJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                refreshPanelState()
                delay(2000)
            }
        }
        startDesktopUi(ctx)
        Log.info("VRC VRCFT 已启用（enabled=${settings.enabled}）")
        appendLog("VRC VRCFT 已启用（enabled=${settings.enabled}）")
    }

    override fun onDisable() {
        disabled = true
        pollJob?.cancel()
        pollJob = null
        xrUiJob?.cancel()
        xrUiJob = null
        flushJob?.cancel()
        flushJob = null
        cancelProvisioning()
        runtime?.stop()
        runtime = null
        runtimeStartedAt = null
        resetRestartBackoff()
        receiver?.stop()
        receiver = null
        val currentPanel = panel
        panel = null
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
        lastSyncedEnabled = null
        wheelLabel = ""
        wheelErrorNoted = false
        xrWheelSign = ""
        xrWheelErrorNoted = false
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除面捕轮盘声明失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(VR_WINDOW_KEY) }
                    .onFailure { Log.warn("注销 VRCFT VR 窗口失败：${it.message}") }
            }
        }
        if (currentDesktopHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentDesktopHost.unregisterDesktopPage(DESKTOP_PAGE_KEY) }
                    .onFailure { Log.warn("注销 VRCFT 桌面页面失败：${it.message}") }
            }
        }
        if (currentPanel != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentPanel.unregisterWheelEntry(WHEEL_KEY) }
                    .onFailure { Log.warn("注销面捕轮盘项失败：${it.message}") }
            }
        }
        context?.ui?.unprovide("vrcft")
        context?.ui?.unregister(PAGE.id)
        Log.info("VRC VRCFT 已停止")
    }

    /** 轮盘「扩展」扇区被选中：切换面捕启停并同步标签。 */
    override fun onMessage(message: Message): ByteArray? {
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
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}）")
                val ctx = context
                if (ctx != null) {
                    if (event.action == ACTION_OPEN_WINDOW) {
                        ctx.scope.launch(ctx.dispatchers.io) {
                            vrOpenRequested = true
                            vrWindowClosed = false
                            Log.info("已请求打开 VRCFT VR 窗口：$VR_WINDOW_KEY")
                        }
                    } else {
                        ctx.scope.launch(ctx.dispatchers.io) { toggleEnabledFromWheel() }
                    }
                } else {
                    Log.warn("轮盘切换面捕失败：插件尚未就绪")
                }
            }
            return ByteArray(0)
        }
        if (message.channel != WHEEL_EVENT_CHANNEL) return null
        val event = runCatching {
            JSON.decodeFromString(VrcPanelWheelEvent.serializer(), message.payload.decodeToString())
        }.getOrNull() ?: return ByteArray(0)
        if (event.key == WHEEL_KEY && event.action == WHEEL_ACTION) {
            val ctx = context
            if (ctx != null) {
                ctx.scope.launch(ctx.dispatchers.io) { toggleEnabledFromWheel() }
            } else {
                Log.warn("轮盘切换面捕失败：插件尚未就绪")
            }
        }
        return ByteArray(0)
    }

    private suspend fun toggleEnabledFromWheel() {
        val next = settings.copy(enabled = !settings.enabled)
        applySettings(next)
        if (vrWindowClosed) {
            vrOpenRequested = true
            vrWindowClosed = false
        }
        desktopScreen?.markSettingsSaved()
        vrScreen?.markSettingsSaved()
        refreshPanelState()
        updateWheelEntry()
        val state = if (next.enabled) "开启" else "关闭"
        runCatching { panel?.showToast("面捕：$state", 1800) }
            .onFailure { Log.warn("显示面捕 Toast 失败：${it.message}") }
        Log.info("轮盘切换面捕：$state")
        appendLog("轮盘切换面捕：$state")
    }

    /** 注册/更新轮盘扩展项标签（面捕：开/关）；标签未变化时不重复调用。 */
    private suspend fun updateWheelEntry() {
        val label = if (settings.enabled) "面捕：开" else "面捕：关"
        if (xrUiHost != null) {
            syncXrWheelDeclaration(label)
            return
        }
        val current = panel ?: return
        if (label == wheelLabel) return
        val error = runCatching {
            current.registerWheelEntry(
                VrcPanelWheelEntry(key = WHEEL_KEY, label = label, action = WHEEL_ACTION),
            )
        }.getOrElse { it.message ?: "注册轮盘项失败" }
        if (error.isBlank()) {
            wheelLabel = label
            wheelErrorNoted = false
            runCatching {
                current.updateWheelMenu(
                    VrcPanelWheelMenu(
                        id = "vrc-vrcft.open",
                        label = "面捕设置",
                        description = label,
                        icon = "bi-emoji-smile",
                    ),
                )
            }.onFailure { Log.warn("更新面捕轮盘菜单失败：${it.message}") }
        } else if (!wheelErrorNoted) {
            wheelErrorNoted = true
            Log.warn("注册面捕轮盘项失败：$error")
        }
    }

    /** 把面捕轮盘槽位同步到 keel-xr 系统轮盘；标题未变化时不重复提交。 */
    private suspend fun syncXrWheelDeclaration(label: String) {
        val host = xrUiHost ?: return
        if (label == xrWheelSign) return
        val declaration = WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-vrcft.open",
                    title = "面捕设置",
                    iconId = "default",
                    order = 50,
                    action = WHEEL_ACTION,
                    payload = label,
                    children = listOf(
                        WheelSlot(
                            id = "vrc-vrcft.toggle",
                            title = label,
                            iconId = "default",
                            order = 0,
                            action = WHEEL_ACTION,
                            payload = label,
                        ),
                        WheelSlot(
                            id = "vrc-vrcft.window",
                            title = "设置",
                            iconId = "default",
                            order = 1,
                            action = ACTION_OPEN_WINDOW,
                            payload = label,
                        ),
                    ),
                ),
            ),
        )
        val error = runCatching { host.updateWheelDeclaration(declaration) }
            .getOrElse { it.message ?: "更新轮盘声明失败" }
        if (error.isBlank()) {
            xrWheelSign = label
            xrWheelErrorNoted = false
        } else if (!xrWheelErrorNoted) {
            xrWheelErrorNoted = true
            Log.warn("更新面捕轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    /** 通过 vrc-panel-api 的 PublicApi 访问器读取 VRC Panel 的当前模型；提供者缺席时降级。 */
    private suspend fun refreshPanelState() {
        val ctx = context ?: return
        val current = panel ?: ctx.onWorker { ctx.vrcPanelPluginOrNull }?.also { panel = it }
        if (current == null) {
            panelAvailable = false
            bridgeLogged = false
            avatarId = ""
            avatarName = ""
            avatarError = ""
            status = "未找到 VRC Panel 插件（依赖 vrc-panel）"
            lifecycleMutex.withLock {
                cancelProvisioning()
                stopRuntimeState()
                resetRestartBackoff()
            }
            return
        }
        panelAvailable = true
        val failure = runCatching { current.currentAvatar() }
        if (failure.isFailure) {
            avatarId = ""
            avatarName = ""
            avatarError = failure.exceptionOrNull()?.message ?: "读取 VRC Panel 模型信息失败"
        } else {
            val info = failure.getOrDefault(VrcPanelAvatarInfo())
            avatarId = info.id
            avatarName = info.name
            avatarError = ""
        }
        if (avatarError.isBlank() && !bridgeLogged) {
            bridgeLogged = true
            val label = avatarName.ifBlank { avatarId }.ifBlank { "无" }
            Log.info("已连接 VRC Panel 插件（当前模型：$label）")
            appendLog("已连接 VRC Panel 插件（当前模型：$label）")
        }
        lifecycleMutex.withLock {
            checkRuntimeHealth()
            syncRuntimeState()
            if (runtime != null) sendRuntimeControls()
        }
        status = buildStatus()
        updateWheelEntry()
    }

    /** 宿主进程退出时清理本次运行；短时间内反复崩溃则退避，避免每 2 秒重启打转。 */
    private suspend fun checkRuntimeHealth() {
        val current = runtime ?: return
        if (current.isRunning()) {
            if (runtimeFailCount > 0) {
                val elapsed = runtimeStartedAt?.elapsedNow()?.inWholeMilliseconds ?: 0L
                if (elapsed >= RUNTIME_STABLE_MS) resetRestartBackoff()
            }
            return
        }
        val pid = current.pid
        val lifetimeMs = runtimeStartedAt?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
        stopRuntimeState()
        if (lifetimeMs < RUNTIME_STABLE_MS) {
            deferRestartAfterFailure("内嵌 VRCFT 异常退出（PID=$pid）")
            Log.warn(runtimeError)
            appendLog(runtimeError)
        } else {
            resetRestartBackoff()
            runtimeError = "内嵌 VRCFT 进程已退出（PID=$pid）"
            Log.warn(runtimeError)
            appendLog(runtimeError)
        }
    }

    /** 按当前设置与桥接状态启停 .NET 运行时准备、内嵌 VRCFT 宿主、OSC 接收器与转发循环。 */
    private suspend fun syncRuntimeState() {
        val ctx = context ?: return
        val want = settings.enabled && panel != null && !disabled
        val alive = runtime?.isRunning() == true
        if (!want) {
            cancelProvisioning()
            if (runtime != null || receiver != null) stopRuntimeState()
            resetRestartBackoff()
            return
        }
        if (alive) return
        if (provisioning) return
        if (runtime != null) stopRuntimeState()

        val retryAt = restartNotBefore
        if (retryAt != null && retryAt.hasNotPassedNow()) {
            val remainingMs = (restartDelayMs - retryAt.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
            val remainingSec = ((remainingMs + 999) / 1000).coerceAtLeast(1)
            runtimeError = "内嵌 VRCFT 异常退出，${remainingSec} 秒后重试"
            return
        }
        restartNotBefore = null

        val dir = ensureRuntimeDir()
        if (dir.isBlank()) return
        val installed = VrcftDotnet.findInstalled(ctx.dataDir)
        if (installed == null) {
            val sinceFailure = provisionFailedAt?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
            if (sinceFailure < PROVISION_RETRY_MS) return
            startProvisioning(ctx, dir)
            return
        }
        provisionFailedAt = null
        dotnetLabel = runtimeLabel(installed)
        startRuntime(ctx, dir, installed)
    }

    private suspend fun ensureRuntimeDir(): String {
        runtimeDir.takeIf { it.isNotBlank() }?.let { return it }
        val ctx = context ?: return ""
        val dir = runCatching { ctx.onWorker { ctx.materialize("vrcft") } }
            .getOrElse {
                runtimeError = it.message ?: "释放内嵌 VRCFT 资源失败"
                appendLog(runtimeError)
                return ""
            }
        runtimeDir = dir
        return dir
    }

    /** 未检测到 .NET 运行时：后台下载、校验并解压到插件 dataDir，UI 期间展示等待状态。 */
    private fun startProvisioning(ctx: PluginContext, dir: String) {
        provisioning = true
        provisioningProgress = 0
        provisioningMessage = "正在下载 .NET ${VrcftDotnet.RUNTIME_VERSION} 运行时…"
        runtimeError = ""
        dotnetLabel = "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时，正在自动下载 ${VrcftDotnet.RUNTIME_VERSION}"
        val notice = "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时，开始自动下载 ${VrcftDotnet.RUNTIME_VERSION}"
        Log.info(notice)
        appendLog(notice)
        provisionJob?.cancel()
        provisionJob = ctx.scope.launch(ctx.dispatchers.io) {
            val dataDir = ctx.dataDir
            VrcftTextFile.mkdirs(dataDir)
            val install = VrcftDotnetInstaller(
                scriptPath = "$dir\\${VrcftDotnet.INSTALL_SCRIPT}",
                targetDir = VrcftDotnet.localDir(dataDir),
                partFile = VrcftDotnet.installPartFile(dataDir),
            )
            installer = install
            var success = false
            var failure = ""
            try {
                val startError = install.start()
                if (startError.isNotBlank()) {
                    failure = startError
                } else {
                    var exitCode = -1
                    while (isActive) {
                        val bytes = install.downloadedBytes()
                        if (bytes > 0) {
                            val percent = ((bytes * 100) / VrcftDotnet.RUNTIME_ZIP_BYTES).toInt().coerceIn(0, 99)
                            provisioningProgress = percent
                            provisioningMessage = if (percent >= 95) {
                                "正在校验并安装 .NET 运行时…"
                            } else {
                                "正在下载 .NET ${VrcftDotnet.RUNTIME_VERSION} 运行时…（$percent%）"
                            }
                        }
                        val result = install.poll(INSTALLER_POLL_MS)
                        if (result.done) {
                            exitCode = result.exitCode
                            break
                        }
                    }
                    if (!isActive) return@launch
                    if (exitCode != 0) {
                        failure = "安装 .NET 运行时失败（脚本退出码 $exitCode）"
                    } else if (VrcftDotnet.findLocal(dataDir) == null) {
                        failure = "安装 .NET 运行时失败：未找到 dotnet.exe"
                    } else {
                        success = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e.message ?: "安装 .NET 运行时失败"
            } finally {
                install.cancel()
                if (installer === install) installer = null
                provisioning = false
                if (success) {
                    provisioningProgress = 100
                    provisioningMessage = "运行时已就绪，正在启动 VRCFT…"
                    VrcftDotnet.findLocal(dataDir)?.let { dotnetLabel = runtimeLabel(it) }
                    val done = "已安装 .NET 运行时 ${VrcftDotnet.RUNTIME_VERSION}（本地目录）"
                    Log.info(done)
                    appendLog(done)
                } else {
                    provisioningProgress = -1
                    provisioningMessage = ""
                    if (isActive && failure.isNotBlank()) {
                        runtimeError = failure
                        provisionFailedAt = TimeSource.Monotonic.markNow()
                        Log.warn(failure)
                        appendLog(failure)
                    }
                }
            }
            if (success && isActive && !disabled) {
                runCatching { refreshPanelState() }
                    .onFailure { Log.warn("安装运行时后刷新状态失败：${it.message}") }
            }
        }
    }

    /** 启动 OSC 接收器与 VRCFT 无头宿主进程。 */
    private suspend fun startRuntime(ctx: PluginContext, dir: String, installed: VrcftDotnet.Install) {
        val nextReceiver = VrcftOscReceiver(
            ctx = ctx,
            port = 0,
            onMessages = { messages -> handleOscMessages(messages) },
            onStatusChanged = {},
        )
        nextReceiver.start()
        if (!nextReceiver.listening) {
            runtimeError = nextReceiver.lastError.ifBlank { "VRCFT OSC 接收器启动失败" }
            nextReceiver.stop()
            return
        }
        val outPort = nextReceiver.boundPort
        val inPort = VrcftOscReceiver.allocateLoopbackPort()
        if (inPort <= 0) {
            runtimeError = "无法分配 VRCFT 输入端口"
            nextReceiver.stop()
            return
        }
        receiver = nextReceiver
        val logFile = "$dir\\vrcft-host.log"
        val imageDir = "$dir\\module-images"
        val registryDir = "$dir\\registry"
        hostLogFile = logFile
        moduleImageFile = "$imageDir\\module-images.txt"
        hostStatusFile = VrcftRuntime.statusFilePath(dir)
        cachedModuleImages = emptyMap()
        moduleImagesSize = -1L
        moduleImagesCheckedAt = null
        registryFile = "$registryDir\\registry.json"
        registryCommandsDir = "$registryDir\\commands"
        registryUploadsDir = "$registryDir\\uploads"
        val nextRuntime = VrcftRuntime(
            dotnetExe = installed.dotnetExe,
            hostDllPath = "$dir\\${VrcftDotnet.HOST_DLL}",
            logFile = logFile,
            workingDir = dir,
            imageDir = imageDir,
            registryDir = registryDir,
            stopFile = VrcftRuntime.stopFilePath(dir),
            outPort = outPort,
            inPort = inPort,
        )
        val error = nextRuntime.start()
        if (error.isNotBlank()) {
            nextRuntime.stop()
            nextReceiver.stop()
            receiver = null
            hostLogFile = ""
            hostStatusFile = ""
            deferRestartAfterFailure(error)
            Log.warn(runtimeError)
            appendLog(runtimeError)
            return
        }
        if (disabled) {
            nextRuntime.stop()
            nextReceiver.stop()
            receiver = null
            return
        }
        runtime = nextRuntime
        runtimeStartedAt = TimeSource.Monotonic.markNow()
        runtimeError = ""
        flushJob?.cancel()
        flushJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                delay(FLUSH_INTERVAL_MS)
                flushPending()
            }
        }
        Log.info("内嵌 VRCFT 已启动：PID=${nextRuntime.pid}，OSC 输出→127.0.0.1:$outPort，输入端口 $inPort")
        appendLog("内嵌 VRCFT 已启动（PID=${nextRuntime.pid}，${runtimeLabel(installed)}）")
    }

    private suspend fun stopRuntimeState() {
        flushJob?.cancel()
        flushJob = null
        val currentRuntime = runtime
        runtime = null
        runtimeStartedAt = null
        currentRuntime?.stop()
        receiver?.stop()
        receiver = null
        pendingMutex.withLock {
            pendingPackets.clear()
            latest.clear()
        }
        firstPacketLogged = false
        parametersReceived = 0
        parametersForwarded = 0
        forwardError = ""
        forceRelevantSent = false
    }

    private fun cancelProvisioning() {
        provisionJob?.cancel()
        provisionJob = null
        val active = installer
        installer = null
        active?.cancel()
        provisioning = false
        provisioningMessage = ""
        provisioningProgress = -1
    }

    /**
     * 向内嵌 VRCFT 发送控制消息：每次轮询重发 `/avatar/change`（VRCFT 对相同 id 直接忽略，
     * 但能覆盖 VRCFT 冷启动期间消息丢失）；启动 8 秒仍无参数时发一次 forceRelevant 兜底。
     */
    private fun sendRuntimeControls() {
        val target = runtime ?: return
        if (avatarId.isNotBlank()) target.sendAvatarChange(avatarId)
        // 原生 /tracking/ 参数会被接收器过滤，这里以“已解析到表情参数”为是否收到数据的判断
        if (!forceRelevantSent && parametersReceived == 0L) {
            val elapsed = runtimeStartedAt?.elapsedNow()
            if (elapsed != null && elapsed.inWholeMilliseconds >= FORCE_RELEVANT_DELAY_MS) {
                forceRelevantSent = target.sendForceRelevant()
                if (forceRelevantSent) {
                    Log.info("VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底")
                    appendLog("VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底")
                }
            }
        }
    }

    /** 接收协程回调：最新的同地址原始 OSC 包覆盖未发出的旧包，等待定时合并转发。 */
    private suspend fun handleOscMessages(packets: List<VrcftOscPacket>) {
        pendingMutex.withLock {
            for (packet in packets) {
                val message = packet.message
                // 重新插入到末尾，让顺序反映最近更新时间
                pendingPackets.remove(message.address)
                pendingPackets[message.address] = packet.raw
                latest.remove(message.address)
                latest[message.address] = message
            }
        }
        parametersReceived += packets.size
        if (!firstPacketLogged) {
            firstPacketLogged = true
            val detail = "收到 VRCFT 首包：${packets.first().message.address}（监听 127.0.0.1:${receiver?.boundPort ?: 0}）"
            Log.info(detail)
            appendLog(detail)
        }
    }

    /**
     * 定时把合并后的原始 OSC 数据包经 Keel Message 原始字节段发给 VRC Panel，由其 OSC 通道发往 VRChat。
     *
     * 不经过 @PublicApi 的 CBOR 封装：高频大载荷走 CBOR 在 K/N 上会让每次调用耗时上百毫秒。
     */
    private suspend fun flushPending() {
        val packets = pendingMutex.withLock {
            if (pendingPackets.isEmpty()) {
                emptyList()
            } else {
                val values = pendingPackets.values.toList()
                pendingPackets.clear()
                values
            }
        }
        if (packets.isEmpty()) return
        if (panel == null) return
        if (disabled || !currentCoroutineContext().isActive) return
        val frame = VrcftOscRelayFrame.encode(packets)
        val error = runCatching {
            val ctx = context ?: error("插件尚未就绪")
            ctx.server.messenger.post(
                Message(target = VrcftOscRelayFrame.TARGET, channel = VrcftOscRelayFrame.CHANNEL, payload = frame),
            )
            ""
        }.getOrElse { it.message ?: "经 VRC Panel 发送 OSC 失败" }
        // 停止/禁用过程中的取消与桥接关闭不是转发异常，不写入 forwardError
        if (disabled || !currentCoroutineContext().isActive) return
        if (error.isBlank()) {
            parametersForwarded += packets.size
            if (forwardError.isNotBlank()) {
                forwardError = ""
                Log.info("VRCFT OSC 转发已恢复")
                appendLog("VRCFT OSC 转发已恢复")
            }
        } else if (forwardError != error) {
            forwardError = error
            Log.warn("VRCFT OSC 转发失败：$error")
            appendLog("VRCFT OSC 转发失败：$error")
        }
    }

    private fun buildStatus(): String {
        if (panel == null) return "未找到 VRC Panel 插件（依赖 vrc-panel）"
        if (!settings.enabled) return "未启用"
        if (provisioning) return provisioningMessage.ifBlank { "正在准备 .NET 运行时…" }
        if (runtime?.isRunning() != true) {
            return runtimeError.ifBlank { "内嵌 VRCFT 未启动" }
        }
        val current = receiver
        if (current == null || !current.listening) return "内嵌 VRCFT 已启动，OSC 接收器未就绪"
        return if (current.packetsReceived == 0L) {
            "已启动内嵌 VRCFT（监听 127.0.0.1:${current.boundPort}），等待表情数据"
        } else {
            "已连接内嵌 VRCFT（${current.packetsReceived} 个数据包）"
        }
    }

    /** 拖入的 zip 文件名只保留安全字符，避免写到缓存目录之外。 */
    private fun sanitizeZipName(raw: String): String {
        val base = raw.substringAfterLast('\\').substringAfterLast('/')
            .filter { it.isLetterOrDigit() || it in "._-()[] " }
            .trim()
            .ifBlank { "module.zip" }
        return if (base.endsWith(".zip", ignoreCase = true)) base else "$base.zip"
    }

    /** 读取宿主 RegistryBridge 写出的官方模块库状态；文件缺失/解析失败时保持加载中。 */
    private fun loadRegistry(running: Boolean): VrcftRegistryState {
        if (!running) return VrcftRegistryState(loading = false)
        val path = registryFile
        if (path.isBlank()) return VrcftRegistryState(loading = false)
        val text = VrcftTextFile.readText(path, 2 * 1024 * 1024)
            ?: return VrcftRegistryState(loading = true)
        return runCatching {
            JSON.decodeFromString(VrcftRegistryState.serializer(), text)
        }.getOrElse { VrcftRegistryState(loading = true) }
    }

    /** 读取宿主写出的结构化运行状态（模块、眼/面追踪是否激活）；pid 不匹配或文件缺失视为尚未就绪。 */
    private fun loadHostStatus(liveRuntime: VrcftRuntime?): VrcftHostStatus? {
        if (liveRuntime == null) return null
        val path = hostStatusFile
        if (path.isBlank()) return null
        val text = VrcftTextFile.readText(path, 512 * 1024) ?: return null
        val status = runCatching {
            JSON.decodeFromString(VrcftHostStatus.serializer(), text)
        }.getOrNull() ?: return null
        if (status.pid != 0 && status.pid != liveRuntime.pid) return null
        return status
    }

    /**
     * 读取宿主导出的模块图片清单（模块名|base64）。
     * 宿主会持续重写该文件；这里按文件大小变化或每 30 秒重新读取，避免模块安装/重载后图片停留在旧缓存。
     */
    private fun loadModuleImages(running: Boolean): Map<String, String> {
        if (!running) {
            moduleImagesSize = -1L
            moduleImagesCheckedAt = null
            return emptyMap()
        }
        val path = moduleImageFile
        if (path.isBlank()) return cachedModuleImages
        val size = VrcftTextFile.fileSize(path)
        if (size <= 0L) return cachedModuleImages
        val checkedAt = moduleImagesCheckedAt
        val due = checkedAt == null || checkedAt.elapsedNow() >= MODULE_IMAGE_RECHECK
        if (size == moduleImagesSize && !due) return cachedModuleImages
        val text = VrcftTextFile.readText(path, 8 * 1024 * 1024)
        moduleImagesSize = size
        moduleImagesCheckedAt = TimeSource.Monotonic.markNow()
        if (text == null) return cachedModuleImages
        val parsed = text.lineSequence()
            .mapNotNull { line ->
                val separator = line.indexOf('|')
                if (separator <= 0) return@mapNotNull null
                val name = line.substring(0, separator).trim()
                val image = line.substring(separator + 1).trim()
                if (name.isEmpty() || image.isEmpty()) null else name to image
            }
            .toMap()
        if (parsed.isNotEmpty()) cachedModuleImages = parsed
        return cachedModuleImages
    }

    private fun resetRestartBackoff() {
        runtimeFailCount = 0
        restartNotBefore = null
        restartDelayMs = 0L
    }

    /** 记录一次启动/运行失败并按指数退避（2s 起、翻倍到 30s 封顶），避免崩溃后每 2 秒重启打转。 */
    private fun deferRestartAfterFailure(message: String) {
        runtimeFailCount += 1
        val shift = (runtimeFailCount - 1).coerceAtMost(4)
        val delayMs = (RESTART_BASE_DELAY_MS shl shift).coerceAtMost(RESTART_MAX_DELAY_MS)
        restartDelayMs = delayMs
        restartNotBefore = TimeSource.Monotonic.markNow() + delayMs.milliseconds
        runtimeError = "$message，${delayMs / 1000} 秒后重试"
    }

    private fun runtimeLabel(install: VrcftDotnet.Install): String =
        if (install.local) "本地安装 .NET ${install.version}" else "系统 .NET ${install.version}"

    private fun parameterName(address: String): String = address.removePrefix("/avatar/parameters/")

    private fun formatValue(message: VrcPanelOscMessage): String = when (message.kind) {
        VrcPanelOscKind.BOOL -> message.boolValue.toString()
        VrcPanelOscKind.INT -> message.intValue.toString()
        VrcPanelOscKind.FLOAT -> formatFloat(message.floatValue)
        VrcPanelOscKind.STRING -> message.stringValue
    }

    private fun formatParameter(address: String, message: VrcPanelOscMessage): String =
        "${parameterName(address)}=${formatValue(message)}"

    private fun formatFloat(value: Float): String {
        val scaled = round(value * 100f).toInt()
        val sign = if (scaled < 0) "-" else ""
        val abs = kotlin.math.abs(scaled)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }

    private fun appendLog(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        logBuffer = (logBuffer + line).takeLast(MAX_LOG_LINES)
    }

    private fun applySettings(next: VrcftSettings) {
        val ctx = context ?: return
        settings = next
        runCatching {
            ctx.config.write(VrcftSettings.serializer(), settings, SECTION)
            ctx.config.save()
        }.onFailure {
            Log.warn("保存设置失败：${it.message}")
        }
    }

    // ---- keel-xr-ui 桌面主页面 ----

    private fun startDesktopUi(ctx: PluginContext) {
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
                runCatching { desktopLoopTick(ctx) }.onFailure { Log.warn("VRCFT 桌面界面同步失败：${it.message}") }
                withTimeoutOrNull(DESKTOP_LOOP_INTERVAL_MS) { uiEvents.receive() }?.let { event ->
                    runCatching { handleUiEvent(ctx, event) }
                        .onFailure { Log.warn("处理 VRCFT 桌面界面事件失败：${it.message}") }
                }
            }
        }
    }

    private suspend fun desktopLoopTick(ctx: PluginContext) {
        val runtime = desktopRuntime ?: return
        val screen = desktopScreen ?: return
        val snapshot = runCatching { service.state() }.getOrNull()
        if (snapshot != null) {
            if (screen.updateSnapshot(snapshot)) runtime.invalidate()
            vrScreen?.let { if (it.updateSnapshot(snapshot)) vrRuntime?.invalidate() }
        }
        val enabledNow = settings.enabled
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
        syncVrWindow(ctx)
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
                    Log.warn("注册 VRCFT 桌面页面失败：$error")
                }
                return
            }
            desktopRegistered = true
            desktopErrorNoted = false
            runtime.invalidate()
            Log.info("VRCFT 桌面页面已注册：$DESKTOP_PAGE_KEY")
        }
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
            Log.warn("提交 VRCFT 桌面页面帧失败：${it.message}")
            false
        }
        if (posted) desktopSubmittedRevision = runtime.revision
    }

    private suspend fun syncVrWindow(ctx: PluginContext) {
        val host = xrUiHost ?: return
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
                    Log.warn("注册 VRCFT VR 窗口失败：$error")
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
            Log.warn("提交 VRCFT VR 窗口帧失败：${it.message}")
            false
        }
        if (posted) vrSubmittedRevision = runtime.revision
    }

    private suspend fun handleUiEvent(ctx: PluginContext, event: UiEvent) {
        when (event) {
            is UiEvent.DesktopInput -> handleDesktopInput(ctx, event.event)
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

    private suspend fun handleDesktopInput(ctx: PluginContext, event: DesktopInputEvent) {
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
            DesktopInputType.FILE_DROP -> handleFileDrop(ctx, event.files)
            DesktopInputType.FOCUS, DesktopInputType.BLUR -> Unit
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun handleFileDrop(ctx: PluginContext, files: List<String>) {
        val screen = desktopScreen ?: return
        val zip = files.firstOrNull { it.endsWith(".zip", ignoreCase = true) } ?: return
        val name = zip.substringAfterLast('\\').substringAfterLast('/')
        val bytes = VrcftTextFile.readBytes(zip, MAX_UPLOAD_ZIP_BYTES)
        if (bytes == null) {
            screen.setMessage("读取安装包失败或文件过大：$name")
            desktopRuntime?.invalidate()
            return
        }
        val base64 = Base64.Default.encode(bytes)
        val error = runCatching { service.moduleAction("$UPLOAD_ZIP_PREFIX$name|$base64") }
            .getOrElse { it.message ?: "安装本地模块失败" }
        screen.setMessage(error.ifBlank { "已提交模块安装：$name" })
        desktopRuntime?.invalidate()
    }

    private suspend fun handleUiAction(ctx: PluginContext, rawAction: String, arg: String) {
        val fromVr = rawAction.startsWith("vr.")
        val action = rawAction.removePrefix("vr.")
        val runtime = if (fromVr) vrRuntime else desktopRuntime
        val screen = (if (fromVr) vrScreen else desktopScreen) ?: return
        when (action) {
            "module-action" -> {
                val error = runCatching { service.moduleAction(arg) }
                    .getOrElse { it.message ?: "模块库操作失败" }
                screen.setMessage(error.ifBlank { null })
                runtime?.invalidate()
            }
            "copy-logs" -> {
                val host = desktopHost
                val logs = screen.snapshot.logs.joinToString("\n")
                if (host == null) {
                    screen.setCopyStatus("桌面宿主不可用")
                } else {
                    val error = runCatching { host.desktopClipboardSet(logs) }
                        .getOrElse { it.message ?: "写入剪贴板失败" }
                    screen.setCopyStatus(if (error.isBlank()) "已复制到剪贴板" else error)
                }
                runtime?.invalidate()
            }
            "open-url" -> {
                val host = desktopHost
                if (host != null) {
                    val error = runCatching { host.desktopOpenUrl(arg) }
                        .getOrElse { it.message ?: "打开链接失败" }
                    if (error.isNotBlank()) screen.setMessage(error)
                }
                runtime?.invalidate()
            }
            "open-console" -> {
                val error = runCatching { service.openConsole() }
                    .getOrElse { it.message ?: "打开终端失败" }
                screen.setMessage(error.ifBlank { null })
                runtime?.invalidate()
            }
            "save-settings" -> {
                if (screen.busy) return
                screen.busy = true
                runtime?.invalidate()
                val error = runCatching { service.saveSettings(VrcftSettings(enabled = screen.enabled)) }
                    .exceptionOrNull()?.message ?: ""
                screen.busy = false
                if (error.isNotBlank()) {
                    screen.setMessage(error)
                    // 保存失败时把开关回滚到当前生效值
                    if (screen.syncSettings(settings.enabled, force = true)) runtime?.invalidate()
                } else {
                    screen.markSettingsSaved()
                    screen.setMessage("设置已保存")
                    lastSyncedEnabled = settings.enabled
                    vrScreen?.let { if (it.syncSettings(settings.enabled)) vrRuntime?.invalidate() }
                    desktopScreen?.let { if (it.syncSettings(settings.enabled)) desktopRuntime?.invalidate() }
                }
                runtime?.invalidate()
            }
        }
    }

    companion object {
        const val SECTION = "vrcft"
        private const val PLUGIN_ID = "vrc-vrcft"

        /** 转发刷新间隔（毫秒）：合并同地址的最新值，约 50Hz 批量发送。 */
        private const val FLUSH_INTERVAL_MS = 20L
        private const val RECENT_LIMIT = 12
        private const val FORCE_RELEVANT_DELAY_MS = 8000L
        private const val MAX_LOG_LINES = 200
        private const val HOST_LOG_TAIL_BYTES = 64 * 1024
        private const val HOST_LOG_TAIL_LINES = 120
        private const val INSTALLER_POLL_MS = 200u
        private const val PROVISION_RETRY_MS = 15_000L
        private const val RUNTIME_STABLE_MS = 10_000L
        private const val RESTART_BASE_DELAY_MS = 2_000L
        private const val RESTART_MAX_DELAY_MS = 30_000L
        private val MODULE_IMAGE_RECHECK = 30.seconds
        private const val UPLOAD_ZIP_PREFIX = "uploadzip|"
        private const val DESKTOP_PAGE_KEY = "vrc-vrcft/main"
        private const val VR_WINDOW_KEY = "vrc-vrcft.main"
        private const val DESKTOP_DEFAULT_WIDTH = 1280f
        private const val DESKTOP_DEFAULT_HEIGHT = 760f
        private const val VR_WINDOW_CONTENT_WIDTH = 1000f
        private const val VR_WINDOW_CONTENT_HEIGHT = 660f
        private const val DESKTOP_LOOP_INTERVAL_MS = 700L
        private const val DESKTOP_LOOKUP_INTERVAL_TICKS = 2
        private const val MAX_DESKTOP_LOOKUPS = 15
        private const val MAX_UPLOAD_ZIP_BYTES = 32 * 1024 * 1024
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_KEY = "vrc-vrcft.toggle"
        private const val WHEEL_ACTION = "toggle"
        private const val ACTION_OPEN_WINDOW = "open-window"
        private val JSON = Json { ignoreUnknownKeys = true }

        val PAGE = UiPage(
            id = "main",
            title = "VRC VRCFT",
            order = 40,
            entry = "index.html",
        )
    }
}
