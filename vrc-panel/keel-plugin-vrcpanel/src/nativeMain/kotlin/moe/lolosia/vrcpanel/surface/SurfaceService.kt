package moe.lolosia.vrcpanel.surface

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keelxr.api.OverlayInputMode
import moe.lolosia.keelxr.api.OverlaySurfaceDescriptor
import moe.lolosia.keelxr.api.OverlaySurfaceEvent
import moe.lolosia.keelxr.api.OverlayTransform
import moe.lolosia.vrcpanel.api.VrcPanelOverlaySurface
import moe.lolosia.vrcpanel.api.VrcPanelOverlayViewModel
import moe.lolosia.vrcpanel.engine.EngineApi

/**
 * 通用 overlay surface 与 Toast 服务：把扩展插件提交的 ViewModel 翻译成原生引擎调用，
 * 并把 surface 交互事件按 key 前缀转发回所属插件。
 */
internal class SurfaceService(
    private val ctx: PluginContext,
    private val engineProvider: () -> EngineApi?,
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var toastJob: Job? = null
    private var toastReady = false
    private var toastRevision = 0L

    suspend fun overlayCreate(spec: VrcPanelOverlaySurface): String {
        val desc = spec.descriptor
        if (desc.key.isBlank()) return "surface key 不能为空"
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (!api.isRunning()) return "原生引擎未运行"
        val transform = desc.transform
        val code = api.createSurface(
            key = desc.key,
            title = desc.title.ifBlank { desc.key },
            width = desc.widthPx.coerceIn(64, 4096),
            height = desc.heightPx.coerceIn(64, 4096),
            rml = spec.rml,
            rcss = spec.rcss,
            visible = desc.visible,
            interactive = desc.interactive,
            clickThrough = desc.clickThrough,
            inputMode = desc.inputMode.cValue,
            offsetX = transform.offsetX,
            offsetY = transform.offsetY,
            distance = transform.distance,
            scale = transform.scale,
            opacity = transform.opacity,
        )
        return if (code == 0) "" else api.lastError().ifBlank { "创建 surface 失败（code=$code）" }
    }

    suspend fun overlaySetViewModel(viewModel: VrcPanelOverlayViewModel): String {
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (viewModel.key.isBlank()) return "surface key 不能为空"
        val rows = viewModel.rows.map {
            EngineApi.SurfaceRow(it.key, it.title, it.meta, it.value, it.state, it.action, it.arg)
        }
        val ok = api.setSurfaceViewModel(
            viewModel.key,
            EngineApi.SurfaceViewModel(viewModel.scalars, rows),
        )
        return if (ok) "" else api.lastError().ifBlank { "更新 surface ViewModel 失败" }
    }

    suspend fun overlayUpdateSurface(spec: VrcPanelOverlaySurface): String {
        val desc = spec.descriptor
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (desc.key.isBlank()) return "surface key 不能为空"
        if (spec.rml.isNotBlank()) api.setSurfaceDocument(desc.key, spec.rml, spec.rcss)
        api.resizeSurface(desc.key, desc.widthPx.coerceIn(64, 4096), desc.heightPx.coerceIn(64, 4096))
        api.setSurfaceTransform(
            desc.key,
            desc.transform.offsetX,
            desc.transform.offsetY,
            desc.transform.distance,
            desc.transform.scale,
            desc.transform.opacity,
        )
        api.setSurfaceVisible(desc.key, desc.visible)
        api.setSurfaceInput(desc.key, desc.inputMode.cValue, desc.interactive, desc.clickThrough)
        return ""
    }

    suspend fun overlayRemove(key: String): String {
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (key.isBlank()) return "surface key 不能为空"
        val code = api.destroySurface(key)
        return if (code == 0 || code == -7) "" else api.lastError().ifBlank { "销毁 surface 失败（code=$code）" }
    }

    suspend fun showToast(text: String, durationMs: Int = 1800): String {
        val message = clipUtf8(text.trim(), 80)
        if (message.isBlank()) return ""
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (!api.isRunning()) return "原生引擎未运行"
        if (!toastReady) {
            val created = overlayCreate(toastSpec(visible = false))
            if (created.isNotBlank()) return created
            toastReady = true
        }
        val setError = overlaySetViewModel(
            VrcPanelOverlayViewModel(
                key = TOAST_KEY,
                scalars = mapOf("title" to message),
                rows = emptyList(),
                revision = ++toastRevision,
            ),
        )
        if (setError.isNotBlank()) return setError
        val showError = overlayUpdateSurface(toastSpec(visible = true))
        if (showError.isNotBlank()) return showError
        toastJob?.cancel()
        toastJob = ctx.scope.launch(ctx.dispatchers.io) {
            delay(durationMs.coerceIn(500, 10000).toLong())
            val hideError = runCatching { overlayUpdateSurface(toastSpec(visible = false)) }
                .getOrElse { it.message.orEmpty() }
            if (hideError.isNotBlank()) Log.warn("隐藏 Toast 失败：$hideError")
        }
        return ""
    }

    suspend fun overlaySimulateTouch(key: String, x: Float, y: Float, state: Int): String {
        val api = engineProvider() ?: return "原生引擎尚未就绪"
        if (key.isBlank()) return "surface key 不能为空"
        api.simulateSurfaceTouch(key, x, y, state)
        return ""
    }

    /** 把原生 surface 交互事件转发给 key 前缀对应的插件（channel `vrc-panel/overlay-event`）。 */
    suspend fun dispatchEvent(
        key: String,
        type: String,
        action: String,
        arg: String,
        x: Float,
        y: Float,
        state: Int,
    ) {
        val owner = key.substringBefore('.', key)
        if (owner.isBlank() || owner == key) {
            Log.warn("surface 事件缺少插件命名空间前缀：$key")
            return
        }
        val payload = json.encodeToString(
            OverlaySurfaceEvent(
                type = type,
                key = key,
                action = action,
                arg = arg,
                x = x,
                y = y,
                state = state,
            ),
        ).encodeToByteArray()
        runCatching {
            ctx.server.messenger.post(
                Message(target = owner, channel = "vrc-panel/overlay-event", payload = payload),
            )
        }.onFailure { Log.error("转发 surface 事件到 $owner 失败", cause = it) }
    }

    /** 引擎重启后旧 surface 失效，下一轮 showToast 需重新创建。 */
    fun resetToast() {
        toastReady = false
    }

    fun stop() {
        toastJob?.cancel()
        toastJob = null
        toastReady = false
    }

    private fun toastSpec(visible: Boolean): VrcPanelOverlaySurface = VrcPanelOverlaySurface(
        descriptor = OverlaySurfaceDescriptor(
            key = TOAST_KEY,
            title = "VRC Panel Toast",
            widthPx = 1024,
            heightPx = 140,
            visible = visible,
            interactive = false,
            clickThrough = true,
            inputMode = OverlayInputMode.NONE,
            transform = OverlayTransform(
                offsetX = 0.0,
                offsetY = -0.58,
                distance = 1.2,
                scale = 0.72,
                opacity = 0.96,
            ),
        ),
        rml = TOAST_RML,
        rcss = TOAST_RCSS,
    )

    private fun clipUtf8(text: String, maxBytes: Int): String {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return text
        var end = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val pair = ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()
            val byteCount = when {
                pair -> 4
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                else -> 3
            }
            if (end + byteCount > maxBytes) break
            end += byteCount
            index += if (pair) 2 else 1
        }
        return text.substring(0, index)
    }

    companion object {
        private const val TOAST_KEY = "vrc-panel.toast"
        private val TOAST_RML = """
            <rml>
            <head>
                <title>VRC Panel Toast</title>
                <!--STYLE-->
            </head>
            <body data-model="surface">
                <div class="toast">
                    <div class="toast-text">{{ title }}</div>
                </div>
            </body>
            </rml>
        """.trimIndent()
        private val TOAST_RCSS = """
            body {
                margin: 0;
                padding: 0;
                width: 100%;
                height: 100%;
                font-family: vrcpanel-ui;
                background-color: transparent;
            }
            .toast {
                position: absolute;
                left: 28dp;
                right: 28dp;
                top: 14dp;
                bottom: 14dp;
                border-radius: 28dp;
                background-color: rgba(45, 27, 58, 224);
                display: flex;
                align-items: center;
                justify-content: center;
            }
            .toast-text {
                font-size: 26dp;
                color: #fff9fd;
                text-align: center;
            }
        """.trimIndent()
    }
}
