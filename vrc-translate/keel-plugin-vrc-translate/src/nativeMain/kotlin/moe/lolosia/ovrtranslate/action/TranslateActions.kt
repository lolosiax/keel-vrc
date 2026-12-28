package moe.lolosia.ovrtranslate.action

import kotlinx.coroutines.CancellationException
import moe.lolosia.keel.api.Log
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.ovrtranslate.wheel.TranslateWheel
import moe.lolosia.ovrtranslate.xr.TranslateXrUi
import moe.lolosia.vrcpanel.VrcPanelPlugin

/**
 * 翻译界面动作处理器：负责桌面页启停/开终端、轮盘启停与语言轮换、窗口重开等交互编排。
 */
internal class TranslateActions(
    private val settingsProvider: () -> TranslationSettings,
    private val panelProvider: () -> VrcPanelPlugin?,
    private val wheel: TranslateWheel,
    private val xrUiProvider: () -> TranslateXrUi?,
    private val hasEngineProvider: () -> Boolean,
    private val isRunningProvider: () -> Boolean,
    private val startTranslation: suspend () -> String,
    private val stopTranslation: suspend () -> Unit,
    private val applySettings: (TranslationSettings) -> Unit,
    private val openConsole: suspend () -> String,
) {

    suspend fun handleUiAction(action: String) {
        when (action) {
            ACTION_START -> startFromUi()
            ACTION_STOP -> stopFromUi()
            ACTION_CONSOLE -> openConsoleFromUi()
            ACTION_OPEN_WINDOW -> xrUiProvider()?.requestReopenWindow()
            ACTION_TOGGLE_PANEL -> xrUiProvider()?.togglePanelVisible()
            ACTION_TOGGLE_SETTINGS -> xrUiProvider()?.toggleSettingsWindow()
            ACTION_WHEEL_TOGGLE -> toggleFromWheel()
            ACTION_WHEEL_REMOTE -> cycleLanguageFromWheel(true)
            ACTION_WHEEL_OUTPUT -> cycleLanguageFromWheel(false)
        }
    }

    /** 轮盘「扩展」扇区被选中：切换翻译引擎启停并同步标签。 */
    private suspend fun toggleFromWheel() {
        if (!hasEngineProvider()) {
            Log.warn("轮盘切换翻译失败：原生引擎尚未就绪")
            return
        }
        if (isRunningProvider()) {
            stopTranslation()
            Log.info("轮盘切换翻译：关闭")
        } else {
            val error = startTranslation()
            if (error.isNotBlank()) {
                Log.warn("轮盘启动翻译失败：$error")
            } else {
                Log.info("轮盘切换翻译：开启")
            }
        }
        val running = isRunningProvider()
        wheel.sync(running)
        runCatching { panelProvider()?.showToast(if (running) "翻译：已开启" else "翻译：已关闭", 1800) }
            .onFailure { Log.error("显示翻译 Toast 失败", cause = it) }
    }

    /** 轮盘多点击语言项：轮到下一个选项并持久化。 */
    private suspend fun cycleLanguageFromWheel(remote: Boolean) {
        val currentSettings = settingsProvider()
        val next = if (remote) {
            val options = listOf("auto", "zh", "en", "ja")
            val current = currentSettings.systemLanguage.lowercase().let { if (it in options) it else "auto" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            currentSettings.copy(systemLanguage = target)
        } else {
            val options = listOf("ja", "en")
            val current = currentSettings.micTargetLanguage.lowercase().let { if (it in options) it else "en" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            currentSettings.copy(micTargetLanguage = target)
        }
        applySettings(next)
        val updated = settingsProvider()
        Log.info(
            if (remote) "轮盘切换远端语言：${wheel.remoteLanguageLabel(updated.systemLanguage)}"
            else "轮盘切换输出语言：${wheel.outputLanguageLabel(updated.micTargetLanguage)}",
        )
    }

    private suspend fun startFromUi() {
        val xr = xrUiProvider() ?: return
        val screen = xr.desktopScreenRef ?: return
        if (screen.busy) return
        screen.busy = true
        screen.message = null
        xr.invalidateDesktop()
        val error = try {
            startTranslation()
        } catch (e: CancellationException) {
            screen.busy = false
            throw e
        } catch (e: Throwable) {
            Log.error("从桌面页启动翻译引擎失败", cause = e)
            e.message ?: "启动引擎失败"
        }
        screen.busy = false
        screen.message = error.ifBlank { null }
        xr.invalidateDesktop()
    }

    private suspend fun stopFromUi() {
        val xr = xrUiProvider() ?: return
        val screen = xr.desktopScreenRef ?: return
        if (screen.busy) return
        screen.busy = true
        screen.message = null
        xr.invalidateDesktop()
        val error = try {
            stopTranslation()
            null
        } catch (e: CancellationException) {
            screen.busy = false
            throw e
        } catch (e: Throwable) {
            Log.error("从桌面页停止翻译引擎失败", cause = e)
            e.message
        }
        screen.busy = false
        screen.message = error
        xr.invalidateDesktop()
    }

    private suspend fun openConsoleFromUi() {
        val xr = xrUiProvider() ?: return
        val screen = xr.desktopScreenRef ?: return
        val error = try {
            openConsole()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("从桌面页打开终端失败", cause = e)
            e.message ?: "打开终端失败"
        }
        screen.message = error.ifBlank { null }
        xr.invalidateDesktop()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_CONSOLE = "console"
        const val ACTION_OPEN_WINDOW = "open-window"
        const val ACTION_TOGGLE_PANEL = "toggle-panel"
        const val ACTION_TOGGLE_SETTINGS = "toggle-settings"
        const val ACTION_WHEEL_TOGGLE = "wheel-toggle"
        const val ACTION_WHEEL_REMOTE = "wheel-remote"
        const val ACTION_WHEEL_OUTPUT = "wheel-output"
    }
}
