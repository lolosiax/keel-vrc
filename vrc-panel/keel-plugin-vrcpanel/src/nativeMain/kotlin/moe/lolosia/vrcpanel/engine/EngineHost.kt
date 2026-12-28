package moe.lolosia.vrcpanel.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.wcstr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.state.VrcPanelState
import platform.posix.getenv

/**
 * 原生悬浮窗引擎（`vrcp_engine.dll`）生命周期宿主：
 * 负责加载/启动/停止与桌面模拟器（ovr-mock）路径解析，界面状态经 [VrcPanelState.overlayError] 广播。
 */
@OptIn(ExperimentalForeignApi::class)
internal class EngineHost(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    private val settingsProvider: () -> VrcPanelSettings,
    private val dataDir: String,
    private val uiDir: String,
    private val engineDllPath: String,
    private val xrWheelHostActive: () -> Boolean,
    private val onEngineStarted: () -> Unit,
    private val onChanged: () -> Unit,
) {

    var api: EngineApi? = null
        private set

    private var mockRetryAttempts = 0

    fun start() {
        if (engineDllPath.isBlank()) {
            state.overlayError = "缺少原生引擎资源"
            Log.error("启动引擎失败：缺少原生引擎资源（vrcp_engine.dll 未物化）")
            onChanged()
            return
        }
        val loaded = api ?: EngineApi.load(engineDllPath)
        if (loaded == null) {
            state.overlayError = "加载 vrcp_engine.dll 失败：$engineDllPath"
            Log.error(state.overlayError)
            onChanged()
            return
        }
        api = loaded
        loaded.bindActions()
        val settings = settingsProvider()
        val desktopMode = settings.runtimeMode.equals("desktop", ignoreCase = true)
        val openvrDll = if (desktopMode) resolveMockOpenVrDll() else ""
        if (desktopMode && openvrDll.isBlank()) {
            state.overlayError = "桌面调试模式需要 ovr-mock-plugin（未找到 mock openvr_api.dll）"
            Log.error(state.overlayError)
            onChanged()
            // ovr-mock-plugin 可能比 vrc-panel 后启用：有限次重试等待它物化 mock DLL
            if (mockRetryAttempts < 8) {
                mockRetryAttempts += 1
                ctx.scope.launch(ctx.dispatchers.io) {
                    delay(1000)
                    if (!loaded.isRunning() && settingsProvider().runtimeMode.equals("desktop", ignoreCase = true)) {
                        start()
                    }
                }
            }
            return
        }
        // keel-xr-ui 宿主接管系统轮盘时关闭原生叠加轮盘，避免同进程出现两套轮盘
        val engineSettings = if (xrWheelHostActive()) settings.copy(wheelEnabled = false) else settings
        val code = loaded.start(engineSettings, dataDir, uiDir, openvrDll)
        if (code == 0) {
            loaded.setWheelBoundaryStrength(settings.wheelBoundaryStrength.coerceIn(1, 20).toDouble())
            mockRetryAttempts = 0
            state.overlayError = ""
            if (desktopMode) {
                Log.info("桌面调试模拟器悬浮窗已启动（ovr-mock）")
            } else {
                Log.info("SteamVR 悬浮窗已启动")
            }
            onEngineStarted()
            return
        }
        state.overlayError = loaded.lastError().ifBlank { "启动 OpenVR 悬浮窗失败（code=$code）" }
        Log.error("启动 OpenVR 悬浮窗失败（code=$code）：${state.overlayError}")
        onChanged()
    }

    fun stop() {
        runCatching { api?.stop() }
            .onFailure { Log.error("停止原生引擎失败", cause = it) }
    }

    /** 桌面调试模式的 mock 运行时路径：环境变量优先，其次同数据根下的 ovr-mock 插件目录。 */
    private fun resolveMockOpenVrDll(): String {
        val fromEnv = getenv("KEEL_OVR_MOCK_DLL")?.toKString().orEmpty().trim()
        if (fromEnv.isNotBlank() && fileExists(fromEnv)) return fromEnv
        val trimmed = dataDir.trimEnd('\\', '/')
        val separator = trimmed.lastIndexOfAny(charArrayOf('\\', '/'))
        if (separator > 0) {
            val dataRoot = trimmed.substring(0, separator)
            val candidate = "$dataRoot\\ovr-mock\\openvr_api.dll"
            if (fileExists(candidate)) return candidate
        }
        val local = "$dataDir\\..\\ovr-mock\\openvr_api.dll"
        return if (fileExists(local)) local else ""
    }

    private fun fileExists(path: String): Boolean = memScoped {
        val attributes = platform.windows.GetFileAttributesW(path.wcstr.ptr)
        attributes != 0xFFFFFFFFu
    }
}
