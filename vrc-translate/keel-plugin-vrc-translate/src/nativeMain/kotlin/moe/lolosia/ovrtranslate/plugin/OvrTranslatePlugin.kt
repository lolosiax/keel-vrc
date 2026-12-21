package moe.lolosia.ovrtranslate.plugin

import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import moe.lolosia.keel.api.*
import moe.lolosia.keel.api.annotation.KeelPluginMain
import moe.lolosia.keel.api.config.*
import moe.lolosia.keel.api.messaging.*
import moe.lolosia.ovrtranslate.model.TranslationSettings

/**
 * OVR Translate 的 keel 入口：
 * - 把 `.keel` 里的原生 DLL、wasm 面板和 whisper 运行器物化；
 * - 拉起 `ovrt_engine.dll`（采集 / ASR / 翻译 / 悬浮窗 / OSC）；
 * - 加载 `ovrt_webview.dll` 打开控制面板；
 * - 持久化配置，并在模型缺失时自动下载。
 */
@KeelPluginMain
class OvrTranslatePlugin : Plugin {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var context: PluginContext? = null
    private var engine: EngineApi? = null
    private var shell: WebViewShell? = null
    private var settings = TranslationSettings()
    private var nativeDir = ""
    private var whisperDir = ""
    private var segmentDir = ""
    private var modelPath = ""

    override fun onLoad(context: PluginContext) {
        this.context = context
        PluginBridge.attach(context.server.messenger)
    }

    override fun onEnable() {
        val context = this.context ?: return
        if (engine != null || shell != null) return

        val native = context.materialize("native")
        val web = context.materialize("web")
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

        val webShell = WebViewShell.load("$native\\ovrt_webview.dll")
            ?: run {
                engineApi.stop()
                engineApi.close()
                engine = null
                throw IllegalStateException("加载 ovrt_webview.dll 失败（$native）")
            }
        val settingsJson = json.encodeToString(TranslationSettings.serializer(), settings)
        val webCode = webShell.start(native, web, dataDir, true, settingsJson)
        if (webCode != 0) {
            val message = webShell.lastError()
            webShell.close()
            engineApi.stop()
            engineApi.close()
            engine = null
            throw IllegalStateException("WebView2 启动失败 code=$webCode message=$message")
        }
        shell = webShell
        Log.info("控制面板已启动")

        ensureModel(context, whisperDataDir, modelFile)
    }

    override fun onDisable() {
        val currentShell = shell
        shell = null
        currentShell?.let {
            it.stop()
            it.close()
        }
        val currentEngine = engine
        engine = null
        currentEngine?.let {
            it.stop()
            it.close()
        }
        Log.info("OVR Translate 已停止")
    }

    override fun onMessage(message: Message): ByteArray? {
        return when (message.channel) {
            PluginBridge.CHANNEL_SETTINGS -> {
                handleSettings(message.payload.decodeToString())
                ByteArray(0)
            }
            PluginBridge.CHANNEL_COMMAND -> {
                handleCommand(message.payload.decodeToString())
                ByteArray(0)
            }
            else -> null
        }
    }

    private fun handleSettings(text: String) {
        val context = this.context ?: return
        val parsed = runCatching {
            json.decodeFromString(TranslationSettings.serializer(), text)
        }.getOrElse {
            Log.warn("翻译设置解析失败：${it.message}")
            return
        }
        settings = parsed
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

    private fun handleCommand(text: String) {
        val action = runCatching {
            json.parseToJsonElement(text).jsonObject["action"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val api = engine ?: return
        when (action) {
            "stop" -> {
                api.stop()
                api.setNote("引擎已停止")
            }
            "start" -> {
                if (api.isRunning()) api.stop()
                val code = api.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
                if (code != 0) {
                    val error = api.lastError()
                    Log.warn("启动引擎失败 code=$code message=$error")
                    api.setNote("启动引擎失败：$error")
                } else {
                    api.setNote("")
                    Log.info("引擎已重新启动")
                }
            }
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
}
