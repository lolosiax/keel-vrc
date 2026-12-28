package moe.lolosia.vrcft.action

import kotlinx.coroutines.CancellationException
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcft.host.HostSupervisor
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.registry.RegistryService
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcft.xr.VrcftXrUi
import moe.lolosia.vrcpanel.VrcPanelPlugin

/** VRCFT 页面动作与轮盘启停处理器。 */
internal class VrcftActions(
    private val state: VrcftState,
    private val registry: RegistryService,
    private val supervisor: HostSupervisor,
    private val panelProvider: () -> VrcPanelPlugin?,
    private val xrUiProvider: () -> VrcftXrUi?,
    private val applySettings: (VrcftSettings) -> Unit,
    private val saveSettings: suspend (VrcftSettings) -> Unit,
    private val openConsole: suspend () -> String,
) {

    suspend fun handleUiAction(rawAction: String, arg: String) {
        val fromVr = rawAction.startsWith("vr.")
        val action = rawAction.removePrefix("vr.")
        val xr = xrUiProvider() ?: return
        val screen = (if (fromVr) xr.vrScreenRef else xr.desktopScreenRef) ?: return
        when (action) {
            "module-action" -> {
                val error = try {
                    registry.moduleAction(arg)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("模块库操作失败（${arg.take(40)}）", cause = e)
                    e.message ?: "模块库操作失败"
                }
                if (error.isNotBlank()) Log.error("模块库操作失败（${arg.take(40)}）：$error")
                screen.setMessage(error.ifBlank { null })
                xr.invalidateAll()
            }
            "copy-logs" -> {
                val logs = screen.snapshot.logs.joinToString("\n")
                screen.setCopyStatus(xr.copyLogs(logs))
                xr.invalidateAll()
            }
            "open-url" -> xr.openExternalUrl(arg, screen)
            "open-console" -> {
                val error = try {
                    openConsole()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.error("打开终端失败", cause = e)
                    e.message ?: "打开终端失败"
                }
                screen.setMessage(error.ifBlank { null })
                xr.invalidateAll()
            }
            "save-settings" -> {
                if (screen.busy) return
                screen.busy = true
                xr.invalidateAll()
                val error = try {
                    saveSettings(VrcftSettings(enabled = screen.enabled))
                    ""
                } catch (e: CancellationException) {
                    screen.busy = false
                    throw e
                } catch (e: Throwable) {
                    Log.error("保存 VRCFT 设置失败", cause = e)
                    e.message ?: "保存设置失败"
                }
                screen.busy = false
                if (error.isNotBlank()) {
                    screen.setMessage(error)
                    // 保存失败时把开关回滚到当前生效值
                    if (screen.syncSettings(state.settings.enabled, force = true)) xr.invalidateAll()
                } else {
                    screen.markSettingsSaved()
                    screen.setMessage("设置已保存")
                    xr.syncEnabledNow(state.settings.enabled)
                }
                xr.invalidateAll()
            }
        }
    }

    /** 轮盘切换面捕启停并同步标签与日志。 */
    suspend fun toggleEnabledFromWheel() {
        val next = state.settings.copy(enabled = !state.settings.enabled)
        applySettings(next)
        val xr = xrUiProvider()
        if (xr?.isVrWindowClosed == true) xr.requestOpenVrWindow()
        xr?.markSettingsSavedAll()
        supervisor.refreshPanelState()
        val stateLabel = if (next.enabled) "开启" else "关闭"
        runCatching { panelProvider()?.showToast("面捕：$stateLabel", 1800) }
            .onFailure { Log.error("显示面捕 Toast 失败", cause = it) }
        Log.info("轮盘切换面捕：$stateLabel")
        state.appendLog("轮盘切换面捕：$stateLabel")
    }
}
