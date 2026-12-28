package moe.lolosia.vrcft.host

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.onWorker
import moe.lolosia.vrcft.osc.OscBridge
import moe.lolosia.vrcft.osc.VrcftOscReceiver
import moe.lolosia.vrcft.registry.RegistryService
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcft.util.VrcftTextFile
import moe.lolosia.vrcft.wheel.VrcftWheel
import moe.lolosia.vrcpanel.api.VrcPanelAvatarInfo
import moe.lolosia.vrcpanel.VrcPanelPlugin
import moe.lolosia.vrcpanel.vrcPanelPluginOrNull

/**
 * 内嵌 VRCFT 宿主进程生命周期与运行时协调：
 * 读取 VRC Panel 当前模型、按设置启停宿主、失败退避、自动下载 .NET 运行时，
 * 并驱动 OSC 接收/转发与状态刷新。
 */
internal class HostSupervisor(
    private val ctx: PluginContext,
    private val state: VrcftState,
    private val osc: OscBridge,
    private val registry: RegistryService,
    private val wheel: VrcftWheel,
    private val panelProvider: () -> VrcPanelPlugin?,
    private val onPanelResolved: (VrcPanelPlugin) -> Unit,
) {

    private var runtime: VrcftRuntime? = null
    private var installer: VrcftDotnetInstaller? = null
    private var runtimeDir = ""
    private var runtimeStartedAt: TimeMark? = null
    private var provisionFailedAt: TimeMark? = null
    private var runtimeFailCount = 0
    private var restartNotBefore: TimeMark? = null
    private var restartDelayMs = 0L
    private var provisionJob: Job? = null
    @Volatile
    private var bridgeLogged = false
    private var lastAvatarError = ""
    private var controlSendErrorNoted = false
    private var forceRelevantSent = false
    private val lifecycleMutex = Mutex()

    val currentRuntime: VrcftRuntime?
        get() = runtime

    fun isRuntimeRunning(): Boolean = runtime?.isRunning() == true

    /** 轮询刷新：读取 VRC Panel 当前模型、检查宿主健康、同步启停与控制消息、刷新状态与轮盘。 */
    suspend fun refreshPanelState() {
        val current = panelProvider() ?: ctx.onWorker { ctx.vrcPanelPluginOrNull }?.also { onPanelResolved(it) }
        if (current == null) {
            state.panelAvailable = false
            bridgeLogged = false
            state.avatarId = ""
            state.avatarName = ""
            state.avatarError = ""
            state.status = "未找到 VRC Panel 插件（依赖 vrc-panel）"
            lifecycleMutex.withLock {
                cancelProvisioning()
                stopRuntimeState()
                resetRestartBackoff()
            }
            return
        }
        state.panelAvailable = true
        val failure = try {
            Result.success(current.currentAvatar())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
        if (failure.isFailure) {
            state.avatarId = ""
            state.avatarName = ""
            state.avatarError = failure.exceptionOrNull()?.message ?: "读取 VRC Panel 模型信息失败"
        } else {
            val info = failure.getOrDefault(VrcPanelAvatarInfo())
            state.avatarId = info.id
            state.avatarName = info.name
            state.avatarError = ""
        }
        if (state.avatarError != lastAvatarError) {
            lastAvatarError = state.avatarError
            if (state.avatarError.isNotBlank()) {
                Log.error(
                    "读取 VRC Panel 模型信息失败：${state.avatarError}",
                    cause = failure.exceptionOrNull(),
                )
            }
        }
        if (state.avatarError.isBlank() && !bridgeLogged) {
            bridgeLogged = true
            val label = state.avatarName.ifBlank { state.avatarId }.ifBlank { "无" }
            Log.info("已连接 VRC Panel 插件（当前模型：$label）")
            state.appendLog("已连接 VRC Panel 插件（当前模型：$label）")
        }
        lifecycleMutex.withLock {
            checkRuntimeHealth()
            syncRuntimeState()
            if (runtime != null) sendRuntimeControls()
        }
        state.status = buildStatus()
        wheel.sync()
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
            Log.error(state.runtimeError)
            state.appendLog(state.runtimeError)
        } else {
            resetRestartBackoff()
            state.runtimeError = "内嵌 VRCFT 进程已退出（PID=$pid）"
            Log.error(state.runtimeError)
            state.appendLog(state.runtimeError)
        }
    }

    /** 按当前设置与桥接状态启停 .NET 运行时准备、内嵌 VRCFT 宿主、OSC 接收器与转发循环。 */
    private suspend fun syncRuntimeState() {
        val want = state.settings.enabled && panelProvider() != null && !state.disabled
        val alive = runtime?.isRunning() == true
        if (!want) {
            cancelProvisioning()
            if (runtime != null || osc.hasReceiver) stopRuntimeState()
            resetRestartBackoff()
            return
        }
        if (alive) return
        if (state.provisioning) return
        if (runtime != null) stopRuntimeState()

        val retryAt = restartNotBefore
        if (retryAt != null && retryAt.hasNotPassedNow()) {
            val remainingMs = (restartDelayMs - retryAt.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
            val remainingSec = ((remainingMs + 999) / 1000).coerceAtLeast(1)
            state.runtimeError = "内嵌 VRCFT 异常退出，${remainingSec} 秒后重试"
            return
        }
        restartNotBefore = null

        val dir = ensureRuntimeDir()
        if (dir.isBlank()) return
        val installed = VrcftDotnet.findInstalled(ctx.dataDir)
        if (installed == null) {
            val sinceFailure = provisionFailedAt?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
            if (sinceFailure < PROVISION_RETRY_MS) return
            startProvisioning(dir)
            return
        }
        provisionFailedAt = null
        state.dotnetLabel = runtimeLabel(installed)
        startRuntime(dir, installed)
    }

    private suspend fun ensureRuntimeDir(): String {
        runtimeDir.takeIf { it.isNotBlank() }?.let { return it }
        val dir = runCatching { ctx.onWorker { ctx.materialize("vrcft") } }
            .getOrElse {
                state.runtimeError = it.message ?: "释放内嵌 VRCFT 资源失败"
                Log.error("释放内嵌 VRCFT 资源失败", cause = it)
                state.appendLog(state.runtimeError)
                return ""
            }
        runtimeDir = dir
        return dir
    }

    /** 未检测到 .NET 运行时：后台下载、校验并解压到插件 dataDir，UI 期间展示等待状态。 */
    private fun startProvisioning(dir: String) {
        state.provisioning = true
        state.provisioningProgress = 0
        state.provisioningMessage = "正在下载 .NET ${VrcftDotnet.RUNTIME_VERSION} 运行时…"
        state.runtimeError = ""
        state.dotnetLabel = "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时，正在自动下载 ${VrcftDotnet.RUNTIME_VERSION}"
        val notice = "未检测到 .NET ${VrcftDotnet.RUNTIME_MAJOR} 运行时，开始自动下载 ${VrcftDotnet.RUNTIME_VERSION}"
        Log.info(notice)
        state.appendLog(notice)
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
            var failureCause: Throwable? = null
            try {
                val startError = install.start()
                if (startError.isNotBlank()) {
                    failure = startError
                } else {
                    Log.info("已启动 .NET 运行时安装脚本（PID=${install.pid}）")
                    var exitCode = -1
                    while (isActive) {
                        val bytes = install.downloadedBytes()
                        if (bytes > 0) {
                            val percent = ((bytes * 100) / VrcftDotnet.RUNTIME_ZIP_BYTES).toInt().coerceIn(0, 99)
                            state.provisioningProgress = percent
                            state.provisioningMessage = if (percent >= 95) {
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
                failureCause = e
            } finally {
                install.cancel()
                if (installer === install) installer = null
                state.provisioning = false
                if (success) {
                    state.provisioningProgress = 100
                    state.provisioningMessage = "运行时已就绪，正在启动 VRCFT…"
                    VrcftDotnet.findLocal(dataDir)?.let { state.dotnetLabel = runtimeLabel(it) }
                    val done = "已安装 .NET 运行时 ${VrcftDotnet.RUNTIME_VERSION}（本地目录）"
                    Log.info(done)
                    state.appendLog(done)
                } else {
                    state.provisioningProgress = -1
                    state.provisioningMessage = ""
                    if (isActive && failure.isNotBlank()) {
                        state.runtimeError = failure
                        provisionFailedAt = TimeSource.Monotonic.markNow()
                        Log.error(failure, cause = failureCause)
                        state.appendLog(failure)
                    }
                }
            }
            if (success && isActive && !state.disabled) {
                runCatching { refreshPanelState() }
                    .onFailure { Log.warn("安装运行时后刷新状态失败：${it.message}") }
            }
        }
    }

    /** 启动 OSC 接收器与 VRCFT 无头宿主进程。 */
    private suspend fun startRuntime(dir: String, installed: VrcftDotnet.Install) {
        if (!osc.startReceiver()) return
        val outPort = osc.boundPort
        val inPort = VrcftOscReceiver.allocateLoopbackPort()
        if (inPort <= 0) {
            state.runtimeError = "无法分配 VRCFT 输入端口"
            Log.error(state.runtimeError)
            osc.stop()
            return
        }
        registry.configure(dir)
        val logFile = registry.logFile
        val imageDir = "$dir\\module-images"
        val registryDir = "$dir\\registry"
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
            osc.stop()
            registry.clear()
            deferRestartAfterFailure(error)
            Log.error(state.runtimeError)
            state.appendLog(state.runtimeError)
            return
        }
        if (state.disabled) {
            nextRuntime.stop()
            osc.stop()
            return
        }
        runtime = nextRuntime
        runtimeStartedAt = TimeSource.Monotonic.markNow()
        state.runtimeError = ""
        osc.startFlush()
        Log.info("内嵌 VRCFT 已启动：PID=${nextRuntime.pid}，OSC 输出→127.0.0.1:$outPort，输入端口 $inPort")
        state.appendLog("内嵌 VRCFT 已启动（PID=${nextRuntime.pid}，${runtimeLabel(installed)}）")
    }

    private fun stopRuntimeState() {
        val currentRuntime = runtime
        runtime = null
        runtimeStartedAt = null
        currentRuntime?.stop()
        osc.stop()
        controlSendErrorNoted = false
        forceRelevantSent = false
        state.forwardError = ""
    }

    private fun cancelProvisioning() {
        provisionJob?.cancel()
        provisionJob = null
        val active = installer
        installer = null
        active?.cancel()
        state.provisioning = false
        state.provisioningMessage = ""
        state.provisioningProgress = -1
    }

    /**
     * 向内嵌 VRCFT 发送控制消息：每次轮询重发 `/avatar/change`（VRCFT 对相同 id 直接忽略，
     * 但能覆盖 VRCFT 冷启动期间消息丢失）；启动 8 秒仍无参数时发一次 forceRelevant 兜底。
     */
    private fun sendRuntimeControls() {
        val target = runtime ?: return
        if (state.avatarId.isNotBlank() && !target.sendAvatarChange(state.avatarId) && !controlSendErrorNoted) {
            controlSendErrorNoted = true
            Log.error("向 VRCFT 宿主发送 /avatar/change 失败（输入端口 ${target.inPort}）")
        }
        // 原生 /tracking/ 参数会被接收器过滤，这里以“已解析到表情参数”为是否收到数据的判断
        if (!forceRelevantSent && osc.parametersReceived == 0L) {
            val elapsed = runtimeStartedAt?.elapsedNow()
            if (elapsed != null && elapsed.inWholeMilliseconds >= FORCE_RELEVANT_DELAY_MS) {
                forceRelevantSent = target.sendForceRelevant()
                if (forceRelevantSent) {
                    Log.info("VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底")
                    state.appendLog("VRCFT 启动后尚未收到参数，已发送 forceRelevant 兜底")
                } else {
                    Log.error("向 VRCFT 宿主发送 forceRelevant 失败（输入端口 ${target.inPort}）")
                }
            }
        }
    }

    private fun buildStatus(): String {
        if (panelProvider() == null) return "未找到 VRC Panel 插件（依赖 vrc-panel）"
        if (!state.settings.enabled) return "未启用"
        if (state.provisioning) return state.provisioningMessage.ifBlank { "正在准备 .NET 运行时…" }
        if (runtime?.isRunning() != true) {
            return state.runtimeError.ifBlank { "内嵌 VRCFT 未启动" }
        }
        if (!osc.listening) return "内嵌 VRCFT 已启动，OSC 接收器未就绪"
        return if (osc.receiverPacketsReceived == 0L) {
            "已启动内嵌 VRCFT（监听 127.0.0.1:${osc.boundPort}），等待表情数据"
        } else {
            "已连接内嵌 VRCFT（${osc.receiverPacketsReceived} 个数据包）"
        }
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
        state.runtimeError = "$message，${delayMs / 1000} 秒后重试"
    }

    private fun runtimeLabel(install: VrcftDotnet.Install): String =
        if (install.local) "本地安装 .NET ${install.version}" else "系统 .NET ${install.version}"

    fun shutdown() {
        cancelProvisioning()
        stopRuntimeState()
        resetRestartBackoff()
        runtimeDir = ""
        installer = null
        bridgeLogged = false
        lastAvatarError = ""
        controlSendErrorNoted = false
        registry.clear()
    }

    companion object {
        private const val FORCE_RELEVANT_DELAY_MS = 8000L
        private const val INSTALLER_POLL_MS = 200u
        private const val PROVISION_RETRY_MS = 15_000L
        private const val RUNTIME_STABLE_MS = 10_000L
        private const val RESTART_BASE_DELAY_MS = 2_000L
        private const val RESTART_MAX_DELAY_MS = 30_000L
    }
}
