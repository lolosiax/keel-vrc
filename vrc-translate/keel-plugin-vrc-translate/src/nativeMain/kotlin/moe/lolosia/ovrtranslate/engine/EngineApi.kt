package moe.lolosia.ovrtranslate.engine

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import moe.lolosia.keel.api.Log
import moe.lolosia.ovrtranslate.model.TranslationSettings
import ovrtranslate.*
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW

private typealias ChatboxCallback = CFunction<(COpaquePointer?, CPointer<ByteVar>?) -> Int>

@Volatile
private var chatboxSink: ((String) -> Unit)? = null

/** 原生管线线程同步回调：只把文本交给 Kotlin 侧队列，不在回调里做阻塞或跨线程 RPC。 */
private val nativeChatboxCallback: CPointer<ChatboxCallback> =
    staticCFunction { _, text ->
        val sink = chatboxSink
        if (sink == null) {
            1
        } else {
            sink(text?.toKString().orEmpty())
            0
        }
    }

/** `ovrt_engine.dll` 的动态加载与配置封装；Kotlin 侧只经 C ABI 接触原生引擎。 */
@OptIn(ExperimentalForeignApi::class)
internal class EngineApi private constructor(private val module: HMODULE) {

    private val startFn: CPointer<CFunction<(CPointer<ovrt_config>?) -> Int>>? =
        GetProcAddress(module, "ovrt_engine_start")?.reinterpret()
    private val stopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "ovrt_engine_stop")?.reinterpret()
    private val isRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "ovrt_engine_is_running")?.reinterpret()
    private val updateFn: CPointer<CFunction<(CPointer<ovrt_config>?) -> Unit>>? =
        GetProcAddress(module, "ovrt_engine_update_config")?.reinterpret()
    private val statusFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>? =
        GetProcAddress(module, "ovrt_engine_status_json")?.reinterpret()
    private val lastErrorFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>? =
        GetProcAddress(module, "ovrt_engine_last_error")?.reinterpret()
    private val setNoteFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Unit>>? =
        GetProcAddress(module, "ovrt_engine_set_note")?.reinterpret()
    private val downloadFn:
        CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "ovrt_download_file")?.reinterpret()
    private val pathExistsFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "ovrt_path_exists")?.reinterpret()
    private val ensureDirFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "ovrt_ensure_directory")?.reinterpret()
    private val setChatboxCallbackFn:
        CPointer<CFunction<(CPointer<ChatboxCallback>?, COpaquePointer?) -> Int>>? =
        GetProcAddress(module, "ovrt_engine_set_chatbox_callback")?.reinterpret()

    fun start(settings: TranslationSettings,
              nativeDir: String,
              whisperDir: String,
              modelPath: String,
              segmentDir: String): Int =
        withConfig(settings, nativeDir, whisperDir, modelPath, segmentDir) { config ->
            startFn?.invoke(config) ?: -1
        }

    fun updateConfig(settings: TranslationSettings,
                     nativeDir: String,
                     whisperDir: String,
                     modelPath: String,
                     segmentDir: String) {
        withConfig(settings, nativeDir, whisperDir, modelPath, segmentDir) { config ->
            updateFn?.invoke(config)
        }
    }

    fun stop(): Int = stopFn?.invoke() ?: -1

    fun isRunning(): Boolean = (isRunningFn?.invoke() ?: 0) != 0

    fun statusJson(): String = statusFn?.invoke()?.toKString().orEmpty()

    fun lastError(): String = lastErrorFn?.invoke()?.toKString().orEmpty()

    fun setNote(text: String) = memScoped {
        setNoteFn?.invoke(text.cstr.ptr)
    }

    fun downloadFile(url: String, destPath: String, proxy: String, out: ByteArray): Int = memScoped {
        val urlPtr = url.cstr.ptr
        val destPtr = destPath.cstr.ptr
        val proxyPtr = proxy.cstr.ptr
        out.usePinned { pinned ->
            downloadFn?.invoke(urlPtr, destPtr, proxyPtr, pinned.addressOf(0), out.size) ?: -1
        }
    }

    fun pathExists(path: String): Boolean = memScoped {
        (pathExistsFn?.invoke(path.cstr.ptr) ?: 0) != 0
    }

    fun ensureDirectory(path: String): Boolean = memScoped {
        (ensureDirFn?.invoke(path.cstr.ptr) ?: 0) != 0
    }

    /** 注册聊天框发送通道；传 null 清除回调（原生层不再发送聊天框消息）。 */
    fun setChatboxSink(sink: ((String) -> Unit)?) {
        chatboxSink = sink
        setChatboxCallbackFn?.invoke(if (sink != null) nativeChatboxCallback else null, null)
    }

    fun close() {
        chatboxSink = null
        FreeLibrary(module)
    }

    private inline fun <T> withConfig(
        settings: TranslationSettings,
        nativeDir: String,
        whisperDir: String,
        modelPath: String,
        segmentDir: String,
        block: (CPointer<ovrt_config>) -> T,
    ): T = memScoped {
        val config = alloc<ovrt_config>()
        writeText(config.segment_dir, 520, segmentDir)
        writeText(config.whisper_dir, 520, whisperDir)
        writeText(config.whisper_model, 520, modelPath)
        writeText(config.llm_base_url, 256, settings.llm.baseUrl)
        writeText(config.llm_path, 128, settings.llm.completionsPath)
        writeText(config.llm_api_key, 256, settings.llm.apiKey)
        writeText(config.llm_model, 128, settings.llm.model)
        writeText(config.proxy, 256, settings.proxy)
        writeText(config.system_language, 16, settings.systemLanguage)
        writeText(config.mic_language, 16, settings.micLanguage)
        writeText(config.mic_target_language, 16, settings.micTargetLanguage)
        config.system_enabled = if (settings.systemEnabled) 1 else 0
        config.mic_enabled = if (settings.micEnabled) 1 else 0
        config.osc_enabled = if (settings.oscEnabled) 1 else 0
        config.llm_timeout_ms = settings.llm.timeoutSeconds.coerceAtLeast(5) * 1000
        config.reserved = 0
        config.llm_temperature = settings.llm.temperature
        block(config.ptr)
    }

    private fun writeText(target: CPointer<ByteVar>, capacity: Int, text: String) {
        val bytes = text.encodeToByteArray()
        val length = minOf(bytes.size, capacity - 1)
        for (i in 0 until length) target[i] = bytes[i]
        target[length] = 0
    }

    companion object {
        private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100u
        private const val LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000u

        fun load(dllPath: String): EngineApi? = memScoped {
            val path = absolutePath(dllPath)
            val module = LoadLibraryExW(
                path,
                null,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
            )
            if (module == null) {
                Log.error("加载 ovrt_engine.dll 失败：$path（GetLastError=${platform.windows.GetLastError()}）")
                return@memScoped null
            }
            val api = EngineApi(module)
            if (api.startFn == null || api.stopFn == null || api.statusFn == null ||
                api.lastErrorFn == null || api.updateFn == null || api.downloadFn == null ||
                api.setChatboxCallbackFn == null
            ) {
                Log.error("ovrt_engine.dll 缺少必要导出函数：$path")
                FreeLibrary(module)
                return@memScoped null
            }
            api
        }

        private fun absolutePath(path: String): String {
            val required = GetFullPathNameW(path, 0u, null, null)
            if (required == 0u) return path
            return memScoped {
                val buffer = allocArray<UShortVar>(required.toInt() + 1)
                val written = GetFullPathNameW(path, required + 1u, buffer, null)
                if (written == 0u) path else buffer.toKString()
            }
        }
    }
}
