package moe.lolosia.ovrtranslate.plugin

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import moe.lolosia.keel.api.*
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.*
import moe.lolosia.keel.api.messaging.*
import moe.lolosia.keel.ui.UiPage
import moe.lolosia.ovrtranslate.api.TranslationUiApi
import moe.lolosia.ovrtranslate.api.TranslationUiDispatcher
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.EngineStatus
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.vrcpanel.api.*
import moe.lolosia.vrcpanel.plugin.VrcPanelPlugin
import moe.lolosia.vrcpanel.plugin.vrcPanelPlugin

/**
 * OVR Translate 的 keel 入口：
 * - 向通用 WebView 壳登记配置页面（资源在 `ui/`）并提供 `TranslationUiApi` 分发器；
 * - 把 `.keel` 里的原生 DLL 与 whisper 运行器物化，拉起 `ovrt_engine.dll`；
 * - 强依赖 vrc-panel：聊天框消息走其 OSC 通道，翻译悬浮窗注册为通用 overlay surface（MVVM）；
 * - 持久化配置，并在模型缺失时自动下载。
 */
@KeelPluginMain
class OvrTranslatePlugin : Plugin {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var context: PluginContext? = null
    private var engine: EngineApi? = null
    private var settings = TranslationSettings()
    private var nativeDir = ""
    private var whisperDir = ""
    private var segmentDir = ""
    private var modelPath = ""
    @Volatile
    private var panel: VrcPanelPlugin? = null
    @Volatile
    private var surfaceReady = false
    @Volatile
    private var surfaceError = ""
    @Volatile
    private var wheelLabel = ""
    @Volatile
    private var wheelMenuSig = ""
    @Volatile
    private var wheelErrorNoted = false
    private var chatboxJob: Job? = null
    private var overlayJob: Job? = null
    private var modelJob: Job? = null
    private var surfaceRevision = 0L
    private var lastOverlayVisible: Boolean? = null
    private var lastOverlayTransform: VrcPanelOverlayTransform? = null
    private val chatboxQueue = Channel<String>(Channel.UNLIMITED)

    private val service = object : TranslationUiApi {

        override suspend fun state(): TranslationSnapshot {
            val api = engine ?: return TranslationSnapshot(note = "引擎尚未启动")
            val text = runCatching { api.statusJson() }.getOrNull().orEmpty()
            val status = runCatching {
                json.decodeFromString(EngineStatus.serializer(), text)
            }.getOrElse { EngineStatus() }
            val running = status.running
            return TranslationSnapshot(
                running = running,
                overlayConnected = surfaceReady,
                overlayError = surfaceError,
                systemCapturing = status.systemCapturing && running,
                micCapturing = status.micCapturing && running,
                systemError = if (running) status.systemError else "",
                micError = if (running) status.micError else "",
                segments = status.segments,
                translations = status.translations,
                oscSent = status.oscSent,
                note = status.note,
                lastError = if (running) status.lastError else "",
                history = status.history,
            )
        }

        override suspend fun settings(): TranslationSettings = this@OvrTranslatePlugin.settings

        override suspend fun saveSettings(settings: TranslationSettings) {
            applySettings(settings)
        }

        override suspend fun start(): String {
            val api = engine ?: return "原生引擎尚未就绪"
            if (api.isRunning()) api.stop()
            val code = api.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
            if (code != 0) {
                val error = api.lastError()
                Log.warn("启动引擎失败 code=$code message=$error")
                api.setNote("启动引擎失败：$error")
                return "启动引擎失败：$error"
            }
            api.setNote("")
            Log.info("引擎已重新启动")
            syncWheelEntry(true)
            return ""
        }

        override suspend fun stop() {
            val api = engine ?: return
            api.stop()
            api.setNote("引擎已停止")
            Log.info("OVR Translate 引擎已停止")
            syncWheelEntry(false)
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
        context.ui.provide(TranslationUiDispatcher(service))
    }

    override fun onEnable() {
        val context = this.context ?: return
        if (engine != null) return
        val vrcPanel = runCatching { context.vrcPanelPlugin }.getOrElse {
            throw IllegalStateException("OVR Translate 需要同进程加载 vrc-panel 插件：${it.message}")
        }
        panel = vrcPanel

        val native = context.materialize("native")
        val whisper = context.materialize("whisper")
        nativeDir = native
        whisperDir = whisper

        val stored = runCatching { context.config.read<TranslationSettings>("translate") }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存翻译设置，使用默认 AUTODL DeepSeek 配置")
                } else {
                    Log.warn("读取翻译设置失败：${it::class.simpleName} ${it.message}")
                }
            }
            .getOrElse { TranslationSettings() }
        settings = stored

