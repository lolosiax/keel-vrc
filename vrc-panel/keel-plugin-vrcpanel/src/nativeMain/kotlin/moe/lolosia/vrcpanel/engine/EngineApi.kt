package moe.lolosia.vrcpanel.engine

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import platform.windows.FreeLibrary
import platform.windows.GetFullPathNameW
import platform.windows.GetProcAddress
import platform.windows.HMODULE
import platform.windows.LoadLibraryExW
import vrcp.VRCP_SCALAR_STRING
import vrcp.VRCP_WHEEL_CHILD_MAX
import vrcp.VRCP_WHEEL_SLOT_COUNT
import vrcp.vrcp_config
import vrcp.vrcp_instance_row
import vrcp.vrcp_surface_desc
import vrcp.vrcp_wheel_child
import vrcp.vrcp_wheel_slot

@Volatile
private var actionSink: ((String, String) -> Unit)? = null
@Volatile
private var surfaceEventSink: ((String, String, String, String, Float, Float, Int) -> Unit)? = null

/** 原生渲染线程动作回调；只做入队，不做阻塞操作。 */
private val nativeActionCallback: CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Unit>> =
    staticCFunction { _, action, arg ->
        actionSink?.invoke(action?.toKString().orEmpty(), arg?.toKString().orEmpty())
    }

/** surface 交互事件回调（action / touch / pointer / input）；只做入队。 */
private val nativeSurfaceEventCallback:
    CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, Float, Float, Int) -> Unit>> =
    staticCFunction { _, key, type, action, arg, x, y, state ->
        surfaceEventSink?.invoke(
            key?.toKString().orEmpty(),
            type?.toKString().orEmpty(),
            action?.toKString().orEmpty(),
            arg?.toKString().orEmpty(),
            x,
            y,
            state,
        )
    }

