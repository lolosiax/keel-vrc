package moe.lolosia.vrcft.plugin

import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.round
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import moe.lolosia.vrcft.api.VrcftUiApi
import moe.lolosia.vrcft.api.VrcftUiDispatcher
import moe.lolosia.vrcft.model.VrcftParameterValue
import moe.lolosia.vrcft.model.VrcftRegistryState
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPluginOrNull

/**
 * VRC VRCFT 的 keel 入口：作为 vrc-panel 的扩展插件加载。
 *
 * 启用时从插件资源释放薄 C# 宿主（加载官方 VRCFaceTracking.Core.dll），必要时先自动下载安装 .NET 运行时，
 * 自动分配本机 OSC 端口写入 VRCFT 配置，再把收到的 `/avatar/parameters/` 参数经 vrc-panel-api（@PublicApi）
 * 复用 VRC Panel 的 OSC 通道转发给 VRChat；控制面板统一在 Keel 控制台。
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
    private var cachedModuleImages: Map<String, String> = emptyMap()
    @Volatile
    private var registryFile = ""
    @Volatile
    private var registryCommandFile = ""
    @Volatile
    private var registryUploadsDir = ""
    @Volatile
    private var logBuffer: List<String> = emptyList()
    private var installer: VrcftDotnetInstaller? = null
    private var runtimeStartedAt: TimeMark? = null
    private var provisionFailedAt: TimeMark? = null
    private val lifecycleMutex = Mutex()
    private val pendingMutex = Mutex()
    private val pending = LinkedHashMap<String, VrcPanelOscMessage>()
    private val latest = LinkedHashMap<String, VrcPanelOscMessage>()
    private var pollJob: Job? = null
    private var flushJob: Job? = null
    private var provisionJob: Job? = null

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
                moduleImages = loadModuleImages(liveRuntime != null),
                registry = loadRegistry(liveRuntime != null),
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

        @OptIn(ExperimentalEncodingApi::class)
        override suspend fun moduleAction(command: String): String {
            val text = command.trim()
            if (text.isEmpty()) return "命令为空"
            if (runtime?.isRunning() != true) return "内嵌 VRCFT 未运行"
            val path = registryCommandFile
            if (path.isBlank()) return "模块库通道尚未就绪"
            VrcftTextFile.mkdirs(path.substringBeforeLast('\\'))
            if (text.startsWith(UPLOAD_ZIP_PREFIX)) {
                val parts = text.split('|', limit = 3)
                if (parts.size < 3) return "安装包数据不完整"
                val name = sanitizeZipName(parts[1])
                val bytes = runCatching { Base64.Default.decode(parts[2]) }.getOrElse { return "安装包解码失败" }
                val uploads = registryUploadsDir
                if (uploads.isBlank()) return "上传目录尚未就绪"
                VrcftTextFile.mkdirs(uploads)
                val zipPath = "$uploads\\$name"
                if (!VrcftTextFile.writeBytes(zipPath, bytes)) return "写入安装包失败"
                return if (VrcftTextFile.writeText(path, "installzip|$zipPath")) "" else "写入模块库命令失败"
            }
            return if (VrcftTextFile.writeText(path, text)) "" else "写入模块库命令失败"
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
        provisioning = false
        provisioningMessage = ""
        provisioningProgress = -1
        runtimeDir = ""
        hostLogFile = ""
        moduleImageFile = ""
        cachedModuleImages = emptyMap()
        registryFile = ""
        registryCommandFile = ""
        registryUploadsDir = ""
        logBuffer = emptyList()
        dotnetLabel = VrcftDotnet.findInstalled(ctx.dataDir)?.let { runtimeLabel(it) }
            ?: "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时（启用后自动下载 ${VrcftDotnet.RUNTIME_VERSION}）"
        pollJob?.cancel()
        pollJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (isActive) {
                refreshPanelState()
                delay(2000)
            }
        }
        Log.info("VRC VRCFT 已启用（enabled=${settings.enabled}）")
        appendLog("VRC VRCFT 已启用（enabled=${settings.enabled}）")
    }

    override fun onDisable() {
        disabled = true
        pollJob?.cancel()
        pollJob = null
        flushJob?.cancel()
        flushJob = null
        cancelProvisioning()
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
            lifecycleMutex.withLock {
                cancelProvisioning()
                stopRuntimeState()
            }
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
            appendLog("已连接 VRC Panel 插件（当前模型：${avatarId.ifBlank { "无" }}）")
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
        appendLog("内嵌 VRCFT 已退出（PID=$pid）")
        runtimeError = "内嵌 VRCFT 进程已退出（PID=$pid）"
        stopRuntimeState()
    }

    /** 按当前设置与桥接状态启停 .NET 运行时准备、内嵌 VRCFT 宿主、OSC 接收器与转发循环。 */
    private suspend fun syncRuntimeState() {
        val ctx = context ?: return
        val want = settings.enabled && panel != null && !disabled
        val alive = runtime?.isRunning() == true
        if (!want) {
            cancelProvisioning()
            if (runtime != null || receiver != null) stopRuntimeState()
            return
        }
        if (alive) return
        if (provisioning) return
        if (runtime != null) stopRuntimeState()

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
        cachedModuleImages = emptyMap()
        registryFile = "$registryDir\\registry.json"
        registryCommandFile = "$registryDir\\registry-command.txt"
        registryUploadsDir = "$registryDir\\uploads"
        val nextRuntime = VrcftRuntime(
            dotnetExe = installed.dotnetExe,
            hostDllPath = "$dir\\${VrcftDotnet.HOST_DLL}",
            logFile = logFile,
            workingDir = dir,
            imageDir = imageDir,
            registryDir = registryDir,
            outPort = outPort,
            inPort = inPort,
        )
        val error = nextRuntime.start()
        if (error.isNotBlank()) {
            runtimeError = error
            appendLog(error)
            nextRuntime.stop()
            nextReceiver.stop()
            receiver = null
            hostLogFile = ""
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
            pending.clear()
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
            val detail = "收到 VRCFT 首包：${messages.first().address}（监听 127.0.0.1:${receiver?.boundPort ?: 0}）"
            Log.info(detail)
            appendLog(detail)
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
            REGISTRY_JSON.decodeFromString(VrcftRegistryState.serializer(), text)
        }.getOrElse { VrcftRegistryState(loading = true) }
    }

    /** 读取宿主导出的模块图片清单（模块名|base64）；只在首次可用时读盘并缓存。 */
    private fun loadModuleImages(running: Boolean): Map<String, String> {
        if (!running) return emptyMap()
        val cached = cachedModuleImages
        if (cached.isNotEmpty()) return cached
        val path = moduleImageFile
        if (path.isBlank()) return emptyMap()
        val text = VrcftTextFile.readText(path, 8 * 1024 * 1024) ?: return emptyMap()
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
        return parsed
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

    companion object {
        const val SECTION = "vrcft"

        /** 转发刷新间隔（毫秒）：合并同地址的最新值，约 50Hz 批量发送。 */
        private const val FLUSH_INTERVAL_MS = 20L
        private const val RECENT_LIMIT = 12
        private const val FORCE_RELEVANT_DELAY_MS = 8000L
        private const val MAX_LOG_LINES = 200
        private const val HOST_LOG_TAIL_BYTES = 64 * 1024
        private const val HOST_LOG_TAIL_LINES = 120
        private const val INSTALLER_POLL_MS = 200u
        private const val PROVISION_RETRY_MS = 15_000L
        private const val UPLOAD_ZIP_PREFIX = "uploadzip|"
        private val REGISTRY_JSON = Json { ignoreUnknownKeys = true }

        val PAGE = UiPage(
            id = "main",
            title = "VRC VRCFT",
            order = 40,
            entry = "index.html",
        )
    }
}
