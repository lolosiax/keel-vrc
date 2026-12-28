package moe.lolosia.ovrtranslate.xr

import kotlin.math.roundToInt
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.KeyboardType
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.TextOverflow
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.keelxr.ui.theme.VrcColorSchemePresets
import moe.lolosia.keelxr.ui.theme.VrcTheme
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.HistoryItem
import moe.lolosia.ovrtranslate.model.TranslationSettings

/**
 * 翻译桌面主页面（keel-xr-ui）：沿用原 Compose 面板的信息结构（页头、四状态卡、
 * 设置与实时历史两栏），悬浮窗几何交给 keel-xr-ui 窗口宿主，不再保留偏移/缩放参数。
 *
 * 线程约定：仅由 OvrTranslatePlugin 的 UI 同步协程单线程访问；字段变化后经 [onInvalidate]
 * 请求重建，由同步协程统一提交 KXDL 帧。
 */
class TranslationDesktopScreen(
    private val onSettingsChange: (TranslationSettings) -> Unit,
    private val onAction: (String) -> Unit,
    private val onInvalidate: () -> Unit,
) : UiScreen {

    var snapshot: TranslationSnapshot = TranslationSnapshot()
    var settings: TranslationSettings = TranslationSettings()
    var message: String? = null
    var busy: Boolean = false

    /** 引擎快照变化时更新；返回 true 表示页面内容需要重建。 */
    fun updateSnapshot(next: TranslationSnapshot): Boolean {
        if (next == snapshot) return false
        snapshot = next
        return true
    }

    /** 插件侧配置变化（如轮盘切换语种）时同步到页面；返回 true 表示页面内容变化。 */
    fun updateSettings(next: TranslationSettings): Boolean {
        if (next == settings) return false
        settings = next
        return true
    }

    private fun change(next: TranslationSettings) {
        settings = next
        message = null
        onSettingsChange(next)
        onInvalidate()
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight).padding(MicaStyle.space20),
            spacing = MicaStyle.space12,
        ) {
            header(runtime, colors)
            statusBar(runtime, colors)
            notice(colors)
            row(modifier = Modifier().fillMaxWidth().weight(1f), spacing = MicaStyle.space16) {
                column(modifier = Modifier().weight(1.05f).fillMaxHeight()) {
                    scroll(modifier = Modifier().fillMaxWidth().fillMaxHeight(), key = "translate.settings") {
                        column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space12) {
                            captureSection(runtime, colors)
                            panelSection(runtime, colors)
                            llmSection(runtime, colors)
                            runtimeSection(runtime, colors)
                        }
                    }
                }
                column(modifier = Modifier().weight(1.15f).fillMaxHeight()) {
                    historyPanel(runtime, colors)
                }
            }
        }
    }

    private fun UiScope.header(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                text(
                    "OVR Translate",
                    fontSize = 24f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                text(
                    "OpenVR 悬浮窗实时翻译 · 系统音频 → 中文 · 麦克风 → VRChat",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
            badge(
                label = if (snapshot.running) "运行中" else "已停止",
                tone = if (snapshot.running) UiTone.Success else UiTone.Neutral,
            )
            button(
                id = "translate.console",
                label = "打开终端",
                kind = ButtonKind.Secondary,
                onClick = { onAction("console") },
            )
            button(
                id = "translate.toggle",
                label = if (snapshot.running) "停止引擎" else "启动引擎",
                kind = if (snapshot.running) ButtonKind.Secondary else ButtonKind.Primary,
                enabled = !busy,
                onClick = { onAction(if (snapshot.running) "stop" else "start") },
            )
        }
    }

    private fun UiScope.statusBar(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = 10f) {
            statusCard(
                runtime, colors,
                title = "悬浮窗",
                value = when {
                    snapshot.overlayConnected -> "已注册"
                    snapshot.overlayError.isNotBlank() -> "未连接"
                    else -> "等待中"
                },
                detail = snapshot.overlayError.ifBlank { "keel-xr-ui 外部窗口" },
                tone = when {
                    snapshot.overlayError.isNotBlank() -> UiTone.Danger
                    snapshot.overlayConnected -> UiTone.Success
                    else -> UiTone.Neutral
                },
                modifier = Modifier().weight(1f),
            )
            statusCard(
                runtime, colors,
                title = "系统音频",
                value = if (snapshot.systemCapturing) "采集中" else "未采集",
                detail = snapshot.systemError.ifBlank { "WASAPI 回环" },
                tone = when {
                    snapshot.systemError.isNotBlank() -> UiTone.Danger
                    snapshot.systemCapturing -> UiTone.Success
                    else -> UiTone.Neutral
                },
                modifier = Modifier().weight(1f),
            )
            statusCard(
                runtime, colors,
                title = "麦克风",
                value = if (snapshot.micCapturing) "采集中" else "未采集",
                detail = snapshot.micError.ifBlank { "非独占共享采集" },
                tone = when {
                    snapshot.micError.isNotBlank() -> UiTone.Danger
                    snapshot.micCapturing -> UiTone.Success
                    else -> UiTone.Neutral
                },
                modifier = Modifier().weight(1f),
            )
            statusCard(
                runtime, colors,
                title = "处理统计",
                value = "分段 ${snapshot.segments} · 译文 ${snapshot.translations}",
                detail = "OSC 发送 ${snapshot.oscSent}",
                tone = if (snapshot.translations > 0) UiTone.Success else UiTone.Neutral,
                modifier = Modifier().weight(1.2f),
            )
        }
    }

    private fun UiScope.statusCard(
        runtime: UiRuntime,
        colors: VrcColorScheme,
        title: String,
        value: String,
        detail: String,
        tone: UiTone,
        modifier: Modifier,
    ) {
        val accent = when (tone) {
            UiTone.Danger -> colors.danger
            UiTone.Success -> colors.success
            UiTone.Warning -> colors.warning
            UiTone.Info -> colors.info
            UiTone.Accent -> colors.accent
            UiTone.Neutral -> colors.textSecondary
        }
        card(modifier = modifier, spacing = 4f) {
            text(title, fontSize = 11f, color = colors.textSecondary)
            text(
                value,
                fontSize = 15f,
                weight = MicaStyle.weightSemiBold,
                color = accent,
                singleLine = true,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            text(
                detail,
                fontSize = 11f,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    private fun UiScope.notice(colors: VrcColorScheme) {
        val notice = message ?: snapshot.lastError.takeIf { it.isNotBlank() } ?: snapshot.note
        if (notice.isBlank()) return
        val isError = !message.isNullOrBlank() || snapshot.lastError.isNotBlank()
        text(
            text = notice,
            fontSize = MicaStyle.fontSizeCaption,
            color = if (isError) colors.danger else colors.textSecondary,
            modifier = Modifier().fillMaxWidth().padding(4f, 0f),
        )
    }

    private fun UiScope.captureSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("采集与输出", colors)
            text(
                "翻译悬浮窗由 keel-xr-ui 宿主承载，位置、大小与朝向可在窗口边框/设置中调整。",
                fontSize = 11f,
                color = colors.textSecondary,
            )
            switch(
                id = "translate.systemEnabled",
                label = "系统音频翻译并显示到悬浮窗",
                checked = settings.systemEnabled,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(systemEnabled = it)) },
            )
            switch(
                id = "translate.micEnabled",
                label = "麦克风翻译并输出 VRChat 聊天框",
                checked = settings.micEnabled,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(micEnabled = it)) },
            )
            switch(
                id = "translate.oscEnabled",
                label = "把译文发送到 VRChat 聊天框（经 VRC Panel OSC）",
                checked = settings.oscEnabled,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(oscEnabled = it)) },
            )
            choiceRow(
                runtime, colors,
                id = "translate.systemLanguage",
                label = "系统音频语种",
                options = listOf("auto" to "自动", "ja" to "日语", "en" to "英语"),
                selected = settings.systemLanguage,
                onSelect = { change(settings.copy(systemLanguage = it)) },
            )
            choiceRow(
                runtime, colors,
                id = "translate.micLanguage",
                label = "麦克风语种",
                options = listOf("auto" to "自动", "zh" to "中文", "en" to "英语", "ja" to "日语"),
                selected = settings.micLanguage,
                onSelect = { change(settings.copy(micLanguage = it)) },
            )
            choiceRow(
                runtime, colors,
                id = "translate.micTargetLanguage",
                label = "麦克风译文目标",
                options = listOf("en" to "英语", "ja" to "日语", "zh" to "中文"),
                selected = settings.micTargetLanguage,
                onSelect = { change(settings.copy(micTargetLanguage = it)) },
            )
        }
    }

    private fun UiScope.panelSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("翻译面板", colors)
            text(
                "背景不透明度只影响面板底色，与窗口整体不透明度无关；只读状态仅由本设置控制。",
                fontSize = 11f,
                color = colors.textSecondary,
            )
            switch(
                id = "translate.overlayEnabled",
                label = "显示翻译面板",
                checked = settings.overlayEnabled,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(overlayEnabled = it)) },
            )
            switch(
                id = "translate.panelReadOnly",
                label = "翻译面板只读（取消后可移动、缩放、调整窗口）",
                checked = settings.panelReadOnly,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(panelReadOnly = it)) },
            )
            column(modifier = Modifier().fillMaxWidth(), spacing = 4f) {
                text(
                    "背景不透明度：${(settings.panelBackgroundOpacity.coerceIn(0f, 1f) * 100f).roundToInt()}%",
                    fontSize = 12f,
                    color = colors.textSecondary,
                )
                slider(
                    id = "translate.panelBackgroundOpacity",
                    value = settings.panelBackgroundOpacity.coerceIn(0f, 1f),
                    modifier = Modifier().fillMaxWidth(),
                    onChange = { change(settings.copy(panelBackgroundOpacity = it.coerceIn(0f, 1f))) },
                )
            }
            choiceRow(
                runtime, colors,
                id = "translate.panelThemeId",
                label = "主题与配色",
                options = listOf("" to "跟随系统") + VrcColorSchemePresets.all.map { it.id to panelThemeLabel(it.id) },
                selected = settings.panelThemeId,
                onSelect = { change(settings.copy(panelThemeId = it)) },
            )
        }
    }

    private fun UiScope.llmSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("大模型（AUTODL DeepSeek）", colors)
            textField(
                id = "translate.llm.baseUrl",
                value = settings.llm.baseUrl,
                label = "Base URL",
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(llm = settings.llm.copy(baseUrl = it))) },
            )
            textField(
                id = "translate.llm.completionsPath",
                value = settings.llm.completionsPath,
                label = "Completions Path",
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(llm = settings.llm.copy(completionsPath = it))) },
            )
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                textField(
                    id = "translate.llm.model",
                    value = settings.llm.model,
                    label = "模型",
                    modifier = Modifier().weight(1.2f),
                    onChange = { change(settings.copy(llm = settings.llm.copy(model = it))) },
                )
                textField(
                    id = "translate.llm.timeoutSeconds",
                    value = settings.llm.timeoutSeconds.toString(),
                    label = "超时（秒）",
                    modifier = Modifier().weight(0.6f),
                    keyboardType = KeyboardType.Numeric,
                    numericOnly = true,
                    onChange = { value ->
                        value.toIntOrNull()?.let { seconds ->
                            change(settings.copy(llm = settings.llm.copy(timeoutSeconds = seconds)))
                        }
                    },
                )
            }
            textField(
                id = "translate.llm.apiKey",
                value = settings.llm.apiKey,
                label = "API Key",
                password = true,
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(llm = settings.llm.copy(apiKey = it))) },
            )
            textField(
                id = "translate.proxy",
                value = settings.proxy,
                label = "HTTP 代理（留空直连）",
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(proxy = it)) },
            )
        }
    }

    private fun UiScope.runtimeSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("ASR / 运行时", colors)
            textField(
                id = "translate.whisperModelFile",
                value = settings.whisperModelFile,
                label = "Whisper 模型文件名",
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(whisperModelFile = it)) },
            )
            textField(
                id = "translate.whisperModelUrl",
                value = settings.whisperModelUrl,
                label = "Whisper 模型下载地址",
                modifier = Modifier().fillMaxWidth(),
                onChange = { change(settings.copy(whisperModelUrl = it)) },
            )
            text(
                "模型下载到插件数据目录的 whisper/ 目录；首次启动若不存在会自动下载。",
                fontSize = 11f,
                color = colors.textSecondary,
            )
        }
    }

    private fun UiScope.historyPanel(runtime: UiRuntime, colors: VrcColorScheme) {
        val history = snapshot.history
        card(modifier = Modifier().fillMaxWidth().fillMaxHeight(), spacing = 10f) {
            sectionTitle("实时翻译记录（${history.size}）", colors)
            divider()
            if (history.isEmpty()) {
                text("暂无翻译记录，等待音频输入…", fontSize = 12f, color = colors.textSecondary)
            } else {
                scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "translate.history") {
                    column(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                        for (item in history) historyCard(item, colors)
                    }
                }
            }
        }
    }

    private fun UiScope.historyCard(item: HistoryItem, colors: VrcColorScheme) {
        val isMic = item.channel == "mic"
        column(
            modifier = Modifier()
                .fillMaxWidth()
                .background(colors.surfaceAlt, MicaStyle.radiusControl)
                .padding(MicaStyle.space12),
            spacing = 4f,
        ) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8, verticalCenter = true) {
                badge(
                    label = if (isMic) "麦克风" else "系统",
                    tone = if (isMic) UiTone.Info else UiTone.Accent,
                )
                text(
                    "${item.time} · ${languageLabel(item.language)}",
                    fontSize = 11f,
                    color = colors.textSecondary,
                    modifier = Modifier().weight(1f),
                    singleLine = true,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.original.isNotBlank()) {
                text(item.original, fontSize = 12f, color = colors.textSecondary)
            }
            if (item.translated.isNotBlank()) {
                text(
                    item.translated,
                    fontSize = 15f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.textPrimary,
                )
            }
            if (item.status.isNotBlank() && item.status != "ok") {
                text(item.status, fontSize = 11f, color = colors.danger, modifier = Modifier().fillMaxWidth())
            }
        }
    }

    private fun UiScope.sectionTitle(title: String, colors: VrcColorScheme) {
        text(title, fontSize = 14f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
        divider()
    }

    private fun UiScope.choiceRow(
        runtime: UiRuntime,
        colors: VrcColorScheme,
        id: String,
        label: String,
        options: List<Pair<String, String>>,
        selected: String,
        onSelect: (String) -> Unit,
    ) {
        column(modifier = Modifier().fillMaxWidth(), spacing = 4f) {
            text(label, fontSize = 12f, color = colors.textSecondary)
            segmentedControl(
                id = id,
                options = options.map { (code, name) -> ChoiceItem(code, name) },
                selected = selected,
                modifier = Modifier().fillMaxWidth(),
                onSelect = onSelect,
            )
        }
    }

    private fun languageLabel(code: String): String = when (code.lowercase()) {
        "ja", "jp" -> "日语"
        "en" -> "英语"
        "zh", "cn" -> "中文"
        "ko" -> "韩语"
        "" -> "未知"
        else -> code
    }

    private fun panelThemeLabel(id: String): String = when (id) {
        "blue-white" -> "蓝白"
        "purple-white" -> "紫白"
        "orange-white" -> "橙白"
        "red-white" -> "红白"
        "mono-white" -> "黑白"
        "vrc-blue-black" -> "蓝黑"
        "vrc-green-black" -> "绿黑"
        else -> VrcColorSchemePresets.byId(id)?.displayName ?: id
    }
}

