package moe.lolosia.vrcls

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.Plugin
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keel.api.onWorker
import moe.lolosia.keelxr.api.DesktopHostProtocol
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelEvent
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.api.XrHostProtocol
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.keelxr.plugin.keelXrUiPluginOrNull
import moe.lolosia.vrcls.host.VrclsHost
import moe.lolosia.vrcls.xr.VrclsXrUi
import moe.lolosia.vrcpanel.VrcPanelPlugin
import moe.lolosia.vrcpanel.vrcPanelPluginOrNull

/**
 * VoiceLinkVR（VRCLS）迁移插件的 keel 入口。
 *
 * 桌面页面由 keel-xr-desktop 承载（主界面 / 翻译设置 / 账号与额度），VR 内由 keel-xr-ui 承载
 * 独立可关闭悬浮窗；聊天框输出经 vrc-panel 的 `@PublicApi`（OSC 通道），缺席时降级为提示。
 */
@KeelPluginMain
class VrclsPlugin : Plugin {

    private var context: PluginContext? = null
    @Volatile
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var xrUiHost: KeelXrUiPlugin? = null
    private var host: VrclsHost? = null
    private var xrUi: VrclsXrUi? = null
    private var restoreJob: Job? = null
    private var wheelJob: Job? = null
    private var wheelErrorNoted = false

    override fun onLoad(context: PluginContext) {
        this.context = context
    }

    override fun onEnable() {
        val ctx = context ?: return
        if (host != null) return
        // PublicApi 目录查找只能在 Worker 线程做；onEnable 已在 Worker 线程，先取一次代理，
        // 后续 suspend 方法自身走异步桥，可以在 IO 协程里调用。
        panel = runCatching { ctx.vrcPanelPluginOrNull }
            .onFailure { Log.error("查找 VRC Panel 插件代理失败", cause = it) }
            .getOrNull()
        xrUiHost = runCatching { ctx.keelXrUiPluginOrNull }
            .onFailure { Log.error("查找 keel-xr-ui 宿主代理失败", cause = it) }
            .getOrNull()
        if (xrUiHost != null) {
            Log.info("已接入 keel-xr-ui 宿主：VR 悬浮窗口可用")
        }
        val hostService = VrclsHost(ctx, panelProvider = { panel })
        hostService.initialize()
        host = hostService
        val ui = VrclsXrUi(
            ctx = ctx,
            xrHostProvider = { xrUiHost },
            snapshotProvider = { hostService.snapshot() },
            onAction = { action, arg -> hostService.handleAction(action, arg) },
            onSettingsChange = { next -> hostService.applySettings(next) },
        )
        xrUi = ui
        ui.start()
        restoreJob = ctx.scope.launch(ctx.dispatchers.io) {
            try {
                hostService.restoreSession()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("恢复 VRCLS 会话失败", cause = e)
            }
        }
        wheelJob = ctx.scope.launch(ctx.dispatchers.io) {
            try {
                registerWheelDeclaration(ctx)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("注册 VRCLS 系统轮盘声明失败", cause = e)
            }
        }
        Log.info("VRCLS 已启用（vrc-panel=${panel != null}, keel-xr-ui=${xrUiHost != null}）")
    }

