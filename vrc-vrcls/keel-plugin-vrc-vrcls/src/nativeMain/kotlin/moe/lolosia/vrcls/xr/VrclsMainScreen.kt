package moe.lolosia.vrcls.xr

import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.ContentAlignment
import moe.lolosia.keelxr.ui.runtime.Modifier
import moe.lolosia.keelxr.ui.runtime.TextAlign
import moe.lolosia.keelxr.ui.runtime.TextOverflow
import moe.lolosia.keelxr.ui.runtime.UiNode
import moe.lolosia.keelxr.ui.runtime.UiRuntime
import moe.lolosia.keelxr.ui.runtime.UiScope
import moe.lolosia.keelxr.ui.runtime.UiScreen
import moe.lolosia.keelxr.ui.runtime.UiTone
import moe.lolosia.keelxr.ui.theme.MicaStyle
import moe.lolosia.keelxr.ui.theme.VrcColorScheme
import moe.lolosia.vrcls.host.VrclsHost
import moe.lolosia.vrcls.model.VrclsHistoryItem
import moe.lolosia.vrcls.model.VrclsLanguages
import moe.lolosia.vrcls.model.VrclsSettings
import moe.lolosia.vrcls.model.VrclsSnapshot
import moe.lolosia.vrcls.time.VrclsDates

/**
 * VRCLS 页面（keel-xr-ui）：沿用 VRCLS 主窗口（顶部连接/监听控制、字幕列表、底部手动发送）
 * 与设置页（左侧导航：主界面 / 翻译 / VR集成 / 用户中心）的布局与文案。
 *
 * 与桌面版 VRCLS 的差异仅限 keel-vrc 兼容：窗口控件由宿主提供、主界面与设置页合并到单页导航、
 * OSC 端点由 vrc-panel 管理、网络代理与 DPAPI 令牌存取为平台实现细节，不在界面添加额外说明。
 */
