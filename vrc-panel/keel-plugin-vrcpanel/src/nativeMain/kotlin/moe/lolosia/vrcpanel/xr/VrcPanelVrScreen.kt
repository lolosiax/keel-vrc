package moe.lolosia.vrcpanel.xr


import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.ContentAlignment
import moe.lolosia.keelxr.ui.runtime.HorizontalAlignment
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.TextOverflow
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.vrcpanel.engine.EngineApi

/**
 * VRC Panel 的 VR 独立窗口页面：只显示本插件内容（好友位置 / 换装预设两个内页），
 * 不承载其他插件页面；窗口可关闭，位置与大小由 keel-xr-ui 宿主按稳定 key 持久化。
 */
internal class VrcPanelVrScreen(
    private val onAction: (String, String) -> Unit,
    private val onInvalidate: () -> Unit,
) : UiScreen {

    var tab: String = "friends"
    var account: String = ""
    var status: String = ""
    var summary: String = ""
    var notice: String = ""
    var footer: String = ""
    var loading: Boolean = false
    var emptyTitle: String = ""
    var emptyDesc: String = ""
    var rows: List<EngineApi.Row> = emptyList()

    fun setTab(target: String) {
        if (target == "friends" || target == "outfits") tab = target
    }

    fun update(
        account: String,
        status: String,
        summary: String,
        notice: String,
        footer: String,
        loading: Boolean,
        emptyTitle: String,
        emptyDesc: String,
        rows: List<EngineApi.Row>,
    ): Boolean {
        if (account == this.account && status == this.status && summary == this.summary &&
            notice == this.notice && footer == this.footer && loading == this.loading &&
            emptyTitle == this.emptyTitle && emptyDesc == this.emptyDesc && rows == this.rows
        ) {
            return false
        }
        this.account = account
        this.status = status
        this.summary = summary
        this.notice = notice
        this.footer = footer
        this.loading = loading
        this.emptyTitle = emptyTitle
        this.emptyDesc = emptyDesc
        this.rows = rows
        return true
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight).padding(MicaStyle.space16),
            spacing = MicaStyle.space12,
        ) {
            header(runtime, colors)
            tabBar(runtime, colors)
            toolbar(runtime, colors)
            if (notice.isNotBlank()) {
                box(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .background(colors.warning.withAlpha(0.14f), MicaStyle.radiusControl)
                        .padding(MicaStyle.space12),
                ) {
                    text(notice, fontSize = MicaStyle.fontSizeBody, color = colors.warning)
                }
            }
            when {
                loading && rows.isEmpty() -> loadingState(runtime, colors)
                rows.isEmpty() -> emptyState(runtime, colors)
                else -> rowList(runtime, colors)
            }
            text(footer, fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
        }
    }

    private fun UiScope.header(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                text("VRC Panel", fontSize = 24f, weight = MicaStyle.weightSemiBold, color = colors.inkStrong)
                text("好友位置面板 · 模型换装预设", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
            }
            badge(
                label = account.ifBlank { "未登录" },
                tone = if (account.isNotBlank() && account != "未登录") UiTone.Accent else UiTone.Neutral,
            )
        }
    }

    private fun UiScope.tabBar(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            tabs(
                id = "vrc-panel.tabs",
                items = listOf(
                    ChoiceItem("friends", "好友位置", glyph = "user"),
                    ChoiceItem("outfits", "换装预设", glyph = "star"),
                ),
                selected = tab,
                modifier = Modifier().weight(1f),
                onSelect = { next ->
                    if (tab != next) {
                        tab = next
                        onAction("switch-tab", next)
                        onInvalidate()
                    }
                },
            )
            button(
                id = "vrc-panel.save-preset",
                label = "保存当前穿着",
                kind = ButtonKind.Secondary,
                leadingGlyph = "add",
                onClick = { onAction("save-preset", "") },
            )
        }
    }

    private fun UiScope.toolbar(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                text(
                    status,
                    fontSize = MicaStyle.fontSizeBody,
                    color = colors.textPrimary,
                    singleLine = true,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotBlank()) {
                    text(summary, fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                }
            }
            button(
                id = "vrc-panel.refresh",
                label = "刷新",
                kind = ButtonKind.Secondary,
                leadingGlyph = "refresh",
                onClick = { onAction("refresh", "") },
            )
        }
    }

    private fun UiScope.loadingState(runtime: UiRuntime, colors: VrcColorScheme) {
        box(
            modifier = Modifier().fillMaxWidth().weight(1f),
            contentAlignment = ContentAlignment.Center,
        ) {
            column(spacing = MicaStyle.space8, horizontalAlignment = HorizontalAlignment.Center) {
                spinner(tone = UiTone.Accent, label = "正在加载好友位置…")
                text(
                    "首次拉取 700+ 好友会按 VRChat API 限流分页进行，请稍候。",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
    }

    private fun UiScope.emptyState(runtime: UiRuntime, colors: VrcColorScheme) {
        box(
            modifier = Modifier().fillMaxWidth().weight(1f),
            contentAlignment = ContentAlignment.Center,
        ) {
            column(
                modifier = Modifier().padding(MicaStyle.space24),
                spacing = MicaStyle.space8,
                horizontalAlignment = HorizontalAlignment.Center,
            ) {
                text(
                    emptyTitle.ifBlank { "暂无内容" },
                    fontSize = 18f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.textPrimary,
                )
                text(
                    emptyDesc,
                    fontSize = MicaStyle.fontSizeBody,
                    color = colors.textSecondary,
                )
            }
        }
    }

    private fun UiScope.rowList(runtime: UiRuntime, colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrc-panel.rows.$tab") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space8), spacing = MicaStyle.space8) {
                for (row in rows) {
                    rowCard(row, colors)
                }
            }
        }
    }

    private fun UiScope.rowCard(row: EngineApi.Row, colors: VrcColorScheme) {
        column(
            modifier = Modifier()
                .fillMaxWidth()
                .background(colors.surfaceAlt, MicaStyle.radiusCard)
                .border(colors.outline, 1f, MicaStyle.radiusCard)
                .padding(MicaStyle.space12),
            spacing = MicaStyle.space8,
        ) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        row.title,
                        fontSize = MicaStyle.fontSizeLabel,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                        singleLine = true,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    text(row.meta, fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                    if (row.friends.isNotBlank()) {
                        text(
                            row.friends,
                            fontSize = MicaStyle.fontSizeCaption,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (row.primaryLabel.isNotBlank()) {
                    button(
                        id = "vrc-panel.row.${row.key}.primary",
                        label = row.primaryLabel,
                        kind = ButtonKind.Primary,
                        onClick = { onAction(row.primaryAction, row.key) },
                    )
                }
                if (row.secondaryLabel.isNotBlank()) {
                    button(
                        id = "vrc-panel.row.${row.key}.secondary",
                        label = row.secondaryLabel,
                        kind = ButtonKind.Ghost,
                        onClick = { onAction(row.secondaryAction, row.secondaryArg.ifBlank { row.key }) },
                    )
                }
            }
        }
    }
}
