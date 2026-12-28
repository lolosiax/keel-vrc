package moe.lolosia.vrcft.wheel

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import moe.lolosia.keel.api.Log
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.vrcft.state.VrcftState
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.VrcPanelPlugin

/** 面捕轮盘项同步：keel-xr-ui 存在时写系统轮盘声明，否则经 vrc-panel-api 注册扩展项与菜单。 */
internal class VrcftWheel(
    private val state: VrcftState,
    private val panelProvider: () -> VrcPanelPlugin?,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
) {

    @Volatile
    private var wheelLabel = ""
    @Volatile
    private var wheelErrorNoted = false
    @Volatile
    private var xrWheelErrorNoted = false
    private var xrWheelSign = ""

    fun reset() {
        wheelLabel = ""
        wheelErrorNoted = false
        xrWheelSign = ""
        xrWheelErrorNoted = false
    }

    /** 注册/更新轮盘扩展项标签（面捕：开/关）；标签未变化时不重复调用。 */
    suspend fun sync() {
        val label = if (state.settings.enabled) "面捕：开" else "面捕：关"
        if (xrHostProvider() != null) {
            syncXrWheelDeclaration(label)
            return
        }
        val current = panelProvider() ?: return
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
        val host = xrHostProvider() ?: return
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
        val error = try {
            host.updateWheelDeclaration(declaration)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.message ?: "更新轮盘声明失败"
        }
        if (error.isBlank()) {
            xrWheelSign = label
            xrWheelErrorNoted = false
        } else if (!xrWheelErrorNoted) {
            xrWheelErrorNoted = true
            Log.warn("更新面捕轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    companion object {
        const val WHEEL_KEY = "vrc-vrcft.toggle"
        private const val PLUGIN_ID = "vrc-vrcft"
        private const val WHEEL_ACTION = "toggle"
        private const val ACTION_OPEN_WINDOW = "open-window"
    }
}
