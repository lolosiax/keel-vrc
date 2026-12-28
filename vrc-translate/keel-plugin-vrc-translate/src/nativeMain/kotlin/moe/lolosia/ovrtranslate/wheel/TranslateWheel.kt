package moe.lolosia.ovrtranslate.wheel

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import moe.lolosia.keel.api.Log
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.vrcpanel.api.VrcPanelWheelChild
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.VrcPanelPlugin

/**
 * 翻译轮盘项同步：keel-xr-ui 宿主存在时写系统轮盘声明，否则经 vrc-panel-api 注册扩展项与子菜单。
 */
internal class TranslateWheel(
    private val settingsProvider: () -> TranslationSettings,
    private val panelProvider: () -> VrcPanelPlugin?,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
    private val panelShownProvider: () -> Boolean,
    private val settingsShownProvider: () -> Boolean,
) {

    @Volatile
    private var wheelLabel = ""
    @Volatile
    private var wheelErrorNoted = false
    @Volatile
    private var wheelMenuSig = ""
    private var wheelMenuErrorSig = ""
    private var xrWheelSign = ""

    fun reset() {
        wheelLabel = ""
        wheelMenuSig = ""
        wheelErrorNoted = false
        wheelMenuErrorSig = ""
        xrWheelSign = ""
    }

    fun remoteLanguageLabel(code: String): String = when (code.lowercase()) {
        "zh", "cn" -> "中文"
        "en" -> "英文"
        "ja", "jp" -> "日语"
        else -> "自动"
    }

    fun outputLanguageLabel(code: String): String = when (code.lowercase()) {
        "ja", "jp" -> "日语"
        else -> "英语"
    }

    suspend fun sync(running: Boolean) {
        if (xrHostProvider() != null) {
            syncXrWheelDeclaration(running)
            return
        }
        val target = panelProvider() ?: return
        val label = if (running) "翻译：开" else "翻译：关"
        if (label != wheelLabel) {
            val error = try {
                target.registerWheelEntry(
                    VrcPanelWheelEntry(key = WHEEL_KEY, label = label, action = WHEEL_ACTION),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("注册翻译轮盘项异常", cause = e)
                e.message ?: "注册轮盘项失败"
            }
            if (error.isBlank()) {
                wheelLabel = label
                wheelErrorNoted = false
            } else if (!wheelErrorNoted) {
                wheelErrorNoted = true
                Log.error("注册翻译轮盘项失败：$error")
            }
        }
        syncWheelMenu(running)
    }

    /** 把翻译轮盘声明（根槽位 + 五个子项）同步到 keel-xr 系统轮盘。 */
    private suspend fun syncXrWheelDeclaration(running: Boolean) {
        val host = xrHostProvider() ?: return
        val settings = settingsProvider()
        val state = if (running) "已开启" else "已关闭"
        val remote = remoteLanguageLabel(settings.systemLanguage)
        val output = outputLanguageLabel(settings.micTargetLanguage)
        val panelState = if (panelShownProvider()) "显示中" else "已隐藏"
        val settingsState = if (settingsShownProvider()) "显示中" else "已隐藏"
        val signature = "$state|$remote|$output|$panelState|$settingsState"
        if (signature == xrWheelSign) return
        val declaration = WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-translate.open",
                    title = "实时翻译",
                    iconId = "default",
                    order = 40,
                    action = "toggle",
                    payload = state,
                    children = listOf(
                        WheelSlot(
                            id = WHEEL_KEY,
                            title = "翻译开关",
                            iconId = "default",
                            order = 0,
                            action = "toggle",
                            payload = state,
                        ),
                        WheelSlot(
                            id = "vrc-translate.remote-language",
                            title = "远端语言：$remote",
                            iconId = "default",
                            order = 1,
                            action = "cycle-remote",
                            payload = remote,
                        ),
                        WheelSlot(
                            id = "vrc-translate.output-language",
                            title = "输出语言：$output",
                            iconId = "default",
                            order = 2,
                            action = "cycle-output",
                            payload = output,
                        ),
                        WheelSlot(
                            id = "vrc-translate.panel",
                            title = "翻译面板：$panelState",
                            iconId = "default",
                            order = 3,
                            action = ACTION_TOGGLE_PANEL,
                            payload = panelState,
                        ),
                        WheelSlot(
                            id = "vrc-translate.settings",
                            title = "设置：$settingsState",
                            iconId = "default",
                            order = 4,
                            action = ACTION_TOGGLE_SETTINGS,
                            payload = settingsState,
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
            Log.error("更新翻译轮盘声明异常", cause = e)
            e.message ?: "更新轮盘声明失败"
        }
        if (error.isBlank()) {
            xrWheelSign = signature
            wheelErrorNoted = false
        } else if (!wheelErrorNoted) {
            wheelErrorNoted = true
            Log.error("更新翻译轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    private suspend fun syncWheelMenu(running: Boolean) {
        val target = panelProvider() ?: return
        val settings = settingsProvider()
        val state = if (running) "已开启" else "已关闭"
        val remote = remoteLanguageLabel(settings.systemLanguage)
        val output = outputLanguageLabel(settings.micTargetLanguage)
        val signature = "$state|$remote|$output"
        if (signature == wheelMenuSig || signature == wheelMenuErrorSig) return
        val menu = VrcPanelWheelMenu(
            id = "vrc-translate.open",
            label = "实时翻译",
            description = "翻译：$state",
            icon = "bi-translate",
            children = listOf(
                VrcPanelWheelChild(
                    offset = 0,
                    label = "翻译开关",
                    description = state,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.toggle",
                    kind = 0,
                ),
                VrcPanelWheelChild(
                    offset = 1,
                    label = "远端语言",
                    description = remote,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.remote-language",
                    kind = 1,
                ),
                VrcPanelWheelChild(
                    offset = -1,
                    label = "输出语言",
                    description = output,
                    icon = "bi-translate",
                    action = "wheel-entry",
                    arg = "vrc-translate.output-language",
                    kind = 1,
                ),
            ),
        )
        val error = try {
            target.updateWheelMenu(menu)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("更新翻译轮盘菜单异常", cause = e)
            e.message ?: "更新轮盘菜单失败"
        }
        if (error.isBlank()) {
            wheelMenuSig = signature
            wheelMenuErrorSig = ""
        } else {
            wheelMenuErrorSig = signature
            Log.error("更新翻译轮盘菜单失败：$error")
        }
    }

    companion object {
        const val WHEEL_KEY = "vrc-translate.toggle"
        const val PANEL_SLOT_ID = "vrc-translate.panel"
        const val SETTINGS_SLOT_ID = "vrc-translate.settings"
        private const val PLUGIN_ID = "vrc-translate"
        private const val WHEEL_ACTION = "toggle"
        const val ACTION_TOGGLE_PANEL = "toggle-panel"
        const val ACTION_TOGGLE_SETTINGS = "toggle-settings"
    }
}
