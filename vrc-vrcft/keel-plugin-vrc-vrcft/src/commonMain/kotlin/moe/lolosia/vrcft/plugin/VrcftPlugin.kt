package moe.lolosia.vrcft.plugin

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPluginOrNull

/**
 * VRC VRCFT 的 keel 入口：作为 vrc-panel 的扩展插件加载，
 * 经 vrc-panel-api（@PublicApi）读取当前模型并复用其 OSC 通道。
 */
@KeelPluginMain
class VrcftPlugin : Plugin {

    private var context: PluginContext? = null
    private var settings = VrcftSettings()
    private var status = ""
    private var lastError = ""
    private var avatarId = ""
    private var panelAvailable = false
    private var panel: VrcPanelPlugin? = null
    private var bridgeLogged = false
    private var pollJob: Job? = null

    private val service = object : VrcftUiApi {

        override suspend fun state(): VrcftSnapshot = VrcftSnapshot(
            enabled = settings.enabled,
            panelAvailable = panelAvailable,
            avatarId = avatarId,
            status = status,
            lastError = lastError,
        )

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
        pollJob?.cancel()
        pollJob = ctx.scope.launch(ctx.dispatchers.io) {
            while (true) {
                refreshPanelState()
                delay(2000)
            }
        }
        Log.info("VRC VRCFT 已启用（enabled=${settings.enabled}）")
    }

    override fun onDisable() {
        pollJob?.cancel()
        pollJob = null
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
            status = "未找到 VRC Panel 插件（依赖 vrc-panel）"
            lastError = ""
            return
        }
        panelAvailable = true
        avatarId = runCatching { current.avatarId() }.getOrElse {
            lastError = it.message ?: "读取 VRC Panel 模型信息失败"
            ""
        }
        if (lastError.isBlank()) {
            if (!bridgeLogged) {
                bridgeLogged = true
                Log.info("已连接 VRC Panel 插件（当前模型：${avatarId.ifBlank { "无" }}）")
            }
            status = if (settings.enabled) "已启用，等待接入 VRCFT 表情数据" else "未启用"
        }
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

        val PAGE = UiPage(
            id = "main",
            title = "VRC VRCFT",
            order = 40,
            entry = "index.html",
        )
    }
}
