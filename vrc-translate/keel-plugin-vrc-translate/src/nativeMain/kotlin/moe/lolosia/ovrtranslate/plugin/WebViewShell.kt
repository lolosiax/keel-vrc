package moe.lolosia.ovrtranslate.plugin

import kotlinx.cinterop.*
import ovrtranslate.ovrt_webview_config
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW

/** `ovrt_webview.dll` 的动态加载器；回调经 [PluginBridge] 投回插件 Worker 线程。 */
@OptIn(ExperimentalForeignApi::class)
internal class WebViewShell private constructor(
    private val module: HMODULE,
    private val startFn: CPointer<CFunction<(CPointer<ovrt_webview_config>?) -> Int>>,
    private val stopFn: CPointer<CFunction<() -> Int>>,
    private val lastErrorFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>,
) {

    fun start(
        nativeDir: String,
        webDir: String,
        dataDir: String,
        devtools: Boolean,
        settingsJson: String,
    ): Int = memScoped {
        val config = alloc<ovrt_webview_config>()
        config.native_dir = nativeDir.cstr.ptr
        config.web_dir = webDir.cstr.ptr
        config.data_dir = dataDir.cstr.ptr
        config.width = 1160
        config.height = 780
        config.min_width = 960
        config.min_height = 640
        config.enable_devtools = if (devtools) 1 else 0
        config.reserved = 0
        config.open_console = staticCFunction(::notifyOpenConsole)
        config.open_console_user = null
        config.settings_json = settingsJson.cstr.ptr
        config.save_settings = staticCFunction(::notifySaveSettings)
        config.save_settings_user = null
        config.send_command = staticCFunction(::notifySendCommand)
        config.send_command_user = null
        startFn(config.ptr)
    }

    fun stop(): Int = stopFn()

    fun lastError(): String = lastErrorFn()?.toKString().orEmpty()

    fun close() {
        FreeLibrary(module)
    }

    companion object {
        private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100u
        private const val LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000u

        fun load(dllPath: String): WebViewShell? = memScoped {
            val path = absolutePath(dllPath)
            val module = LoadLibraryExW(
                path,
                null,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
            ) ?: return@memScoped null
            val start = GetProcAddress(module, "ovrt_webview_start")
                ?.reinterpret<CFunction<(CPointer<ovrt_webview_config>?) -> Int>>()
            val stop = GetProcAddress(module, "ovrt_webview_stop")
                ?.reinterpret<CFunction<() -> Int>>()
            val lastError = GetProcAddress(module, "ovrt_webview_last_error")
                ?.reinterpret<CFunction<() -> CPointer<ByteVar>?>>()
            if (start == null || stop == null || lastError == null) {
                FreeLibrary(module)
                return@memScoped null
            }
            WebViewShell(module, start, stop, lastError)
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

private fun notifyOpenConsole(@Suppress("UNUSED_PARAMETER") user: COpaquePointer?) {
    PluginBridge.openConsole()
}

private fun notifySaveSettings(
    json: CPointer<ByteVar>?,
    @Suppress("UNUSED_PARAMETER") user: COpaquePointer?,
) {
    PluginBridge.saveSettings(json?.toKString().orEmpty())
}

private fun notifySendCommand(
    json: CPointer<ByteVar>?,
    @Suppress("UNUSED_PARAMETER") user: COpaquePointer?,
) {
    PluginBridge.sendCommand(json?.toKString().orEmpty())
}