class VrclsMainScreen(
    private val onAction: (String, String) -> Unit,
    private val onSettingsChange: (VrclsSettings) -> Unit,
    private val onInvalidate: () -> Unit,
) : UiScreen {

    var snapshot: VrclsSnapshot = VrclsSnapshot()
    var settings: VrclsSettings = VrclsSettings()
    var page: String = "main"
    var message: String? = null
    var inputText: String = ""
    var loginName: String = ""
    var password: String = ""
    var usageStartDate: String = VrclsDates.daysAgo(6)
    var usageEndDate: String = VrclsDates.today()
    private var pendingSettings: VrclsSettings? = null

    /** 宿主快照更新；返回 true 表示页面内容需要重建。 */
    fun updateSnapshot(next: VrclsSnapshot): Boolean {
        val pending = pendingSettings
        if (pending != null && next.settings == pending) pendingSettings = null
        val adopt = pendingSettings == null
        val stored = next.copy(settings = if (adopt) next.settings else settings)
        if (adopt) settings = next.settings
        if (stored == snapshot) return false
        snapshot = stored
        return true
    }

    fun setMessage(next: String?) {
        message = next
    }

    private fun change(next: VrclsSettings) {
        settings = next
        pendingSettings = next
        message = null
        onSettingsChange(next)
        onInvalidate()
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight).padding(MicaStyle.space16),
            spacing = MicaStyle.space12,
        ) {
            row(modifier = Modifier().fillMaxWidth().weight(1f), spacing = MicaStyle.space12) {
                navigationRail(
                    id = "vrcls.nav",
                    items = NAV_ITEMS,
                    selected = page,
                    onSelect = { next ->
                        if (page != next) {
                            page = next
                            message = null
                            onInvalidate()
                        }
                    },
                )
                column(modifier = Modifier().weight(1f).fillMaxHeight(), spacing = MicaStyle.space8) {
                    banner(colors)
                    when (page) {
                        "translate" -> translatePage(colors)
                        "vr" -> vrPage(colors)
                        "account" -> accountPage(colors)
                        else -> mainPage(colors)
                    }
                }
            }
        }
    }

    // ---- 主窗口 ----

    private fun UiScope.mainPage(colors: VrcColorScheme) {
        column(modifier = Modifier().fillMaxWidth().weight(1f), spacing = MicaStyle.space8) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8, verticalCenter = true) {
                box(
                    modifier = Modifier()
                        .width(10f)
                        .height(10f)
                        .background(connectionColor(colors), MicaStyle.radiusPill),
                ) {}
                text(connectionStateText(), fontSize = 11f, color = colors.textSecondary)
                chip(
                    id = "vrcls.main.mic",
                    label = "麦克风",
                    selected = settings.micEnabled,
                    onClick = { change(settings.copy(micEnabled = !settings.micEnabled)) },
                )
                chip(
                    id = "vrcls.main.desktop",
                    label = "监听音频",
                    selected = settings.desktopEnabled,
                    onClick = { change(settings.copy(desktopEnabled = !settings.desktopEnabled)) },
                )
                column(modifier = Modifier().weight(1f)) {}
                iconButton(
                    id = "vrcls.main.vrWindow",
                    glyph = "globe",
                    onClick = { onAction(ACTION_OPEN_VR_WINDOW, "") },
                )
            }
            transcriptList(colors)
            manualInputRow(colors)
        }
    }

    private fun UiScope.transcriptList(colors: VrcColorScheme) {
        val history = snapshot.history
        if (history.isEmpty()) {
            column(modifier = Modifier().fillMaxWidth().weight(1f)) {}
            return
        }
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcls.transcript") {
            column(modifier = Modifier().fillMaxWidth().padding(4f), spacing = 10f) {
                for (item in history) transcriptRow(colors, item)
            }
        }
    }

    private fun UiScope.transcriptRow(colors: VrcColorScheme, item: VrclsHistoryItem) {
        val barColor = if (item.channel == "desktop") colors.success else colors.accent
        row(modifier = Modifier().fillMaxWidth(), spacing = 10f) {
            box(
                modifier = Modifier()
                    .width(3f)
                    .height(44f)
                    .background(barColor, 1.5f),
            ) {}
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                if (item.status.isNotBlank() && item.status != "ok") {
                    badge(label = item.status, tone = UiTone.Warning)
                }
                val t1 = displayText(item.translated1)
                val t2 = displayText(item.translated2)
                val t3 = displayText(item.translated3)
                val original = displayText(item.original)
                if (settings.showTranslation1 && t1.isNotBlank()) {
                    text(t1, fontSize = 18f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
                }
                if (settings.showTranslation2 && t2.isNotBlank()) {
                    text(t2, fontSize = 18f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
                }
                if (settings.showTranslation3 && t3.isNotBlank()) {
                    text(t3, fontSize = 18f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
                }
                if (settings.showOriginal && original.isNotBlank()) {
                    text(original, fontSize = 13f, color = colors.textSecondary)
                }
            }
        }
    }

    private fun UiScope.manualInputRow(colors: VrcColorScheme) {
        row(
            modifier = Modifier()
                .fillMaxWidth()
                .border(colors.outline, 1f, MicaStyle.radiusControl)
                .padding(MicaStyle.space8),
            spacing = MicaStyle.space8,
            verticalCenter = true,
        ) {
            textField(
                id = "vrcls.main.input",
                value = inputText,
                placeholder = "输入文字并发送 OSC 翻译",
                modifier = Modifier().weight(1f),
                onChange = { value ->
                    inputText = value
                    onInvalidate()
                },
                onSubmit = { value -> sendManualText(value) },
            )
            button(
                id = "vrcls.main.send",
                label = "发送翻译",
                enabled = !snapshot.busy && inputText.isNotBlank(),
                onClick = { sendManualText(inputText) },
            )
        }
    }

    private fun sendManualText(raw: String) {
        val value = raw.trim()
        if (value.isBlank() || snapshot.busy) return
        message = null
        inputText = ""
        onInvalidate()
        onAction(VrclsHost.ACTION_TRANSLATE, value)
    }

    // ---- 翻译设置 ----

    private fun UiScope.translatePage(colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcls.settings") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space12) {
                text(
                    "识别与翻译",
                    fontSize = 26f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                microphoneLanguageCard(colors)
                textSendCard(colors)
                displayFilterCard(colors)
            }
        }
    }

    private fun UiScope.microphoneLanguageCard(colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("麦克风语言通道", colors)
            sectionDescription("配置麦克风说话的语言，以及你希望翻译成的目标语言。", colors)
            dropdown(
                id = "vrcls.settings.source",
                value = VrclsLanguages.label(settings.sourceLanguage),
                options = VrclsLanguages.sourceOptions().map { (code, name) -> ChoiceItem(code, name) },
                label = "识别语言",
                selected = settings.sourceLanguage,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(sourceLanguage = code)) },
            )
            dropdown(
                id = "vrcls.settings.target1",
                value = VrclsLanguages.targetLabel(settings.targetLanguage1),
                options = VrclsLanguages.targetOptions(false).map { (code, name) -> ChoiceItem(code, name) },
                label = "第一翻译",
                selected = settings.targetLanguage1,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(targetLanguage1 = code)) },
            )
            dropdown(
                id = "vrcls.settings.target2",
                value = VrclsLanguages.targetLabel(settings.normalizedTarget2),
                options = VrclsLanguages.targetOptions(true).map { (code, name) -> ChoiceItem(code, name) },
                label = "第二翻译",
                selected = settings.normalizedTarget2,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(targetLanguage2 = code)) },
            )
            dropdown(
                id = "vrcls.settings.target3",
                value = VrclsLanguages.targetLabel(settings.normalizedTarget3),
                options = VrclsLanguages.targetOptions(true).map { (code, name) -> ChoiceItem(code, name) },
                label = "第三翻译",
                selected = settings.normalizedTarget3,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(targetLanguage3 = code)) },
            )
        }
    }

    private fun UiScope.textSendCard(colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("主窗体文字输入翻译", colors)
            sectionDescription(
                "单独设置主窗体底部文字输入框的三路翻译目标语言。这里只影响手动输入发送，不影响麦克风和监听音频。",
                colors,
            )
            dropdown(
                id = "vrcls.settings.textTarget1",
                value = VrclsLanguages.targetLabel(settings.textTargetLanguage1),
                options = VrclsLanguages.targetOptions(false).map { (code, name) -> ChoiceItem(code, name) },
                label = "第一翻译",
                selected = settings.textTargetLanguage1,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(textTargetLanguage1 = code)) },
            )
            dropdown(
                id = "vrcls.settings.textTarget2",
                value = VrclsLanguages.targetLabel(settings.normalizedTextTarget2),
                options = VrclsLanguages.targetOptions(true).map { (code, name) -> ChoiceItem(code, name) },
                label = "第二翻译",
                selected = settings.normalizedTextTarget2,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(textTargetLanguage2 = code)) },
            )
            dropdown(
                id = "vrcls.settings.textTarget3",
                value = VrclsLanguages.targetLabel(settings.normalizedTextTarget3),
                options = VrclsLanguages.targetOptions(true).map { (code, name) -> ChoiceItem(code, name) },
                label = "第三翻译",
                selected = settings.normalizedTextTarget3,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { code -> change(settings.copy(textTargetLanguage3 = code)) },
            )
        }
    }

    private fun UiScope.displayFilterCard(colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("显示与过滤", colors)
            sectionDescription("控制主窗口显示哪些文本，并决定是否过滤 Emoji。", colors)
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                switch(
                    id = "vrcls.settings.showOriginal",
                    label = "原文",
                    checked = settings.showOriginal,
                    modifier = Modifier().weight(1f),
                    onChange = { change(settings.copy(showOriginal = it)) },
                )
                switch(
                    id = "vrcls.settings.showT1",
                    label = "译文1",
                    checked = settings.showTranslation1,
                    modifier = Modifier().weight(1f),
                    onChange = { change(settings.copy(showTranslation1 = it)) },
                )
                switch(
                    id = "vrcls.settings.showT2",
                    label = "译文2",
                    checked = settings.showTranslation2,
                    modifier = Modifier().weight(1f),
                    onChange = { change(settings.copy(showTranslation2 = it)) },
                )
                switch(
                    id = "vrcls.settings.showT3",
                    label = "译文3",
                    checked = settings.showTranslation3,
                    modifier = Modifier().weight(1f),
                    onChange = { change(settings.copy(showTranslation3 = it)) },
                )
            }
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        "过滤 Emoji",
                        fontSize = 14f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    text("开启后会在显示内容时移除表情符号。", fontSize = 12f, color = colors.textSecondary)
                }
                switch(
                    id = "vrcls.settings.filterEmoji",
                    label = "",
                    checked = settings.filterEmoji,
                    onChange = { change(settings.copy(filterEmoji = it)) },
                )
            }
        }
    }

    // ---- VR 集成 ----

    private fun UiScope.vrPage(colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcls.vr") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space12) {
                text(
                    "VRChat 与 SteamVR",
                    fontSize = 26f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    sectionTitle("OSC 发送 (VRChat Chatbox)", colors)
                    sectionDescription("配置如何将翻译结果发送到 VRChat 头顶的文字气泡。", colors)
                    textField(
                        id = "vrcls.settings.chatboxTemplate",
                        value = settings.chatboxTemplate,
                        label = "Chatbox 消息模板",
                        placeholder = "{translatedText}",
                        multiline = true,
                        modifier = Modifier().fillMaxWidth(),
                        onChange = { value -> change(settings.copy(chatboxTemplate = value)) },
                    )
                    row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                        column(modifier = Modifier().weight(1f), spacing = 2f) {
                            text(
                                "发送 Chatbox 提示音",
                                fontSize = 14f,
                                weight = MicaStyle.weightSemiBold,
                                color = colors.textPrimary,
                            )
                            text("发送消息时附带提示音反馈。", fontSize = 12f, color = colors.textSecondary)
                        }
                        switch(
                            id = "vrcls.settings.chatboxSound",
                            label = "",
                            checked = settings.chatboxSound,
                            onChange = { change(settings.copy(chatboxSound = it)) },
                        )
                    }
                    row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                        column(modifier = Modifier().weight(1f), spacing = 2f) {
                            text(
                                "暂停向 VRChat 发送 Chatbox 消息",
                                fontSize = 14f,
                                weight = MicaStyle.weightSemiBold,
                                color = colors.textPrimary,
                            )
                            text(
                                "开启后不再向 VRChat Chatbox 发送新的消息；已显示的文字不会被清空。",
                                fontSize = 12f,
                                color = colors.textSecondary,
                            )
                        }
                        switch(
                            id = "vrcls.settings.chatboxPaused",
                            label = "",
                            checked = !settings.chatboxEnabled,
                            onChange = { paused -> change(settings.copy(chatboxEnabled = !paused)) },
                        )
                    }
                }
            }
        }
    }

    // ---- 用户中心 ----

    private fun UiScope.accountPage(colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcls.account") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space12) {
                text(
                    "用户中心",
                    fontSize = 26f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                accountSummaryCard(colors)
                connectionCard(colors)
                quotaCard(colors)
            }
        }
    }

    private fun UiScope.accountSummaryCard(colors: VrcColorScheme) {
        val user = snapshot.user
        val loggedIn = snapshot.authMode != "none"
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                box(
                    modifier = Modifier()
                        .width(52f)
                        .height(52f)
                        .background(colors.surfaceAlt, MicaStyle.radiusPill),
                    contentAlignment = ContentAlignment.Center,
                ) {
                    icon(name = "user", size = 30f, color = colors.accent)
                }
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        if (loggedIn) user?.username?.ifBlank { "未登录账户" } ?: "未登录账户" else "未登录账户",
                        fontSize = 24f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.inkStrong,
                    )
                    text(authModeSummary(), fontSize = 13f, color = colors.textSecondary)
                    if (loggedIn && !user?.email.isNullOrBlank()) {
                        text(user.email, fontSize = 12f, color = colors.textSecondary)
                    }
                }
                badge(label = connectionStateText(), tone = connectionTone())
            }
        }
    }

    private fun UiScope.connectionCard(colors: VrcColorScheme) {
        val loggedIn = snapshot.authMode != "none"
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("服务器连接与账户", colors)
            if (loggedIn) {
                text("当前会话连接正常", fontSize = 13f, color = colors.textSecondary)
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    button(
                        id = "vrcls.account.refresh",
                        label = "刷新账户状态",
                        kind = ButtonKind.Secondary,
                        leadingGlyph = "refresh",
                        enabled = !snapshot.busy,
                        onClick = { onAction(VrclsHost.ACTION_REFRESH_ACCOUNT, "") },
                    )
                    button(
                        id = "vrcls.account.logout",
                        label = "退出登录",
                        kind = ButtonKind.Secondary,
                        enabled = !snapshot.busy,
                        onClick = { onAction(VrclsHost.ACTION_LOGOUT, "") },
                    )
                }
            } else {
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                    textField(
                        id = "vrcls.account.login",
                        value = loginName,
                        label = "用户名",
                        modifier = Modifier().weight(1f),
                        onChange = { value ->
                            loginName = value
                            onInvalidate()
                        },
                    )
                    textField(
                        id = "vrcls.account.password",
                        value = password,
                        label = "密码",
                        password = true,
                        modifier = Modifier().weight(1f),
                        onChange = { value ->
                            password = value
                            onInvalidate()
                        },
                    )
                }
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    button(
                        id = "vrcls.account.submit",
                        label = "登录 / 测试连接",
                        enabled = !snapshot.busy && loginName.isNotBlank() && password.isNotEmpty(),
                        onClick = {
                            message = null
                            onAction(VrclsHost.ACTION_LOGIN, loginName + "\u0001" + password)
                        },
                    )
                    button(
                        id = "vrcls.account.guest",
                        label = "访客试用",
                        kind = ButtonKind.Secondary,
                        enabled = !snapshot.busy,
                        onClick = {
                            message = null
                            onAction(VrclsHost.ACTION_GUEST, "")
                        },
                    )
                }
            }
            divider()
            text(
                "高级设置：自定义接口地址 (Base URL)",
                fontSize = 14f,
                weight = MicaStyle.weightSemiBold,
                color = colors.textPrimary,
            )
            textField(
                id = "vrcls.settings.baseUrl",
                value = settings.baseUrl,
                label = "接口 Base URL",
                placeholder = "https://www.voicelinkvr.top",
                modifier = Modifier().fillMaxWidth(),
                onChange = { value -> change(settings.copy(baseUrl = value)) },
            )
            textField(
                id = "vrcls.settings.proxy",
                value = settings.proxy,
                label = "HTTP 代理",
                placeholder = "http://127.0.0.1:7890",
                modifier = Modifier().fillMaxWidth(),
                onChange = { value -> change(settings.copy(proxy = value)) },
            )
        }
    }

    private fun UiScope.quotaCard(colors: VrcColorScheme) {
        val account = snapshot.account
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("额度与用量", colors)
            sectionDescription("展示服务端已计算的正式账户用量及状态。", colors)
            if (account != null) {
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                    metric(colors, "今日剩余额度", account.remainingDaily?.toString() ?: "不限", Modifier().weight(1f))
                    metric(colors, "今日总额度", account.dailyLimit?.toString() ?: "不限", Modifier().weight(1f))
                    metric(colors, "加油包余额", account.addonResourceBalance?.toString() ?: "0", Modifier().weight(1f))
                    metric(
                        colors,
                        "账户有效期",
                        account.expirationUtc.ifBlank { "长期有效" },
                        Modifier().weight(1f),
                    )
                }
                if (snapshot.accountError.isNotBlank()) {
                    text(snapshot.accountError, fontSize = 12f, color = colors.danger)
                }
            }
            divider()
            text("区间用量查询", fontSize = 14f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
            text("统计区间（按 UTC 日）", fontSize = 12f, color = colors.textSecondary)
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                datePicker(
                    id = "vrcls.account.usageStart",
                    value = usageStartDate,
                    label = "起始日期",
                    modifier = Modifier().weight(1f),
                    onChange = { value ->
                        usageStartDate = value
                        message = null
                        onInvalidate()
                    },
                )
                datePicker(
                    id = "vrcls.account.usageEnd",
                    value = usageEndDate,
                    label = "结束日期",
                    modifier = Modifier().weight(1f),
                    onChange = { value ->
                        usageEndDate = value
                        message = null
                        onInvalidate()
                    },
                )
                button(
                    id = "vrcls.account.usageQuery",
                    label = "查询明细",
                    kind = ButtonKind.Secondary,
                    enabled = !snapshot.busy,
                    onClick = {
                        message = null
                        val start = VrclsDates.normalize(usageStartDate)
                        val end = VrclsDates.normalize(usageEndDate)
                        when {
                            start == null || end == null -> {
                                message = "请选择查询开始日期和结束日期"
                                onInvalidate()
                            }
                            start > end -> {
                                message = "查询开始日期不能晚于结束日期"
                                onInvalidate()
                            }
                            else -> onAction(VrclsHost.ACTION_QUERY_USAGE, "$start|$end")
                        }
                    },
                )
            }
            if (snapshot.usageStatus.isNotBlank()) {
                text(snapshot.usageStatus, fontSize = 12f, color = colors.textSecondary)
            }
            val report = snapshot.usage
            if (report != null) {
                val summary = buildString {
                    append("每日上限 ${report.dailyLimit?.toString() ?: "不限"}")
                    append(" · 资源消耗 ${report.resourceUsed}")
                    if (report.addonResourceUsed > 0) append(" · 加油包消耗 ${report.addonResourceUsed}")
                }
                text("区间摘要：$summary", fontSize = 12f, color = colors.textPrimary)
                val rows = report.days.map { day ->
                    listOf(
                        day.date.ifBlank { "—" },
                        day.successCount.toString(),
                        (day.dailyLimit ?: report.dailyLimit)?.toString() ?: "不限",
                        (day.remainingDaily ?: report.remainingDaily)?.toString() ?: "—",
                    )
                }
                table(
                    id = "vrcls.account.usageTable",
                    columns = listOf(
                        UiNode.Table.Column("日期", weight = 1.4f),
                        UiNode.Table.Column("成功请求", weight = 1f, align = TextAlign.Center),
                        UiNode.Table.Column("日上限", weight = 1f, align = TextAlign.Center),
                        UiNode.Table.Column("日剩余", weight = 1f, align = TextAlign.Center),
                    ),
                    rows = rows,
                    modifier = Modifier().fillMaxWidth(),
                    emptyText = "",
                )
            }
        }
    }

    // ---- 公共片段 ----

    private fun UiScope.metric(colors: VrcColorScheme, title: String, value: String, modifier: Modifier) {
        column(
            modifier = modifier.background(colors.surfaceAlt, MicaStyle.radiusControl).padding(MicaStyle.space12),
            spacing = 2f,
        ) {
            text(title, fontSize = 11f, color = colors.textSecondary)
            text(
                value,
                fontSize = 18f,
                weight = MicaStyle.weightSemiBold,
                color = colors.accent,
                singleLine = true,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    private fun UiScope.sectionTitle(title: String, colors: VrcColorScheme) {
        text(title, fontSize = 14f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
        divider()
    }

    private fun UiScope.sectionDescription(description: String, colors: VrcColorScheme) {
        text(description, fontSize = 12f, color = colors.textSecondary)
    }

    private fun UiScope.banner(colors: VrcColorScheme) {
        val line = message?.takeIf { it.isNotBlank() } ?: snapshot.lastError.takeIf { it.isNotBlank() }
        if (line == null) return
        row(
            modifier = Modifier()
                .fillMaxWidth()
                .background(colors.surfaceAlt, 6f)
                .border(colors.warning, 1f, 6f)
                .padding(8f, 6f),
            spacing = MicaStyle.space8,
            verticalCenter = true,
        ) {
            text(line, fontSize = 12f, color = colors.textPrimary, modifier = Modifier().weight(1f))
            button(
                id = "vrcls.alert.close",
                label = "关闭",
                kind = ButtonKind.Ghost,
                onClick = {
                    message = null
                    onAction(VrclsHost.ACTION_CLEAR_ERROR, "")
                },
            )
        }
    }

    private fun connectionStateText(): String = when {
        snapshot.busy -> "连接中"
        snapshot.authMode != "none" -> "已连接"
        else -> "未连接"
    }

    private fun connectionColor(colors: VrcColorScheme): UiColor = when {
        snapshot.busy -> colors.warning
        snapshot.authMode != "none" -> colors.success
        else -> colors.textSecondary
    }

    private fun connectionTone(): UiTone = when {
        snapshot.busy -> UiTone.Info
        snapshot.authMode != "none" -> UiTone.Success
        else -> UiTone.Neutral
    }

    private fun authModeSummary(): String = when (snapshot.authMode) {
        "guest" -> "匿名试用模式"
        "account" -> "账号登录"
        else -> "未登录"
    }

    /** 主窗口译文/原文显示过滤：开启“过滤 Emoji”时移除常见表情符号码位。 */
    private fun displayText(value: String): String {
        if (!settings.filterEmoji || value.isEmpty()) return value
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            val code = c.code
            if (code in 0xD800..0xDBFF && i + 1 < value.length) {
                val low = value[i + 1].code
                if (low in 0xDC00..0xDFFF) {
                    val cp = 0x10000 + ((code - 0xD800) shl 10) + (low - 0xDC00)
                    if (cp in 0x1F000..0x1FAFF) {
                        i += 2
                        continue
                    }
                    out.append(c).append(value[i + 1])
                    i += 2
                    continue
                }
            }
            if (code in 0x2600..0x27BF || code == 0xFE0F || code == 0x200D) {
                i += 1
                continue
            }
            out.append(c)
            i += 1
        }
        return out.toString()
    }

    companion object {
        const val ACTION_OPEN_VR_WINDOW = "open-vr-window"

        private val NAV_ITEMS = listOf(
            ChoiceItem("main", "主界面", glyph = "home"),
            ChoiceItem("translate", "翻译", glyph = "globe"),
            ChoiceItem("vr", "VR集成", glyph = "link"),
            ChoiceItem("account", "用户中心", glyph = "user"),
        )
    }
}
