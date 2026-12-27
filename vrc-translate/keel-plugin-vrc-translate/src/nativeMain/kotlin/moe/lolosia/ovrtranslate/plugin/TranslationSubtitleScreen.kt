package moe.lolosia.ovrtranslate.plugin

import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle

/**
 * 翻译字幕窗口的 keel-xr-ui 页面：内容是实时翻译状态快照，由同步协程写入，
 * DisplayList 重建时只读字段；不保留交互控件（字幕窗口不可操作）。
 */
class TranslationSubtitleScreen : UiScreen {

    var title: String = "OVR Translate"
        private set
    var subtitle: String = "实时同传 · 系统音频 → 中文"
        private set
    var status: String = ""
        private set
    var original: String = ""
        private set
    var translated: String = ""
        private set
    var previous: String = ""
        private set
    var error: String = ""
        private set
    var note: String = ""
        private set
    private var hasContent: Boolean = false
    private var hasPrevious: Boolean = false
    private var hasError: Boolean = false
    private var signature: String = ""

    /** 更新字幕字段；返回 true 表示内容有变化、需要重建并提交新的 DisplayList。 */
    fun update(
        status: String,
        original: String,
        translated: String,
        previous: String,
        error: String,
        note: String,
        hasContent: Boolean,
        hasPrevious: Boolean,
        hasError: Boolean,
    ): Boolean {
        val nextSignature = listOf(status, original, translated, previous, error, note).joinToString("\u0001") +
            "|$hasContent|$hasPrevious|$hasError"
        if (nextSignature == signature) return false
        signature = nextSignature
        this.status = status
        this.original = original
        this.translated = translated
        this.previous = previous
        this.error = error
        this.note = note
        this.hasContent = hasContent
        this.hasPrevious = hasPrevious
        this.hasError = hasError
        return true
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight).padding(MicaStyle.space24),
            spacing = MicaStyle.space12,
        ) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(title, fontSize = 28f, weight = MicaStyle.weightSemiBold, color = colors.accent)
                    text(subtitle, fontSize = MicaStyle.fontSizeBody, color = colors.textSecondary)
                }
                badge(
                    label = if (hasError) "错误" else "实时翻译",
                    tone = if (hasError) UiTone.Danger else UiTone.Accent,
                )
            }
            if (hasError) {
                box(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .background(colors.danger.withAlpha(0.12f), MicaStyle.radiusControl)
                        .padding(MicaStyle.space12),
                ) {
                    text(error, fontSize = MicaStyle.fontSizeBody, color = colors.danger)
                }
            }
            if (hasContent) {
                card(modifier = Modifier().fillMaxWidth().weight(1f)) {
                    if (original.isNotBlank()) {
                        text(original, fontSize = 18f, color = colors.textSecondary)
                    }
                    text(
                        text = translated.ifBlank { status },
                        fontSize = 32f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    if (hasPrevious && previous.isNotBlank()) {
                        divider()
                        text(previous, fontSize = 16f, color = colors.textSecondary)
                    }
                }
            } else {
                box(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .weight(1f)
                        .background(colors.surfaceAlt, MicaStyle.radiusCard)
                        .padding(MicaStyle.space24),
                ) {
                    column(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                        text(status, fontSize = 24f, weight = MicaStyle.weightMedium, color = colors.textSecondary)
                    }
                }
            }
            text(note, fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
        }
    }
}