/** 插件页面主题：沿用 VrcTheme 云母配色，但把阴影改为低透明度中性色，避免桌面后端分层阴影发蓝发亮。 */
internal fun translateXrTheme(): VrcTheme = VrcTheme(
    colors = VrcColorSchemePresets.default.copy(shadow = UiColor.opaque(0x000000).withAlpha(0.08f)),
)

/** 翻译面板主题：空 themeId 跟随系统主题；背景不透明度同时压低内容区各类底色透明度。 */
internal fun translatePanelTheme(themeId: String, backgroundOpacity: Float): VrcTheme {
    val base = if (themeId.isBlank()) {
        translateXrTheme()
    } else {
        VrcTheme(colors = VrcColorSchemePresets.byId(themeId) ?: VrcColorSchemePresets.default)
    }
    val c = base.colors
    val alpha = backgroundOpacity.coerceIn(0f, 1f)
    return base.copy(
        colors = c.copy(
            canvas = c.canvas.withAlpha(alpha),
            surface = c.surface.withAlpha(alpha),
            surfaceAlt = c.surfaceAlt.withAlpha(alpha),
            glassRegular = c.glassRegular.withAlpha(c.glassRegular.alpha * alpha),
            glassThick = c.glassThick.withAlpha(c.glassThick.alpha * alpha),
            glassThickest = c.glassThickest.withAlpha(c.glassThickest.alpha * alpha),
            shadow = c.shadow.withAlpha(c.shadow.alpha * alpha),
        ),
    )
}