    override fun onDisable() {
        restoreJob?.cancel()
        restoreJob = null
        wheelJob?.cancel()
        wheelJob = null
        val currentXrUiHost = xrUiHost
        xrUiHost = null
        val ui = xrUi
        xrUi = null
        ui?.stop()
        if (currentXrUiHost != null) {
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentXrUiHost.removeWheelDeclaration(PLUGIN_ID) }
                    .onFailure { Log.warn("移除 VRCLS 系统轮盘声明失败：${it.message}") }
                runCatching { currentXrUiHost.unregisterWindow(VrclsXrUi.VR_WINDOW_KEY) }
                    .onFailure { Log.warn("注销 VRCLS VR 窗口失败：${it.message}") }
            }
        }
        host = null
        panel = null
        wheelErrorNoted = false
        Log.info("VRCLS 已停止")
    }

    /** 把 VRCLS 主窗口与各页面注册到 keel-xr 系统轮盘；宿主启用顺序可能晚于插件，短暂等待重试。 */
    private suspend fun registerWheelDeclaration(ctx: PluginContext) {
        var host = xrUiHost
        if (host == null) {
            for (attempt in 0 until 15) {
                delay(100)
                val late = runCatching { ctx.onWorker { ctx.keelXrUiPluginOrNull } }.getOrNull()
                if (late != null) {
                    host = late
                    xrUiHost = late
                    Log.info("已延迟接入 keel-xr-ui 宿主：VRCLS 轮盘与 VR 悬浮窗口可用")
                    break
                }
            }
        }
        val activeHost = host ?: run {
            Log.info("未检测到 keel-xr-ui 宿主：不注册 VRCLS 系统轮盘槽位")
            return
        }
        val declaration = WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-vrcls.open",
                    title = "VRCLS",
                    iconId = "default",
                    order = 60,
                    action = ACTION_OPEN_WINDOW,
                    payload = PAGE_MAIN,
                    children = listOf(
                        WheelSlot(
                            id = "vrc-vrcls.main",
                            title = "主界面",
                            iconId = "default",
                            order = 0,
                            action = ACTION_OPEN_WINDOW,
                            payload = PAGE_MAIN,
                        ),
                        WheelSlot(
                            id = "vrc-vrcls.translate",
                            title = "翻译",
                            iconId = "default",
                            order = 1,
                            action = ACTION_OPEN_WINDOW,
                            payload = PAGE_TRANSLATE,
                        ),
                        WheelSlot(
                            id = "vrc-vrcls.vr",
                            title = "VR集成",
                            iconId = "default",
                            order = 2,
                            action = ACTION_OPEN_WINDOW,
                            payload = PAGE_VR,
                        ),
                        WheelSlot(
                            id = "vrc-vrcls.account",
                            title = "用户中心",
                            iconId = "default",
                            order = 3,
                            action = ACTION_OPEN_WINDOW,
                            payload = PAGE_ACCOUNT,
                        ),
                    ),
                ),
            ),
        )
        val error = try {
            activeHost.updateWheelDeclaration(declaration)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.message ?: "更新轮盘声明失败"
        }
        if (error.isBlank()) {
            wheelErrorNoted = false
            Log.info("VRCLS 系统轮盘声明已注册：vrc-vrcls.open（主界面/翻译/VR集成/用户中心）")
        } else if (!wheelErrorNoted) {
            wheelErrorNoted = true
            Log.warn("更新 VRCLS 轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_INPUT) {
            val event = DesktopHostProtocol.decodeDesktopInputEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == VrclsXrUi.DESKTOP_PAGE_KEY) xrUi?.postDesktopInput(event)
            return ByteArray(0)
        }
        if (message.channel == DesktopHostProtocol.CHANNEL_DESKTOP_PAGE_EVENT) {
            val event = DesktopHostProtocol.decodeDesktopPageEvent(message.payload) ?: return ByteArray(0)
            if (event.pageKey == VrclsXrUi.DESKTOP_PAGE_KEY) xrUi?.postDesktopPage(event)
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_EVENT) {
            val event = XrHostProtocol.decodeWindowEvent(message.payload) ?: return ByteArray(0)
            if (event.key == VrclsXrUi.VR_WINDOW_KEY) xrUi?.postWindow(event)
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WINDOW_INPUT) {
            val event = XrHostProtocol.decodeWindowInputEvent(message.payload) ?: return ByteArray(0)
            if (event.key == VrclsXrUi.VR_WINDOW_KEY) xrUi?.postWindowInput(event)
            return ByteArray(0)
        }
        if (message.channel == XrHostProtocol.CHANNEL_WHEEL_EVENT) {
            val event = XrHostProtocol.decodeWheelEvent(message.payload)
            if (event is WheelEvent.SlotSelected && event.pluginId == PLUGIN_ID) {
                Log.info("系统轮盘选择：${event.slotId}（${event.action}/${event.payload}）")
                val page = event.payload.takeIf { it in PAGES } ?: PAGE_MAIN
                xrUi?.requestOpenVrWindow(page)
            }
            return ByteArray(0)
        }
        return null
    }

    companion object {
        private const val PLUGIN_ID = "vrc-vrcls"
        private const val ACTION_OPEN_WINDOW = "open-window"
        private const val PAGE_MAIN = "main"
        private const val PAGE_TRANSLATE = "translate"
        private const val PAGE_VR = "vr"
        private const val PAGE_ACCOUNT = "account"
        private val PAGES = setOf(PAGE_MAIN, PAGE_TRANSLATE, PAGE_VR, PAGE_ACCOUNT)
    }
}
