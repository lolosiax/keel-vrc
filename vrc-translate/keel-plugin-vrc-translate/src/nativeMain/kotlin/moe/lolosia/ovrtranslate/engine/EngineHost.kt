package moe.lolosia.ovrtranslate.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.config.read
import moe.lolosia.keel.api.config.write
import moe.lolosia.ovrtranslate.model.EngineStatus
import moe.lolosia.ovrtranslate.model.HistoryItem
import moe.lolosia.ovrtranslate.model.TranslationSettings

/**
 * 翻译原生引擎（`ovrt_engine.dll`）生命周期与状态宿主：
 * 负责资源物化、加载启停、设置持久化与热更新、ASR 模型下载与轮询状态解析/日志。
 */
internal class EngineHost(private val ctx: PluginContext) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    var engine: EngineApi? = null
        private set

    var settings: TranslationSettings = TranslationSettings()
        private set

    private var nativeDir = ""
    private var whisperDir = ""
    private var segmentDir = ""
    private var modelPath = ""
    private var modelJob: Job? = null

    /** 以下字段只用于把原生引擎状态变化转成有节制的日志，避免每轮 150ms 重复打印。 */
    private var loggedEngineRunning: Boolean? = null
    private var loggedSystemError = ""
    private var loggedMicError = ""
    private var loggedLastError = ""
    private var lastLoggedHistory: List<HistoryItem> = emptyList()
    private var statusParseErrorNoted = false
    private var statusParsedOk = true

    /** 释放原生资源、加载配置并启动引擎；失败时抛出让插件启用失败。 */
    fun initialize() {
        val native = ctx.materialize("native")
        val whisper = ctx.materialize("whisper")
        nativeDir = native
        whisperDir = whisper

        val stored = runCatching { ctx.config.read<TranslationSettings>("translate") }
            .onFailure {
                if (it is NoSuchElementException) {
                    Log.info("尚未保存翻译设置，使用默认 AUTODL DeepSeek 配置")
                } else {
                    Log.error("读取翻译设置失败", cause = it)
                }
            }
            .getOrElse { TranslationSettings() }
        settings = stored

        val dataDir = ctx.dataDir
        segmentDir = "$dataDir\\segments"
        val whisperDataDir = "$dataDir\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        modelPath = "$whisperDataDir\\$modelFile"

        val engineApi = EngineApi.load("$native\\ovrt_engine.dll")
            ?: throw IllegalStateException("加载 ovrt_engine.dll 失败（$native）")
        engineApi.ensureDirectory(segmentDir)
        engineApi.ensureDirectory(whisperDataDir)
        engine = engineApi
        if (settings.engineEnabled) {
            val engineCode = engineApi.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
            if (engineCode != 0) {
                val message = engineApi.lastError()
                Log.error("翻译原生引擎启动失败 code=$engineCode message=$message")
                engine = null
                engineApi.close()
                throw IllegalStateException("原生引擎启动失败 code=$engineCode message=$message")
            }
            Log.info("原生引擎已启动：segment=$segmentDir model=$modelPath")
            ensureModel(whisperDataDir, modelFile)
        } else {
            Log.info("翻译引擎保持关闭（上次设置已关闭），等待手动启动")
        }
    }

    fun isRunning(): Boolean = engine?.isRunning() == true

    suspend fun startEngine(): String {
        val api = engine ?: return "原生引擎尚未就绪"
        if (api.isRunning()) api.stop()
        val code = api.start(settings, nativeDir, whisperDir, modelPath, segmentDir)
        if (code != 0) {
            val error = api.lastError()
            Log.error("启动翻译引擎失败 code=$code message=$error")
            api.setNote("启动引擎失败：$error")
            return "启动引擎失败：$error"
        }
        api.setNote("")
        persistEngineEnabled(true)
        val whisperDataDir = "${ctx.dataDir}\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        ensureModel(whisperDataDir, modelFile)
        Log.info("引擎已重新启动")
        return ""
    }

    fun stopEngine() {
        val api = engine ?: return
        api.stop()
        api.setNote("引擎已停止")
        persistEngineEnabled(false)
        Log.info("OVR Translate 引擎已停止")
    }

    /** 持久化引擎启停设置，使下次启动按上次状态自动开启或保持关闭。 */
    private fun persistEngineEnabled(enabled: Boolean) {
        if (settings.engineEnabled == enabled) return
        settings = settings.copy(engineEnabled = enabled)
        writeSettings()
    }

    private fun writeSettings() {
        runCatching {
            ctx.config.write(TranslationSettings.serializer(), settings, "translate")
            ctx.config.save()
        }.onFailure {
            Log.error("保存翻译设置失败", cause = it)
        }
    }

    fun shutdown() {
        engine?.setChatboxSink(null)
        modelJob?.cancel()
        modelJob = null
        val current = engine ?: return
        Log.info("正在停止原生引擎")
        runCatching { current.stop() }
            .onFailure { Log.error("停止原生引擎失败", cause = it) }
        Log.info("原生引擎已停止")
        engine = null
    }

    /** 仅更新内存中的设置（供 UI 输入防抖期间先刷新展示），不落盘也不热更新引擎。 */
    fun stageSettings(next: TranslationSettings) {
        settings = next
    }

    /** 持久化设置并热更新引擎配置；模型文件变化时重新触发下载。 */
    fun applySettings(next: TranslationSettings) {
        // 引擎启停由宿主维护，避免界面暂存设置时把最新启停状态回滚成旧值
        settings = next.copy(engineEnabled = settings.engineEnabled)
        writeSettings()

        val whisperDataDir = "${ctx.dataDir}\\whisper"
        val modelFile = settings.whisperModelFile.ifBlank { "ggml-base.bin" }
        val nextModelPath = "$whisperDataDir\\$modelFile"
        val modelChanged = nextModelPath != modelPath
        modelPath = nextModelPath
        val api = engine
        if (api != null) {
            api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
        }
        if (modelChanged) {
            ensureModel(whisperDataDir, modelFile)
        }
    }

    /**
     * 读取原生状态并输出引擎启停、音频/LLM 错误与新增 ASR/译文的节流日志；
     * 覆盖连接状态由调用方填入。
     */
    fun snapshot(): TranslationSnapshot {
        val api = engine ?: return TranslationSnapshot(note = "引擎尚未启动")
        val text = runCatching { api.statusJson() }.getOrNull().orEmpty()
        val status = try {
            val decoded = json.decodeFromString(EngineStatus.serializer(), text)
            statusParseErrorNoted = false
            statusParsedOk = true
            decoded
        } catch (e: Throwable) {
            statusParsedOk = false
            if (!statusParseErrorNoted) {
                statusParseErrorNoted = true
                Log.error("翻译引擎状态 JSON 解析失败（长度=${text.length}）：${text.take(160)}", cause = e)
            }
            EngineStatus()
        }
        val running = status.running
        val snapshot = TranslationSnapshot(
            running = running,
            overlayConnected = false,
            overlayError = "",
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
        if (statusParsedOk) logEngineStatusChanges(snapshot)
        return snapshot
    }

    private fun logEngineStatusChanges(snapshot: TranslationSnapshot) {
        if (loggedEngineRunning != snapshot.running) {
            val previous = loggedEngineRunning
            loggedEngineRunning = snapshot.running
            if (snapshot.running) {
                Log.info("翻译引擎运行中（采集：system=${snapshot.systemCapturing} mic=${snapshot.micCapturing}）")
            } else if (previous == true) {
                Log.warn("翻译引擎已停止运行")
            }
            if (!snapshot.running) {
                loggedSystemError = ""
                loggedMicError = ""
                loggedLastError = ""
                lastLoggedHistory = emptyList()
            }
        }
        if (snapshot.systemError != loggedSystemError) {
            val previous = loggedSystemError
            loggedSystemError = snapshot.systemError
            if (snapshot.systemError.isNotBlank()) {
                Log.error("系统音频采集失败：${snapshot.systemError}")
            } else if (snapshot.running && previous.isNotBlank()) {
                Log.info("系统音频采集已恢复")
            }
        }
        if (snapshot.micError != loggedMicError) {
            val previous = loggedMicError
            loggedMicError = snapshot.micError
            if (snapshot.micError.isNotBlank()) {
                Log.error("麦克风采集失败：${snapshot.micError}")
            } else if (snapshot.running && previous.isNotBlank()) {
                Log.info("麦克风采集已恢复")
            }
        }
        if (snapshot.lastError != loggedLastError) {
            val previous = loggedLastError
            loggedLastError = snapshot.lastError
            if (snapshot.lastError.isNotBlank()) {
                Log.error("翻译引擎错误：${snapshot.lastError}")
            } else if (snapshot.running && previous.isNotBlank()) {
                Log.info("翻译引擎错误已清除")
            }
        }
        logNewHistory(snapshot.history)
    }

    /** history 最新在前：以旧列表首条为锚点找出新增条目，按时间顺序逐条打印 ASR 与译文。 */
    private fun logNewHistory(history: List<HistoryItem>) {
        if (history.isEmpty()) {
            lastLoggedHistory = history
            return
        }
        val anchor = lastLoggedHistory.firstOrNull()
        val anchorIndex = if (anchor == null) -1 else history.indexOf(anchor)
        val newItems = if (anchorIndex >= 0) history.subList(0, anchorIndex) else history
        for (item in newItems.asReversed()) {
            val channelLabel = if (item.channel == "mic") "麦克风" else "系统音频"
            val language = item.language.ifBlank { "?" }
            if (item.status == "ok") {
                Log.info("实时翻译[$channelLabel/$language] ASR：${item.original} → 译文：${item.translated}")
            } else {
                val detail = item.status.ifBlank { "未知错误" }
                val original = if (item.original.isNotBlank()) "（ASR：${item.original}）" else ""
                Log.error("实时翻译失败[$channelLabel/$language]：$detail$original")
            }
        }
        lastLoggedHistory = history
    }

    private fun ensureModel(whisperDataDir: String, modelFile: String) {
        val api = engine ?: return
        if (api.pathExists(modelPath)) {
            Log.info("ASR 模型已就绪：$modelPath")
            api.setNote("")
            return
        }
        val url = settings.whisperModelUrl
        if (url.isBlank()) {
            Log.warn("未配置 ASR 模型下载地址，无法启用语音识别")
            api.setNote("未配置 ASR 模型下载地址，无法启用语音识别")
            return
        }
        api.setNote("ASR 模型缺失，开始下载：$modelFile")
        Log.info("开始下载 ASR 模型：$url -> $modelPath")
        modelJob?.cancel()
        modelJob = ctx.scope.launch(ctx.dispatchers.io) {
            val result = try {
                if (!api.ensureDirectory(whisperDataDir)) {
                    Log.warn("创建 ASR 模型目录失败：$whisperDataDir")
                }
                val out = ByteArray(512)
                val code = api.downloadFile(url, modelPath, settings.proxy, out)
                code to out.toCString()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("ASR 模型下载异常：$url", cause = e)
                -1 to (e.message ?: "下载异常")
            }
            val (code, detail) = result
            if (code == 0) {
                Log.info("ASR 模型下载完成：$modelPath")
                api.setNote("ASR 模型下载完成")
                api.updateConfig(settings, nativeDir, whisperDir, modelPath, segmentDir)
            } else {
                Log.error("ASR 模型下载失败：$detail")
                api.setNote("ASR 模型下载失败：$detail")
            }
        }
    }

    private fun ByteArray.toCString(): String {
        val end = indexOf(0.toByte()).let { if (it < 0) size else it }
        return copyOf(end).decodeToString()
    }
}
