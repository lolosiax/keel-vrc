package moe.lolosia.ovrtranslate.surface

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import moe.lolosia.keel.api.Log
import moe.lolosia.keelxr.api.OverlayInputMode
import moe.lolosia.keelxr.api.OverlaySurfaceDescriptor
import moe.lolosia.keelxr.api.OverlayTransform
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.TranslationSettings
import moe.lolosia.vrcpanel.api.VrcPanelOverlaySurface
import moe.lolosia.vrcpanel.api.VrcPanelOverlayViewModel
import moe.lolosia.vrcpanel.VrcPanelPlugin

/**
 * 回退路径：keel-xr-ui 缺席时经 vrc-panel 的通用 overlay surface 渲染翻译字幕。
 * 同时提供字幕/遗留两套界面共用的 ViewModel 标量映射。
 */
internal class TranslateOverlay {

    @Volatile
    private var surfaceReady = false
    @Volatile
    private var surfaceError = ""
    private var surfaceRevision = 0L
    private var lastOverlayVisible: Boolean? = null
    private var lastOverlayTransform: OverlayTransform? = null
    private var loggedSurfaceError = ""

    val overlayConnected: Boolean
        get() = surfaceReady

    val error: String
        get() = surfaceError

    fun scalars(snapshot: TranslationSnapshot): Map<String, String> {
        val running = snapshot.running
        val systemItems = snapshot.history.filter { it.channel == "system" }
        val newest = systemItems.getOrNull(0)
        val previous = systemItems.getOrNull(1)
        return buildMap {
            put("title", "OVR Translate")
            put("subtitle", "实时同传 · 系统音频 → 中文")
            put(
                "status",
                when {
                    !running -> "引擎已停止"
                    snapshot.systemCapturing -> "正在聆听系统音频…"
                    snapshot.micCapturing -> "麦克风采集中…"
                    else -> "等待系统音频…"
                },
            )
            put("original", if (running) newest?.original.orEmpty() else "")
            put("translated", if (running) newest?.translated.orEmpty() else "")
            put("previous", if (running) previous?.translated.orEmpty() else "")
            put("error", if (running) snapshot.lastError.ifBlank { snapshot.systemError } else "")
            put(
                "note",
                if (running) "分段 ${snapshot.segments} · 译文 ${snapshot.translations} · OSC ${snapshot.oscSent}" else "引擎已停止",
            )
        }
    }

    suspend fun sync(target: VrcPanelPlugin, snapshot: TranslationSnapshot, settings: TranslationSettings) {
        val running = snapshot.running
        // 引擎停止时自动隐藏悬浮窗，避免停在旧画面/旧错误上
        val spec = overlaySpec(settings, visible = settings.overlayEnabled && running)
        if (!surfaceReady) {
            val error = try {
                target.overlayCreate(spec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("创建翻译悬浮窗异常", cause = e)
                e.message ?: "创建翻译悬浮窗失败"
            }
            if (error.isNotBlank()) {
                setSurfaceError("创建翻译悬浮窗失败", error)
                return
            }
            surfaceReady = true
            setSurfaceError("创建翻译悬浮窗失败", "")
            lastOverlayVisible = spec.descriptor.visible
            lastOverlayTransform = spec.descriptor.transform
            Log.info("翻译悬浮窗 surface 已注册：$SURFACE_KEY")
        }
        if (lastOverlayVisible != spec.descriptor.visible || lastOverlayTransform != spec.descriptor.transform) {
            val error = try {
                target.overlayUpdateSurface(spec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.error("更新翻译悬浮窗异常", cause = e)
                e.message ?: "更新翻译悬浮窗失败"
            }
            if (error.isBlank()) {
                lastOverlayVisible = spec.descriptor.visible
                lastOverlayTransform = spec.descriptor.transform
            } else {
                setSurfaceError("更新翻译悬浮窗失败", error)
            }
        }
        surfaceRevision += 1
        val error = try {
            target.overlaySetViewModel(
                VrcPanelOverlayViewModel(
                    key = SURFACE_KEY,
                    scalars = scalars(snapshot),
                    rows = emptyList(),
                    revision = surfaceRevision,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.error("推送翻译悬浮窗 ViewModel 异常", cause = e)
            e.message ?: "推送翻译悬浮窗 ViewModel 失败"
        }
        if (error.isNotBlank()) {
            // 引擎重启后 surface 会丢失，清掉标记让下一轮重新注册
            surfaceReady = false
            setSurfaceError("推送翻译悬浮窗 ViewModel 失败", error)
        }
    }

    fun reset() {
        surfaceReady = false
        surfaceError = ""
        lastOverlayVisible = null
        lastOverlayTransform = null
        loggedSurfaceError = ""
    }

    /** surface 错误只在其内容变化时打 error，恢复时打 info。 */
    private fun setSurfaceError(context: String, error: String) {
        surfaceError = error
        if (error.isBlank()) {
            if (loggedSurfaceError.isNotBlank()) {
                loggedSurfaceError = ""
                Log.info("翻译悬浮窗已恢复")
            }
            return
        }
        // 启用早期 vrc-panel 引擎可能尚未启动，这类瞬态错误只记录不报警，等下一轮重试
        if (error.contains("尚未就绪") || error.contains("未运行")) {
            loggedSurfaceError = ""
            return
        }
        if (error != loggedSurfaceError) {
            loggedSurfaceError = error
            Log.error("$context：$error")
        }
    }

    private fun overlaySpec(settings: TranslationSettings, visible: Boolean): VrcPanelOverlaySurface = VrcPanelOverlaySurface(
        descriptor = OverlaySurfaceDescriptor(
            key = SURFACE_KEY,
            title = "OVR Translate",
            widthPx = SURFACE_WIDTH,
            heightPx = SURFACE_HEIGHT,
            visible = visible,
            interactive = false,
            clickThrough = true,
            inputMode = OverlayInputMode.NONE,
            transform = OverlayTransform(
                offsetX = settings.overlayOffsetX,
                offsetY = settings.overlayOffsetY,
                distance = settings.overlayDistance,
                scale = settings.overlayScale,
                opacity = settings.overlayOpacity,
            ),
        ),
        rml = SURFACE_RML,
        rcss = SURFACE_RCSS,
    )

    companion object {
        const val SURFACE_KEY = "vrc-translate.main"
        private const val SURFACE_WIDTH = 1024
        private const val SURFACE_HEIGHT = 512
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
    }
}
