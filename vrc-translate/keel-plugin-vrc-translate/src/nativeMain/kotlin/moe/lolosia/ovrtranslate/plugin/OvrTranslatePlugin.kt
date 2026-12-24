package moe.lolosia.ovrtranslate.plugin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

/**
 * OVR Translate 的 keel 入口：
 * - 向通用 WebView 壳登记配置页面（资源在 `ui/`）并提供 `TranslationUiApi` 分发器；
 * - 把 `.keel` 里的原生 DLL 与 whisper 运行器物化，拉起 `ovrt_engine.dll`；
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

    private val service = object : TranslationUiApi {

        override suspend fun state(): TranslationSnapshot {
            val api = engine ?: return TranslationSnapshot(note = "引擎尚未启动")
            val text = runCatching { api.statusJson() }.getOrNull().orEmpty()
            val status = runCatching {
                json.decodeFromString(EngineStatus.serializer(), text)
            }.getOrElse { EngineStatus() }
            return TranslationSnapshot(
                running = status.running,
                overlayConnected = status.overlayConnected,
                overlayError = status.overlayError,
                systemCapturing = status.systemCapturing,
                micCapturing = status.micCapturing,
                systemError = status.systemError,
                micError = status.micError,
                segments = status.segments,
                translations = status.translations,
                oscSent = status.oscSent,
                note = status.note,
                lastError = status.lastError,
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
            return ""
        }

        override suspend fun stop() {
            val api = engine ?: return
            api.stop()
            api.setNote("引擎已停止")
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

        ensureModel(context, whisperDataDir, modelFile)
    }

    override fun onDisable() {
        val ctx = context
        ctx?.ui?.unprovide("translation")
        ctx?.ui?.unregister(PAGE.id)
        val currentEngine = engine
        engine = null
        val dispatcher = ctx?.dispatchers?.io
        if (currentEngine != null && dispatcher != null) {
            // 停止引擎可能阻塞在 OpenVR 初始化，放到 IO 线程避免拖住 Worker 关闭；
            // 不卸载 ovrt_engine.dll：ASR 模型下载可能仍在原生调用中，卸载会让返回代码踩空。
            CoroutineScope(dispatcher).launch {
                runCatching { currentEngine.stop() }
                    .onFailure { Log.warn("停止原生引擎失败：${it.message}") }
            }
        }
        Log.info("OVR Translate 已停止")
    }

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
        context.scope.launch(context.dispatchers.io) {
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
        val PAGE = UiPage(
            id = "main",
            title = "OVR Translate",
            order = 20,
            entry = "index.html",
        )
    }
}
