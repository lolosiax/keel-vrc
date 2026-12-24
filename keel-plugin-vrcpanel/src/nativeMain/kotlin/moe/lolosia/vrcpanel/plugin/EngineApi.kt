package moe.lolosia.vrcpanel.plugin

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW
import vrcp.VRCP_DISPLAY_OPENVR
import vrcp.VRCP_DISPLAY_WINDOW
import vrcp.vrcp_config
import vrcp.vrcp_instance_row

@Volatile
private var actionSink: ((String, String) -> Unit)? = null

/** 原生窗口动作回调（窗口线程同步触发）；只做入队，不做阻塞操作。 */
private val nativeActionCallback: CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Unit>> =
    staticCFunction { _, action, arg ->
        actionSink?.invoke(action?.toKString().orEmpty(), arg?.toKString().orEmpty())
    }

/**
 * `vrcp_engine.dll` 的动态加载与 C ABI 封装（只经 `vrcp_engine.h` 接触原生层）。
 */
@OptIn(ExperimentalForeignApi::class)
internal class EngineApi private constructor(private val module: HMODULE) {

    data class Row(
        val key: String,
        val title: String,
        val meta: String,
        val friends: String,
        val primaryAction: String = "join",
        val primaryLabel: String = "加入",
        val secondaryAction: String = "request-invite",
        val secondaryLabel: String = "求邀",
        val secondaryArg: String = "",
    )

    private val startFn: CPointer<CFunction<(CPointer<vrcp_config>?) -> Int>>? =
        GetProcAddress(module, "vrcp_engine_start")?.reinterpret()
    private val stopFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "vrcp_engine_stop")?.reinterpret()
    private val isRunningFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "vrcp_engine_is_running")?.reinterpret()
    private val lastErrorFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>? =
        GetProcAddress(module, "vrcp_engine_last_error")?.reinterpret()
    private val setAccountFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_account")?.reinterpret()
    private val setStatusFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_status")?.reinterpret()
    private val setSummaryFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_summary")?.reinterpret()
    private val setNoticeFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_notice")?.reinterpret()
    private val setFooterFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_footer")?.reinterpret()
    private val setLoadingFn: CPointer<CFunction<(Int) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_loading")?.reinterpret()
    private val setInstancesFn: CPointer<CFunction<(CPointer<vrcp_instance_row>?, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_instances")?.reinterpret()
    private val setEmptyHintFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_empty_hint")?.reinterpret()
    private val setActionCallbackFn:
        CPointer<CFunction<(CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Unit>>?, COpaquePointer?) -> Int>>? =
        GetProcAddress(module, "vrcp_ui_set_action_callback")?.reinterpret()

    fun start(settings: VrcPanelSettings, dataDir: String, uiDir: String): Int =
        withConfig(settings, dataDir, uiDir) { config ->
            startFn?.invoke(config) ?: -1
        }

    fun stop(): Int = stopFn?.invoke() ?: -1

    fun isRunning(): Boolean = (isRunningFn?.invoke() ?: 0) != 0

    fun lastError(): String = lastErrorFn?.invoke()?.toKString().orEmpty()

    fun bindActions() {
        setActionCallbackFn?.invoke(nativeActionCallback, null)
    }

    fun setAccount(text: String) = memScoped { setAccountFn?.invoke(text.cstr.ptr) }
    fun setStatus(text: String) = memScoped { setStatusFn?.invoke(text.cstr.ptr) }
    fun setSummary(text: String) = memScoped { setSummaryFn?.invoke(text.cstr.ptr) }
    fun setNotice(text: String) = memScoped { setNoticeFn?.invoke(text.cstr.ptr) }
    fun setFooter(text: String) = memScoped { setFooterFn?.invoke(text.cstr.ptr) }
    fun setLoading(loading: Boolean) {
        setLoadingFn?.invoke(if (loading) 1 else 0)
    }

    fun setEmptyHint(title: String, description: String) = memScoped {
        setEmptyHintFn?.invoke(title.cstr.ptr, description.cstr.ptr)
    }

    fun setInstances(rows: List<Row>) = memScoped {
        if (rows.isEmpty()) {
            setInstancesFn?.invoke(null, 0)
            return@memScoped
        }
        val array = allocArray<vrcp_instance_row>(rows.size)
        rows.forEachIndexed { index, source ->
            val row = array[index]
            writeText(row.key, 192, source.key)
            writeText(row.title, 192, source.title)
            writeText(row.meta, 192, source.meta)
            writeText(row.friends, 256, source.friends)
            writeText(row.primary_action, 32, source.primaryAction)
            writeText(row.primary_label, 32, source.primaryLabel)
            writeText(row.secondary_action, 32, source.secondaryAction)
            writeText(row.secondary_label, 32, source.secondaryLabel)
            writeText(row.secondary_arg, 192, source.secondaryArg)
        }
        setInstancesFn?.invoke(array, rows.size)
    }

    fun close() {
        actionSink = null
        FreeLibrary(module)
    }

    private inline fun <T> withConfig(
        settings: VrcPanelSettings,
        dataDir: String,
        uiDir: String,
        block: (kotlinx.cinterop.CPointer<vrcp_config>) -> T,
    ): T = memScoped {
        val config = alloc<vrcp_config>()
        writeText(config.data_dir, 520, dataDir)
        writeText(config.openvr_dll, 520, "")
        writeText(config.ui_dir, 520, uiDir)
        writeText(config.font_path, 520, settings.fontPath)
        writeText(config.osc_host, 128, settings.oscHost)
        config.osc_port = settings.oscPort
        config.overlay_enabled = if (settings.overlayEnabled) 1 else 0
        config.display_mode = if (settings.displayMode.equals("openvr", ignoreCase = true)) {
            VRCP_DISPLAY_OPENVR
        } else {
            VRCP_DISPLAY_WINDOW
        }
        config.window_width = settings.windowWidth
        config.window_height = settings.windowHeight
        config.wheel_enabled = if (settings.wheelEnabled) 1 else 0
        config.overlay_offset_x = settings.overlayOffsetX
        config.overlay_offset_y = settings.overlayOffsetY
        config.overlay_distance = settings.overlayDistance
        config.overlay_scale = settings.overlayScale
        config.overlay_opacity = settings.overlayOpacity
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
            ) ?: return@memScoped null
            val api = EngineApi(module)
            if (api.startFn == null || api.stopFn == null || api.isRunningFn == null ||
                api.lastErrorFn == null || api.setInstancesFn == null || api.setActionCallbackFn == null
            ) {
                FreeLibrary(module)
                return@memScoped null
            }
            api
        }

        fun setActionSink(sink: ((String, String) -> Unit)?) {
            actionSink = sink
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
