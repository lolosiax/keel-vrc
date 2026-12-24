package moe.lolosia.vrcft.plugin

import kotlin.concurrent.Volatile
import kotlin.math.round
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.vrcft.api.VrcftUiApi
import moe.lolosia.vrcft.api.VrcftUiDispatcher
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPluginOrNull

/**
 * VRC VRCFT 的 keel 入口：作为 vrc-panel 的扩展插件加载。
 *
 * 启用时从插件资源释放并启动内嵌的 VRCFaceTracking.exe，自动分配本机 OSC 端口写入其配置，
 * 再把收到的 `/avatar/parameters/` 参数经 vrc-panel-api（@PublicApi）复用 VRC Panel 的 OSC 通道转发给 VRChat。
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
    private var runtimeStartedAt: TimeMark? = null
    private val lifecycleMutex = Mutex()
    private val pendingMutex = Mutex()
    private val pending = LinkedHashMap<String, VrcPanelOscMessage>()
    private val latest = LinkedHashMap<String, VrcPanelOscMessage>()
    private var pollJob: Job? = null
    private var flushJob: Job? = null

    private val service = object : VrcftUiApi {

        override suspend fun state(): VrcftSnapshot {
            val current = receiver
            val (count, recent) = pendingMutex.withLock {
                val lines = latest.entries.toList().takeLast(RECENT_LIMIT).map { (address, message) ->
                    formatParameter(address, message)
                }
                latest.size to lines
            }
            val liveRuntime = runtime?.takeIf { it.isRunning() }
            return VrcftSnapshot(
                enabled = settings.enabled,
                panelAvailable = panelAvailable,
                avatarId = avatarId,
                status = status,
                lastError = listOf(avatarError, runtimeError, forwardError, current?.lastError.orEmpty())
                    .firstOrNull { it.isNotBlank() }
                    .orEmpty(),
                runtimeRunning = liveRuntime != null,
                runtimePid = liveRuntime?.pid ?: 0,
                listening = current?.listening == true,
                listenPort = current?.boundPort ?: 0,
                packetsReceived = current?.packetsReceived ?: 0L,
                lastPacketAgeMs = current?.lastPacketAgeMs() ?: -1L,
                parameterCount = count,
                parametersReceived = parametersReceived,
                parametersForwarded = parametersForwarded,
                recentParameters = recent,
            )
        }

        override suspend fun settings(): VrcftSettings = this@VrcftPlugin.settings

        override suspend fun saveSettings(settings: VrcftSettings) {
            applySettings(settings)
            refreshPanelState()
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
        disabled = false
        pollJob?.cancel()
        pollJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                refreshPanelState()
                delay(2000)
            }
        }
        Log.info("VRC VRCFT 已启用（enabled=${settings.enabled}）")
    }

    override fun onDisable() {
        disabled = true
        pollJob?.cancel()
        pollJob = null
        flushJob?.cancel()
        flushJob = null
        runtime?.stop()
        runtime = null
        runtimeStartedAt = null
        receiver?.stop()
        receiver = null
        context?.ui?.unprovide("vrcft")
        context?.ui?.unregister(PAGE.id)
        Log.info("VRC VRCFT 已停止")
    }

    /** 通过 vrc-panel-api 的 PublicApi 访问器读取 VRC Panel 的当前模型；提供者缺席时降级。 */
    private suspend fun refreshPanelState() {
        val ctx = context ?: return
        val current = panel ?: ctx.onWorker { ctx.vrcPanelPluginOrNull }?.also { panel = it }
        if (current == null) {
            panelAvailable = false
            bridgeLogged = false
            avatarId = ""
            avatarError = ""
            status = "未找到 VRC Panel 插件（依赖 vrc-panel）"
            lifecycleMutex.withLock { stopRuntimeState() }
            return
        }
        panelAvailable = true
        val failure = runCatching { current.avatarId() }
        if (failure.isFailure) {
            avatarId = ""
            avatarError = failure.exceptionOrNull()?.message ?: "读取 VRC Panel 模型信息失败"
        } else {
            avatarId = failure.getOrDefault("")
            avatarError = ""
        }
        if (avatarError.isBlank() && !bridgeLogged) {
            bridgeLogged = true
            Log.info("已连接 VRC Panel 插件（当前模型：${avatarId.ifBlank { "无" }}）")
        }
        lifecycleMutex.withLock {
            checkRuntimeHealth()
            syncRuntimeState()
            if (runtime != null) sendRuntimeControls()
        }
        status = buildStatus()
    }

    /** 用户手动关闭 VRCFT 或进程崩溃时结束本次运行并恢复配置。 */
    private suspend fun checkRuntimeHealth() {
        val current = runtime ?: return
        if (current.isRunning()) return
        val pid = current.pid
        Log.warn("内嵌 VRCFT 已退出（PID=$pid）")
        runtimeError = "内嵌 VRCFT 进程已退出（PID=$pid）"
        stopRuntimeState()
    }

    /** 按当前设置与桥接状态启停内嵌 VRCFT 运行时、OSC 接收器与转发循环。 */
    private suspend fun syncRuntimeState() {
        val ctx = context ?: return
        val want = settings.enabled && panel != null && !disabled
        val alive = runtime?.isRunning() == true
        if (!want) {
            if (runtime != null || receiver != null) stopRuntimeState()
            return
        }
        if (alive) return
        if (runtime != null) stopRuntimeState()

        val runtimeDir = runCatching { ctx.onWorker { ctx.materialize("vrcft") } }
            .getOrElse {
                runtimeError = it.message ?: "释放内嵌 VRCFT 资源失败"
                return
            }
        val exePath = "$runtimeDir\\VRCFaceTracking.exe"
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
        val nextRuntime = VrcftRuntime(
            exePath = exePath,
            workingDir = runtimeDir,
            outPort = outPort,
            inPort = inPort,
        )
        val error = nextRuntime.start()
        if (error.isNotBlank()) {
            runtimeError = error
            nextRuntime.stop()
            nextReceiver.stop()
            receiver = null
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
            pending.clear()
            latest.clear()
        }
        firstPacketLogged = false
        parametersReceived = 0
        parametersForwarded = 0
        forwardError = ""
        forceRelevantSent = false
    }

    /**
     * 向内嵌 VRCFT 发送控制消息：每次轮询重发 `/avatar/change`（VRCFT 对相同 id 直接忽略，
     * 但能覆盖 VRCFT 冷启动期间消息丢失）；启动 8 秒仍无参数时发一次 forceRelevant 兜底。
     */
    private fun sendRuntimeControls() {
        val target = runtime ?: return
        if (avatarId.isNotBlank()) target.sendAvatarChange(avatarId)
        if (!forceRelevantSent && receiver?.packetsReceived == 0L) {
            val elapsed = runtimeStartedAt?.elapsedNow()
            if (elapsed != null && elapsed.inWholeMilliseconds >= FORCE_RELEVANT_DELAY_MS) {
                forceRelevantSent = target.sendForceRelevant()
                Log.info("VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底")
            }
        }
    }

    /** 接收协程回调：最新的同地址值覆盖未发出的旧值，等待定时合并转发。 */
    private suspend fun handleOscMessages(messages: List<VrcPanelOscMessage>) {
        pendingMutex.withLock {
            for (message in messages) {
                pending[message.address] = message
                // 重新插入到末尾，让 latest 的顺序反映最近更新时间
                latest.remove(message.address)
                latest[message.address] = message
            }
        }
        parametersReceived += messages.size
        if (!firstPacketLogged) {
            firstPacketLogged = true
            Log.info("收到 VRCFT 首包：${messages.first().address}（监听 127.0.0.1:${receiver?.boundPort ?: 0}）")
        }
    }

    /** 定时把合并后的参数经 VRC Panel 的 OSC 通道批量发给 VRChat。 */
    private suspend fun flushPending() {
        val batch = pendingMutex.withLock {
            if (pending.isEmpty()) {
                emptyList()
            } else {
                val values = pending.values.toList()
                pending.clear()
                values
            }
        }
        if (batch.isEmpty()) return
        val target = panel ?: return
        val error = runCatching { target.sendOscMessages(batch) }
            .getOrElse { it.message ?: "经 VRC Panel 发送 OSC 失败" }
        if (error.isBlank()) {
            parametersForwarded += batch.size
            if (forwardError.isNotBlank()) {
                forwardError = ""
                Log.info("VRCFT OSC 转发已恢复")
            }
        } else if (forwardError != error) {
            forwardError = error
            Log.warn("VRCFT OSC 转发失败：$error")
        }
    }

    private fun buildStatus(): String {
        if (panel == null) return "未找到 VRC Panel 插件（依赖 vrc-panel）"
        if (!settings.enabled) return "未启用"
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

    private fun formatParameter(address: String, message: VrcPanelOscMessage): String {
        val name = address.removePrefix("/avatar/parameters/")
        val text = when (message.kind) {
            VrcPanelOscKind.BOOL -> message.boolValue.toString()
            VrcPanelOscKind.INT -> message.intValue.toString()
            VrcPanelOscKind.FLOAT -> formatFloat(message.floatValue)
            VrcPanelOscKind.STRING -> message.stringValue
        }
        return "$name=$text"
    }

    private fun formatFloat(value: Float): String {
        val scaled = round(value * 100f).toInt()
        val sign = if (scaled < 0) "-" else ""
        val abs = kotlin.math.abs(scaled)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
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

    companion object {
        const val SECTION = "vrcft"

        /** 转发刷新间隔（毫秒）：合并同地址的最新值，约 50Hz 批量发送。 */
        private const val FLUSH_INTERVAL_MS = 20L
        private const val RECENT_LIMIT = 12
        private const val FORCE_RELEVANT_DELAY_MS = 8000L

        val PAGE = UiPage(
            id = "main",
            title = "VRC VRCFT",
            order = 40,
            entry = "index.html",
        )
    }
}