/** `vrcp_engine.dll` 的动态加载与 C ABI 封装（只经 `vrcp_engine.h` 接触原生层）。 */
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

    data class SurfaceRow(
        val key: String = "",
        val title: String = "",
        val meta: String = "",
        val value: String = "",
        val state: String = "",
        val action: String = "",
        val arg: String = "",
    )

    data class SurfaceViewModel(
        val scalars: Map<String, String>,
        val rows: List<SurfaceRow>,
    )

    data class WheelSlot(
        val id: String = "",
        val label: String = "",
        val description: String = "",
        val icon: String = "",
        val action: String = "",
        val arg: String = "",
        val kind: Int = 0,
        val hasSubmenu: Boolean = false,
    )

    data class WheelChild(
        val parentSlot: Int = 0,
        val offset: Int = 0,
        val kind: Int = 0,
        val id: String = "",
        val label: String = "",
        val description: String = "",
        val icon: String = "",
        val action: String = "",
        val arg: String = "",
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

    private val setSurfaceEventCallbackFn:
        CPointer<CFunction<(CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?, Float, Float, Int) -> Unit>>?, COpaquePointer?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_set_event_callback")?.reinterpret()
    private val surfaceCreateFn: CPointer<CFunction<(CPointer<vrcp_surface_desc>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_create")?.reinterpret()
    private val surfaceDestroyFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_destroy")?.reinterpret()
    private val surfaceSetDocumentFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_set_document")?.reinterpret()
    private val surfaceViewModelBeginFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_view_model_begin")?.reinterpret()
    private val surfaceViewModelScalarFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?, Int, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_view_model_scalar")?.reinterpret()
    private val surfaceViewModelRowBeginFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_view_model_row_begin")?.reinterpret()
    private val surfaceViewModelRowFieldFn: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_view_model_row_field")?.reinterpret()
    private val surfaceViewModelEndFn: CPointer<CFunction<(CPointer<ByteVar>?) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_view_model_end")?.reinterpret()
    private val surfaceResizeFn: CPointer<CFunction<(CPointer<ByteVar>?, Int, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_resize")?.reinterpret()
    private val surfaceSetTransformFn: CPointer<CFunction<(CPointer<ByteVar>?, Double, Double, Double, Double, Double) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_set_transform")?.reinterpret()
    private val surfaceSetVisibleFn: CPointer<CFunction<(CPointer<ByteVar>?, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_set_visible")?.reinterpret()
    private val surfaceSetInputFn: CPointer<CFunction<(CPointer<ByteVar>?, Int, Int, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_set_input")?.reinterpret()
    private val surfaceSimulateTouchFn: CPointer<CFunction<(CPointer<ByteVar>?, Float, Float, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_surface_simulate_touch")?.reinterpret()
    private val wheelSetSlotsFn: CPointer<CFunction<(CPointer<vrcp_wheel_slot>?, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_wheel_set_slots")?.reinterpret()
    private val wheelSetChildrenFn: CPointer<CFunction<(CPointer<vrcp_wheel_child>?, Int) -> Int>>? =
        GetProcAddress(module, "vrcp_wheel_set_children")?.reinterpret()
    private val wheelSetBoundaryStrengthFn: CPointer<CFunction<(Double) -> Int>>? =
        GetProcAddress(module, "vrcp_wheel_set_boundary_strength")?.reinterpret()
    private val showDashboardFn: CPointer<CFunction<() -> Int>>? =
        GetProcAddress(module, "vrcp_engine_show_dashboard")?.reinterpret()

    fun start(settings: VrcPanelSettings, dataDir: String, uiDir: String, openvrDll: String): Int =
        withConfig(settings, dataDir, uiDir, openvrDll) { config ->
            startFn?.invoke(config) ?: -1
        }

    fun stop(): Int = stopFn?.invoke() ?: -1

    fun isRunning(): Boolean = (isRunningFn?.invoke() ?: 0) != 0

    fun lastError(): String = lastErrorFn?.invoke()?.toKString().orEmpty()

    fun bindActions() {
        setActionCallbackFn?.invoke(nativeActionCallback, null)
        setSurfaceEventCallbackFn?.invoke(nativeSurfaceEventCallback, null)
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

    fun createSurface(
        key: String,
        title: String,
        width: Int,
        height: Int,
        rml: String,
        rcss: String,
        visible: Boolean,
        interactive: Boolean,
        clickThrough: Boolean,
        inputMode: Int,
        offsetX: Double,
        offsetY: Double,
        distance: Double,
        scale: Double,
        opacity: Double,
    ): Int = memScoped {
        val desc = alloc<vrcp_surface_desc>()
        writeText(desc.key, 128, key)
        writeText(desc.title, 192, title)
        desc.width = width
        desc.height = height
        desc.visible = if (visible) 1 else 0
        desc.interactive = if (interactive) 1 else 0
        desc.click_through = if (clickThrough) 1 else 0
        desc.input_mode = inputMode
        desc.offset_x = offsetX
        desc.offset_y = offsetY
        desc.distance = distance
        desc.scale = scale
        desc.opacity = opacity
        val code = surfaceCreateFn?.invoke(desc.ptr) ?: -1
        if (code == 0) {
            setSurfaceDocument(key, rml, rcss)
        }
        code
    }

    fun destroySurface(key: String): Int = memScoped { surfaceDestroyFn?.invoke(key.cstr.ptr) ?: -1 }

    fun setSurfaceDocument(key: String, rml: String, rcss: String) = memScoped {
        surfaceSetDocumentFn?.invoke(key.cstr.ptr, rml.cstr.ptr, rcss.cstr.ptr)
    }

    fun setSurfaceViewModel(key: String, viewModel: SurfaceViewModel): Boolean = memScoped {
        val begin = surfaceViewModelBeginFn?.invoke(key.cstr.ptr) ?: return@memScoped false
        if (begin != 0) return@memScoped false
        for ((name, value) in viewModel.scalars) {
            surfaceViewModelScalarFn?.invoke(key.cstr.ptr, name.cstr.ptr, VRCP_SCALAR_STRING, value.cstr.ptr)
        }
        for (row in viewModel.rows) {
            surfaceViewModelRowBeginFn?.invoke(key.cstr.ptr, "rows".cstr.ptr)
            setRowField(key, "key", row.key)
            setRowField(key, "title", row.title)
            setRowField(key, "meta", row.meta)
            setRowField(key, "value", row.value)
            setRowField(key, "state", row.state)
            setRowField(key, "action", row.action)
            setRowField(key, "arg", row.arg)
        }
        val end = surfaceViewModelEndFn?.invoke(key.cstr.ptr) ?: -1
        end == 0
    }

    private fun setRowField(key: String, field: String, value: String) = memScoped {
        surfaceViewModelRowFieldFn?.invoke(key.cstr.ptr, field.cstr.ptr, value.cstr.ptr)
    }

    fun resizeSurface(key: String, width: Int, height: Int) = memScoped {
        surfaceResizeFn?.invoke(key.cstr.ptr, width, height)
    }

    fun setSurfaceTransform(key: String, offsetX: Double, offsetY: Double, distance: Double, scale: Double, opacity: Double) =
        memScoped {
            surfaceSetTransformFn?.invoke(key.cstr.ptr, offsetX, offsetY, distance, scale, opacity)
        }

    fun setSurfaceVisible(key: String, visible: Boolean) = memScoped {
        surfaceSetVisibleFn?.invoke(key.cstr.ptr, if (visible) 1 else 0)
    }

    fun setSurfaceInput(key: String, inputMode: Int, interactive: Boolean, clickThrough: Boolean) = memScoped {
        surfaceSetInputFn?.invoke(key.cstr.ptr, inputMode, if (interactive) 1 else 0, if (clickThrough) 1 else 0)
    }

    fun simulateSurfaceTouch(key: String, x: Float, y: Float, state: Int) = memScoped {
        surfaceSimulateTouchFn?.invoke(key.cstr.ptr, x, y, state)
    }

    fun setWheelSlots(slots: List<WheelSlot>) = memScoped {
        val limited = slots.take(VRCP_WHEEL_SLOT_COUNT)
        if (limited.isEmpty()) {
            wheelSetSlotsFn?.invoke(null, 0)
            return@memScoped
        }
        val array = allocArray<vrcp_wheel_slot>(limited.size)
        limited.forEachIndexed { index, item ->
            val row = array[index]
            writeText(row.id, 64, item.id)
            writeText(row.label, 64, item.label)
            writeText(row.description, 128, item.description)
            writeText(row.icon, 260, item.icon)
            writeText(row.action, 64, item.action)
            writeText(row.arg, 128, item.arg)
            row.kind = item.kind
            row.has_submenu = if (item.hasSubmenu) 1 else 0
        }
        wheelSetSlotsFn?.invoke(array, limited.size)
    }

    fun setWheelChildren(children: List<WheelChild>) = memScoped {
        val limited = children.take(VRCP_WHEEL_CHILD_MAX)
        if (limited.isEmpty()) {
            wheelSetChildrenFn?.invoke(null, 0)
            return@memScoped
        }
        val array = allocArray<vrcp_wheel_child>(limited.size)
        limited.forEachIndexed { index, item ->
            val row = array[index]
            row.parent_slot = item.parentSlot
            row.offset = item.offset
            row.kind = item.kind
            writeText(row.id, 64, item.id)
            writeText(row.label, 64, item.label)
            writeText(row.description, 128, item.description)
            writeText(row.icon, 260, item.icon)
            writeText(row.action, 64, item.action)
            writeText(row.arg, 128, item.arg)
        }
        wheelSetChildrenFn?.invoke(array, limited.size)
    }

    fun showDashboard(): Int = showDashboardFn?.invoke() ?: -1

    fun setWheelBoundaryStrength(strength: Double): Int = wheelSetBoundaryStrengthFn?.invoke(strength) ?: -1

    fun close() {
        actionSink = null
        surfaceEventSink = null
        FreeLibrary(module)
    }

    private inline fun <T> withConfig(
        settings: VrcPanelSettings,
        dataDir: String,
        uiDir: String,
        openvrDll: String,
        block: (kotlinx.cinterop.CPointer<vrcp_config>) -> T,
    ): T = memScoped {
        val config = alloc<vrcp_config>()
        writeText(config.data_dir, 520, dataDir)
        writeText(config.openvr_dll, 520, openvrDll)
        writeText(config.ui_dir, 520, uiDir)
        writeText(config.font_path, 520, settings.fontPath)
        config.overlay_enabled = if (settings.overlayEnabled) 1 else 0
        config.wheel_enabled = if (settings.wheelEnabled) 1 else 0
        config.webview_dashboard = if (settings.dashboardView.equals("native", ignoreCase = true)) 0 else 1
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
            )
            if (module == null) {
                Log.error("加载 vrcp_engine.dll 失败：$path（GetLastError=${platform.windows.GetLastError()}）")
                return@memScoped null
            }
            val api = EngineApi(module)
            if (api.startFn == null || api.stopFn == null || api.isRunningFn == null ||
                api.lastErrorFn == null || api.setInstancesFn == null || api.setActionCallbackFn == null ||
                api.setSurfaceEventCallbackFn == null || api.surfaceCreateFn == null || api.surfaceDestroyFn == null ||
                api.surfaceViewModelBeginFn == null || api.surfaceViewModelScalarFn == null ||
                api.surfaceViewModelRowBeginFn == null || api.surfaceViewModelRowFieldFn == null ||
                api.surfaceViewModelEndFn == null || api.wheelSetSlotsFn == null || api.wheelSetChildrenFn == null ||
                api.wheelSetBoundaryStrengthFn == null || api.showDashboardFn == null
            ) {
                Log.error("vrcp_engine.dll 缺少必要导出函数：$path")
                FreeLibrary(module)
                return@memScoped null
            }
            api
        }

        fun setActionSink(sink: ((String, String) -> Unit)?) {
            actionSink = sink
        }

        fun setSurfaceEventSink(sink: ((String, String, String, String, Float, Float, Int) -> Unit)?) {
            surfaceEventSink = sink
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