        val dataDir = context.dataDir
        segmentDir = "$dataDir\\segments"
        val whisperDataDir = "$dataDir\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        modelPath = "$whisperDataDir\\$modelFile"

        val engineApi = EngineApi.load("$native\\ovrt_engine.dll")
            ?: throw IllegalStateException("加载 ovrt_engine.dll 失败（$native）")
        engineApi.ensureDirectory(segmentDir)
        engineApi.ensureDirectory(whisperDataDir)
        val engineCode = engineApi.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
        if (engineCode != 0) {
            val message = engineApi.lastError()
            engineApi.close()
            throw IllegalStateException("原生引擎启动失败 code=$engineCode message=$message")
        }
        engine = engineApi
        Log.info("原生引擎已启动：segment=$segmentDir model=$modelPath")

        setupChatboxSink(context, engineApi, vrcPanel)
        startOverlaySync(context, vrcPanel)
        ensureModel(context, whisperDataDir, modelFile)
    }

    override fun onDisable() {
        val ctx = context
        ctx?.ui?.unprovide("translation")
        ctx?.ui?.unregister(PAGE.id)
        chatboxJob?.cancel()
        chatboxJob = null
        overlayJob?.cancel()
        overlayJob = null
        modelJob?.cancel()
        modelJob = null
        surfaceReady = false
        val currentEngine = engine
        engine = null
        if (currentEngine != null) {
            currentEngine.setChatboxSink(null)
            Log.info("正在停止原生引擎")
            runCatching { currentEngine.stop() }
                .onFailure { Log.warn("停止原生引擎失败：${it.message}") }
            Log.info("原生引擎已停止")
        }
        val currentPanel = panel
        panel = null
        wheelLabel = ""
        wheelMenuSig = ""
        wheelErrorNoted = false
        if (currentPanel != null) {
            // 插件 scope 正在停止，不能挂在它下面移除 surface / 轮盘项；用独立作用域完成一次清理
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { currentPanel.overlayRemove(SURFACE_KEY) }
                    .onFailure { Log.warn("移除翻译悬浮窗失败：${it.message}") }
                runCatching { currentPanel.unregisterWheelEntry(WHEEL_KEY) }
                    .onFailure { Log.warn("注销翻译轮盘项失败：${it.message}") }
            }
        }
        Log.info("OVR Translate 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
        if (message.channel == WHEEL_EVENT_CHANNEL) {
            val event = runCatching {
                json.decodeFromString(VrcPanelWheelEvent.serializer(), message.payload.decodeToString())
            }.getOrNull() ?: return ByteArray(0)
            val ctx = context
            if (ctx == null) {
                Log.warn("轮盘翻译动作失败：插件尚未就绪")
                return ByteArray(0)
            }
            when (event.key) {
                WHEEL_KEY, "vrc-translate.open" -> ctx.scope.launch(ctx.dispatchers.io) { toggleFromWheel() }
                "vrc-translate.remote-language" -> ctx.scope.launch(ctx.dispatchers.io) { cycleLanguageFromWheel(true) }
                "vrc-translate.output-language" -> ctx.scope.launch(ctx.dispatchers.io) { cycleLanguageFromWheel(false) }
            }
            return ByteArray(0)
        }
        if (message.channel != "vrc-panel/overlay-event") return null
        return runCatching {
            val event = json.decodeFromString(VrcPanelOverlayEvent.serializer(), message.payload.decodeToString())
            Log.info("翻译悬浮窗事件：type=${event.type} action=${event.action} arg=${event.arg}")
            ByteArray(0)
        }.getOrElse {
            Log.warn("解析翻译悬浮窗事件失败：${it.message}")
            ByteArray(0)
        }
    }

    /** 轮盘「扩展」扇区被选中：切换翻译引擎启停并同步标签。 */
    private suspend fun toggleFromWheel() {
        val api = engine
        if (api == null) {
            Log.warn("轮盘切换翻译失败：原生引擎尚未就绪")
            return
        }
        if (api.isRunning()) {
            service.stop()
            Log.info("轮盘切换翻译：关闭")
        } else {
            val error = service.start()
            if (error.isNotBlank()) {
                Log.warn("轮盘启动翻译失败：$error")
            } else {
                Log.info("轮盘切换翻译：开启")
            }
        }
        val running = engine?.isRunning() == true
        syncWheelEntry(running)
        runCatching { panel?.showToast(if (running) "翻译：已开启" else "翻译：已关闭", 1800) }
            .onFailure { Log.warn("显示翻译 Toast 失败：${it.message}") }
    }

    /** 轮盘多点击语言项：轮到下一个选项并持久化。 */
    private suspend fun cycleLanguageFromWheel(remote: Boolean) {
        val next = if (remote) {
            val options = listOf("auto", "zh", "en", "ja")
            val current = settings.systemLanguage.lowercase().let { if (it in options) it else "auto" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            settings.copy(systemLanguage = target)
        } else {
            val options = listOf("ja", "en")
            val current = settings.micTargetLanguage.lowercase().let { if (it in options) it else "en" }
            val target = options[(options.indexOf(current) + 1) % options.size]
            settings.copy(micTargetLanguage = target)
        }
        applySettings(next)
        Log.info(
            if (remote) "轮盘切换远端语言：${remoteLanguageLabel(settings.systemLanguage)}"
            else "轮盘切换输出语言：${outputLanguageLabel(settings.micTargetLanguage)}",
        )
    }

    private fun remoteLanguageLabel(code: String): String = when (code.lowercase()) {
        "zh", "cn" -> "中文"
        "en" -> "英文"
        "ja", "jp" -> "日语"
        else -> "自动"
    }

    private fun outputLanguageLabel(code: String): String = when (code.lowercase()) {
        "ja", "jp" -> "日语"
        else -> "英语"
    }

    /** 注册/更新轮盘扩展项标签（翻译：开/关）以及「实时翻译」主项的子菜单与状态。 */
    private suspend fun syncWheelEntry(running: Boolean) {
        val target = panel ?: return
        val label = if (running) "翻译：开" else "翻译：关"
        if (label != wheelLabel) {
            val error = runCatching {
                target.registerWheelEntry(
                    VrcPanelWheelEntry(key = WHEEL_KEY, label = label, action = WHEEL_ACTION),
                )
            }.getOrElse { it.message ?: "注册轮盘项失败" }
            if (error.isBlank()) {
                wheelLabel = label
                wheelErrorNoted = false
            } else if (!wheelErrorNoted) {
                wheelErrorNoted = true
                Log.warn("注册翻译轮盘项失败：$error")
            }
        }
        syncWheelMenu(running)
    }

    private suspend fun syncWheelMenu(running: Boolean) {
        val target = panel ?: return
        val state = if (running) "已开启" else "已关闭"
        val remote = remoteLanguageLabel(settings.systemLanguage)
        val output = outputLanguageLabel(settings.micTargetLanguage)
        val signature = "$state|$remote|$output"
        if (signature == wheelMenuSig) return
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
        val error = runCatching { target.updateWheelMenu(menu) }.getOrElse { it.message ?: "更新轮盘菜单失败" }
        if (error.isBlank()) {
            wheelMenuSig = signature
        } else {
            Log.warn("更新翻译轮盘菜单失败：$error")
        }
    }

    /** 聊天框译文统一交给 vrc-panel 的 OSC 通道（强依赖，无原生 UDP 回退）。 */
    private fun setupChatboxSink(context: PluginContext, api: EngineApi, target: VrcPanelPlugin) {
        api.setChatboxSink { text -> chatboxQueue.trySend(text) }
        chatboxJob = context.scope.launch(context.dispatchers.io) {
            Log.info("聊天框 OSC 已接入 VRC Panel 通道")
            for (text in chatboxQueue) {
                val error = runCatching { target.sendChatbox(text, true, false) }
                    .getOrElse { it.message ?: "经 VRC Panel 发送聊天框消息失败" }
                if (error.isNotBlank()) {
                    Log.warn("经 VRC Panel 发送聊天框消息失败：$error")
                }
            }
        }
    }

    /** 向 vrc-panel 注册翻译 surface，并把原生状态快照持续推送为 ViewModel。 */
    private fun startOverlaySync(context: PluginContext, target: VrcPanelPlugin) {
        overlayJob = context.scope.launch(context.dispatchers.io) {
            while (isActive) {
                runCatching { syncOverlayOnce(target) }
                    .onFailure { Log.warn("同步翻译悬浮窗失败：${it.message}") }
                delay(300)
            }
        }
    }

    private suspend fun syncOverlayOnce(target: VrcPanelPlugin) {
        val api = engine
        val status = if (api == null) {
            EngineStatus()
        } else {
            val statusText = api.statusJson()
            runCatching { json.decodeFromString(EngineStatus.serializer(), statusText) }
                .getOrElse { EngineStatus() }
        }
        val running = api?.isRunning() == true && status.running
        syncWheelEntry(running)
        // 引擎停止时自动隐藏悬浮窗，避免停在旧画面/旧错误上
        val spec = overlaySpec(visible = settings.overlayEnabled && running)
        if (!surfaceReady) {
            val error = runCatching { target.overlayCreate(spec) }
                .getOrElse { it.message ?: "创建翻译悬浮窗失败" }
            if (error.isNotBlank()) {
                surfaceError = error
                return
            }
            surfaceReady = true
            surfaceError = ""
            lastOverlayVisible = spec.visible
            lastOverlayTransform = spec.transform
            Log.info("翻译悬浮窗 surface 已注册：$SURFACE_KEY")
        }
        if (lastOverlayVisible != spec.visible || lastOverlayTransform != spec.transform) {
            val error = runCatching { target.overlayUpdateSurface(spec) }
                .getOrElse { it.message ?: "更新翻译悬浮窗失败" }
            if (error.isBlank()) {
                lastOverlayVisible = spec.visible
                lastOverlayTransform = spec.transform
            } else {
                surfaceError = error
            }
        }
        if (api == null) return
        val systemItems = status.history.filter { it.channel == "system" }
        val newest = systemItems.getOrNull(0)
        val previous = systemItems.getOrNull(1)
        val scalars = buildMap {
            put("title", "OVR Translate")
            put("subtitle", "实时同传 · 系统音频 → 中文")
            put(
                "status",
                when {
                    !running -> "引擎已停止"
                    status.systemCapturing -> "正在聆听系统音频…"
                    status.micCapturing -> "麦克风采集中…"
                    else -> "等待系统音频…"
                },
            )
            put("original", if (running) newest?.original.orEmpty() else "")
            put("translated", if (running) newest?.translated.orEmpty() else "")
            put("previous", if (running) previous?.translated.orEmpty() else "")
            put("error", if (running) status.lastError.ifBlank { status.systemError } else "")
            put(
                "note",
                if (running) "分段 ${status.segments} · 译文 ${status.translations} · OSC ${status.oscSent}" else "引擎已停止",
            )
        }
        surfaceRevision += 1
        val error = runCatching {
            target.overlaySetViewModel(
                VrcPanelOverlayViewModel(
                    key = SURFACE_KEY,
                    scalars = scalars,
                    rows = emptyList(),
                    revision = surfaceRevision,
                ),
            )
        }.getOrElse { it.message ?: "推送翻译悬浮窗 ViewModel 失败" }
        if (error.isNotBlank()) {
            // 引擎重启后 surface 会丢失，清掉标记让下一轮重新注册
            surfaceReady = false
            surfaceError = error
        }
    }

    private fun overlaySpec(visible: Boolean): VrcPanelOverlaySurface = VrcPanelOverlaySurface(
        key = SURFACE_KEY,
        title = "OVR Translate",
        widthPx = SURFACE_WIDTH,
        heightPx = SURFACE_HEIGHT,
        rml = SURFACE_RML,
        rcss = SURFACE_RCSS,
        visible = visible,
        interactive = false,
        clickThrough = true,
        inputMode = "none",
        transform = VrcPanelOverlayTransform(
            offsetX = settings.overlayOffsetX,
            offsetY = settings.overlayOffsetY,
            distance = settings.overlayDistance,
            scale = settings.overlayScale,
            opacity = settings.overlayOpacity,
        ),
    )

    private fun applySettings(next: TranslationSettings) {
        val context = this.context ?: return
        settings = next
        runCatching {
            context.config.write(TranslationSettings.serializer(), settings, "translate")
            context.config.save()
        }.onFailure {
            Log.warn("保存翻译设置失败：${it.message}")
        }

        val whisperDataDir = "${context.dataDir}\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        val nextModelPath = "$whisperDataDir\\$modelFile"
        val modelChanged = nextModelPath != modelPath
        modelPath = nextModelPath
        val api = engine
        if (api != null) {
            api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
        }
        if (modelChanged) {
            ensureModel(context, whisperDataDir, modelFile)
        }
        context.scope.launch(context.dispatchers.io) {
            runCatching { syncWheelMenu(engine?.isRunning() == true) }
                .onFailure { Log.warn("同步翻译轮盘状态失败：${it.message}") }
        }
    }

    private fun ensureModel(context: PluginContext, whisperDataDir: String, modelFile: String) {
        val api = engine ?: return
        if (api.pathExists(modelPath)) {
            Log.info("ASR 模型已就绪：$modelPath")
            api.setNote("")
            return
        }
        val url = settings.whisperModelUrl
        if (url.isBlank()) {
            api.setNote("未配置 ASR 模型下载地址，无法启用语音识别")
            return
        }
        api.setNote("ASR 模型缺失，开始下载：$modelFile")
        Log.info("开始下载 ASR 模型：$url -> $modelPath")
        modelJob?.cancel()
        modelJob = context.scope.launch(context.dispatchers.io) {
            val result = runCatching {
                api.ensureDirectory(whisperDataDir)
                val out = ByteArray(512)
                val code = api.downloadFile(url, modelPath, settings.proxy, out)
                code to out.toCString()
            }.getOrElse { -1 to (it.message ?: "下载异常") }
            val (code, detail) = result
            if (code == 0) {
                Log.info("ASR 模型下载完成：$modelPath")
                api.setNote("ASR 模型下载完成")
                api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
            } else {
                Log.warn("ASR 模型下载失败：$detail")
                api.setNote("ASR 模型下载失败：$detail")
            }
        }
    }

    private fun ByteArray.toCString(): String {
        val end = indexOf(0.toByte()).let { if (it < 0) size else it }
        return copyOf(end).decodeToString()
    }

    companion object {
        const val SURFACE_KEY = "vrc-translate.main"
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_KEY = "vrc-translate.toggle"
        private const val WHEEL_ACTION = "toggle"
        private const val SURFACE_WIDTH = 1024
        private const val SURFACE_HEIGHT = 512

        // 默认位于屏幕中下方（与原先独立悬浮窗一致），可在 OVR Translate 控制面板实时调节
        private val SURFACE_RML = """
            <rml>
            <head>
                <title>OVR Translate</title>
                <!--STYLE-->
            </head>
            <body data-model="surface">
                <div class="shell">
                    <div class="header">
                        <div class="title">{{ title }}</div>
                        <div class="subtitle">{{ subtitle }}</div>
                    </div>
                    <div class="error" data-if="hasError">{{ error }}</div>
                    <div class="content" data-if="hasContent">
                        <div class="original">{{ original }}</div>
                        <div class="translated">{{ translated }}</div>
                        <div class="previous" data-if="hasPrevious">{{ previous }}</div>
                    </div>
                    <div class="empty" data-if="!hasContent">{{ status }}</div>
                    <div class="footer">{{ note }}</div>
                </div>
            </body>
            </rml>
        """.trimIndent()

        private val SURFACE_RCSS = """
            body {
                position: absolute;
                left: 0;
                top: 0;
                right: 0;
                bottom: 0;
                width: 100%;
                height: 100%;
                margin: 0;
                padding: 0;
                font-family: vrcpanel-ui;
                font-size: 18dp;
                color: #f3f5fb;
                background-color: transparent;
            }
            .shell {
                display: flex;
                flex-direction: column;
                position: relative;
                width: 100%;
                height: 100%;
                box-sizing: border-box;
                padding: 26dp 34dp 20dp 34dp;
                background-color: rgba(16, 18, 26, 230);
            }
            .header {
                display: flex;
                flex-direction: row;
                align-items: center;
                margin-bottom: 14dp;
            }
            .title {
                flex: 1;
                display: block;
                font-size: 30dp;
                font-weight: bold;
                color: #9db5ff;
            }
            .subtitle {
                display: inline-block;
                font-size: 18dp;
                color: #8a93a8;
            }
            .error {
                display: block;
                margin-top: 8dp;
                font-size: 20dp;
                color: #ff8a8a;
            }
            .content {
                display: block;
                margin-top: 18dp;
            }
            .original {
                display: block;
                font-size: 26dp;
                color: #b4bfd4;
            }
            .translated {
                display: block;
                margin-top: 12dp;
                font-size: 44dp;
                font-weight: bold;
                color: #ffffff;
            }
            .previous {
                display: block;
                margin-top: 16dp;
                font-size: 24dp;
                color: #8f9bb3;
            }
            .empty {
                display: block;
                margin-top: 120dp;
                text-align: center;
                font-size: 42dp;
                color: #97a2b8;
            }
            .footer {
                position: absolute;
                left: 34dp;
                bottom: 18dp;
                display: block;
                font-size: 16dp;
                color: #6f7a90;
            }
        """.trimIndent()

        val PAGE = UiPage(
            id = "main",
            title = "OVR Translate",
            order = 20,
            entry = "index.html",
        )
    }
}
