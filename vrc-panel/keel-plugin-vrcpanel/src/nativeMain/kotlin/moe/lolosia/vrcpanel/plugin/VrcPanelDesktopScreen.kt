package moe.lolosia.vrcpanel.plugin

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
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.VrcPanelOscRoute
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry

/**
 * VRC Panel 桌面主页面（keel-xr-ui）：沿用原 Compose 页面的信息结构
 * （页头、运行状态、登录/2FA、模型与换装预设、运行/OSC/代理设置）。
 * 旧 webview 画面与 RmlUi 悬浮窗几何参数不再出现；轮盘由 keel-xr 系统轮盘承载。
 */
class VrcPanelDesktopScreen(
    private val onAction: (String, String) -> Unit,
    private val onInvalidate: () -> Unit,
) : UiScreen {

    var snapshot: VrcPanelSnapshot = VrcPanelSnapshot()
    var outfit: OutfitStateDto = OutfitStateDto()
    var settings: VrcPanelSettings = VrcPanelSettings()
    var wheelRegistry: List<VrcPanelWheelRegistry.Item> = emptyList()
    var message: String? = null
    var busy: Boolean = false

    var username: String = ""
    var password: String = ""
    var twoFactorCode: String = ""
    var twoFactorMethod: String = "totp"
    var presetName: String = ""

    // 设置草稿：文本输入框保留原始字符串，避免输入过程被数值解析回写打断
    var runtimeMode: String = "vr"
        private set
    var wheelEnabled: Boolean = true
        private set
    var autoReplayPreset: Boolean = true
        private set
    var oscHost: String = "127.0.0.1"
        private set
    var oscPort: String = "9000"
        private set
    var oscListenPort: String = "9001"
        private set
    var proxyHost: String = "127.0.0.1"
        private set
    var proxyPort: String = "7890"
        private set
    var oscRoutes: List<VrcPanelOscRoute> = emptyList()
        private set
    private var nextRouteId: Int = 1

    fun updateState(
        nextSnapshot: VrcPanelSnapshot,
        nextOutfit: OutfitStateDto,
        registry: List<VrcPanelWheelRegistry.Item>,
    ): Boolean {
        var changed = false
        if (nextSnapshot != snapshot) {
            snapshot = nextSnapshot
            changed = true
            if (snapshot.pendingTwoFactor && snapshot.twoFactorMethods.isNotEmpty() &&
                twoFactorMethod !in snapshot.twoFactorMethods
            ) {
                twoFactorMethod = snapshot.twoFactorMethods.first()
            }
        }
        if (nextOutfit != outfit) {
            outfit = nextOutfit
            changed = true
        }
        if (registry != wheelRegistry) {
            wheelRegistry = registry
            changed = true
        }
        return changed
    }

    fun updateSettings(next: VrcPanelSettings): Boolean {
        if (next == settings) return false
        settings = next
        applyDraft(next)
        return true
    }

    fun clearCredentials() {
        password = ""
        twoFactorCode = ""
    }

    fun setMessage(next: String?) {
        message = next
    }

    fun buildSettingsFromDraft(): VrcPanelSettings = settings.copy(
        runtimeMode = runtimeMode,
        wheelEnabled = wheelEnabled,
        autoReplayPreset = autoReplayPreset,
        oscHost = oscHost.trim().ifBlank { "127.0.0.1" },
        oscPort = oscPort.toIntOrNull()?.coerceIn(1, 65535) ?: 9000,
        oscListenPort = oscListenPort.toIntOrNull()?.coerceIn(1, 65535) ?: 9001,
        proxyHost = proxyHost.trim().ifBlank { "127.0.0.1" },
        proxyPort = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 0,
        oscRoutes = oscRoutes.map { route ->
            route.copy(
                name = route.name.trim(),
                addressPrefix = route.addressPrefix.trim(),
                host = route.host.trim().ifBlank { "127.0.0.1" },
                port = route.port.coerceIn(1, 65535),
            )
        },
    )

    private fun applyDraft(next: VrcPanelSettings) {
        runtimeMode = next.runtimeMode
        wheelEnabled = next.wheelEnabled
        autoReplayPreset = next.autoReplayPreset
        oscHost = next.oscHost
        oscPort = next.oscPort.toString()
        oscListenPort = next.oscListenPort.toString()
        proxyHost = next.proxyHost
        proxyPort = if (next.proxyPort > 0) next.proxyPort.toString() else ""
        oscRoutes = next.oscRoutes
        nextRouteId = (next.oscRoutes.mapNotNull { it.id.removePrefix("route-").toIntOrNull() }.maxOrNull() ?: 0) + 1
    }

    private fun setDraft(block: () -> Unit) {
        block()
        message = null
        onInvalidate()
    }

    private fun setField(block: () -> Unit) {
        block()
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight),
            spacing = 0f,
        ) {
            scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrc-panel.desktop") {
                column(
                    modifier = Modifier().fillMaxWidth().padding(MicaStyle.space20),
                    spacing = MicaStyle.space12,
                ) {
                    header(runtime, colors)
                    statusSection(runtime, colors)
                    loginSection(runtime, colors)
                    outfitSection(runtime, colors)
                    settingsSection(runtime, colors)
                    spacer(modifier = Modifier().height(MicaStyle.space12))
                }
            }
        }
    }

    private fun UiScope.header(runtime: UiRuntime, colors: VrcColorScheme) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
            column(modifier = Modifier().weight(1f), spacing = 2f) {
                text(
                    "VRC Panel",
                    fontSize = 24f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                text(
                    "好友位置悬浮面板与模型换装预设 · 桌面控制面板",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
            badge(
                label = if (snapshot.running) "运行中" else "未运行",
                tone = if (snapshot.running) UiTone.Success else UiTone.Neutral,
            )
            button(
                id = "vrc-panel.console",
                label = "打开终端",
                kind = ButtonKind.Secondary,
                onClick = { onAction("console", "") },
            )
        }
    }

    private fun UiScope.statusSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("运行状态", colors)
            statusLine(colors, "插件", if (snapshot.running) "运行中" else "未运行", snapshot.running)
            statusLine(
                colors,
                "悬浮窗口",
                when {
                    snapshot.overlayConnected && snapshot.runtimeMode == "desktop" ->
                        "桌面调试模拟器已连接（ovr-mock）"
                    snapshot.overlayConnected -> "SteamVR 悬浮窗已连接"
                    snapshot.overlayError.isNotBlank() -> "未连接：${snapshot.overlayError}"
                    else -> "未连接"
                },
                snapshot.overlayConnected,
            )
            statusLine(
                colors,
                "VRChat 账号",
                when {
                    snapshot.loggedIn && snapshot.accountName.isNotBlank() -> "已登录：${snapshot.accountName}"
                    snapshot.loggedIn -> "已登录：${snapshot.accountId}"
                    snapshot.pendingTwoFactor -> "等待两步验证，请在下方完成验证"
                    else -> "未登录"
                },
                snapshot.loggedIn,
            )
            statusLine(
                colors,
                "实时通道",
                if (snapshot.pipelineConnected) "已连接实时事件" else "未连接",
                snapshot.pipelineConnected,
            )
            statusLine(
                colors,
                "好友位置",
                "在线 ${snapshot.friendsOnline} 位 · ${snapshot.instanceCount} 个实例",
                snapshot.friendsOnline > 0,
            )
            statusLine(
                colors,
                "OSC",
                snapshot.oscNote.ifBlank { if (snapshot.oscConnected) "监听中" else "未启动" },
                snapshot.oscConnected,
            )
            val notice = message
                ?: snapshot.lastError.takeIf { it.isNotBlank() }
                ?: snapshot.note.takeIf { it.isNotBlank() }
                ?: ""
            if (notice.isNotBlank()) {
                val error = !message.isNullOrBlank() || snapshot.lastError.isNotBlank()
                text(
                    notice,
                    fontSize = MicaStyle.fontSizeCaption,
                    color = if (error) colors.danger else colors.textSecondary,
                    modifier = Modifier().fillMaxWidth(),
                )
            }
            if (snapshot.sessionSaved) {
                text(
                    "会话 Cookie 已用 DPAPI 加密保存（不会写入日志）",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
    }

    private fun UiScope.statusLine(colors: VrcColorScheme, label: String, value: String, ok: Boolean) {
        row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            text(
                label,
                fontSize = 13f,
                color = colors.textSecondary,
                modifier = Modifier().weight(0.26f),
            )
            text(
                value,
                fontSize = 13f,
                color = if (ok) colors.accent else colors.textPrimary,
                modifier = Modifier().weight(0.74f),
            )
        }
    }

    private fun UiScope.loginSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("VRChat 登录", colors)
            if (snapshot.loggedIn) {
                text(
                    "当前账号：${snapshot.accountName.ifBlank { snapshot.accountId }}",
                    fontSize = 14f,
                    color = colors.textPrimary,
                )
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    button(
                        id = "vrc-panel.refresh",
                        label = if (snapshot.friendsOnline > 0) "刷新好友位置" else "加载在线好友",
                        kind = ButtonKind.Secondary,
                        enabled = !busy,
                        leadingGlyph = "refresh",
                        onClick = { onAction("refresh", "") },
                    )
                    button(
                        id = "vrc-panel.logout",
                        label = "退出登录",
                        kind = ButtonKind.Ghost,
                        enabled = !busy,
                        onClick = { onAction("logout", "") },
                    )
                }
            } else if (snapshot.pendingTwoFactor) {
                text(
                    "账号需要两步验证，请选择方式并输入验证码：",
                    fontSize = 13f,
                    color = colors.textSecondary,
                )
                val methods = snapshot.twoFactorMethods.ifEmpty { listOf("totp", "otp", "emailOtp") }
                segmentedControl(
                    id = "vrc-panel.2fa.method",
                    options = methods.map { ChoiceItem(it, twoFactorLabel(it)) },
                    selected = twoFactorMethod,
                    modifier = Modifier().fillMaxWidth(),
                    onSelect = { method ->
                        twoFactorMethod = method
                        onInvalidate()
                    },
                )
                row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8, verticalCenter = true) {
                    textField(
                        id = "vrc-panel.2fa.code",
                        value = twoFactorCode,
                        label = when (twoFactorMethod) {
                            "totp", "emailOtp" -> "6 位数字验证码"
                            "otp" -> "8 位备份恢复码"
                            else -> "验证码"
                        },
                        modifier = Modifier().weight(1f),
                        onChange = { twoFactorCode = it },
                        onSubmit = { if (twoFactorCode.isNotBlank() && !busy) onAction("verify", "") },
                    )
                    button(
                        id = "vrc-panel.2fa.verify",
                        label = "验证",
                        enabled = !busy && twoFactorCode.isNotBlank(),
                        onClick = { onAction("verify", "") },
                    )
                }
            } else {
                textField(
                    id = "vrc-panel.login.username",
                    value = username,
                    label = "邮箱 / 用户名",
                    modifier = Modifier().fillMaxWidth(),
                    onChange = { username = it },
                )
                textField(
                    id = "vrc-panel.login.password",
                    value = password,
                    label = "密码",
                    password = true,
                    modifier = Modifier().fillMaxWidth(),
                    onChange = { password = it },
                    onSubmit = { if (username.isNotBlank() && password.isNotBlank() && !busy) onAction("login", "") },
                )
                button(
                    id = "vrc-panel.login.submit",
                    label = "登录 VRChat",
                    enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                    onClick = { onAction("login", "") },
                )
                text(
                    "账号密码仅用于换取临时会话，不会保存到配置或日志；会话 Cookie 用 Windows DPAPI 加密后存放在插件数据目录。",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
    }

    private fun UiScope.outfitSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("模型与换装（OSC）", colors)
            val modelText = if (outfit.avatarId.isBlank()) {
                "尚未检测到当前模型"
            } else {
                "${outfit.avatarName.ifBlank { outfit.avatarId }}（${outfit.avatarId}）"
            }
            text("当前模型：$modelText", fontSize = 13f, color = colors.textPrimary)
            text(
                "模型参数 ${outfit.parameters.size} 个 · 已收到回显 ${outfit.oscEchoCount} 条",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            if (outfit.hint.isNotBlank()) {
                text(outfit.hint, fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
            }
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8, verticalCenter = true) {
                textField(
                    id = "vrc-panel.preset.name",
                    value = presetName,
                    label = "预设名称（留空自动命名）",
                    modifier = Modifier().weight(1f),
                    onChange = { presetName = it },
                    onSubmit = { if (!busy) onAction("save-preset", presetName) },
                )
                button(
                    id = "vrc-panel.preset.save",
                    label = "保存当前穿着",
                    enabled = !busy,
                    leadingGlyph = "add",
                    onClick = { onAction("save-preset", presetName) },
                )
            }
            if (outfit.parameters.isNotEmpty()) {
                text("参数回显（前 12 项）：", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
                for (param in outfit.parameters.take(12)) {
                    text(
                        "${param.name}（${param.type}）= ${param.value.ifBlank { "—" }}",
                        fontSize = MicaStyle.fontSizeCaption,
                        color = colors.textPrimary,
                    )
                }
            }
            if (outfit.presets.isEmpty()) {
                text(
                    "暂无预设：在游戏内调整好穿着后点击「保存当前穿着」。",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            } else {
                for (preset in outfit.presets) {
                    row(
                        modifier = Modifier()
                            .fillMaxWidth()
                            .background(colors.surfaceAlt, MicaStyle.radiusControl)
                            .padding(MicaStyle.space12),
                        spacing = MicaStyle.space8,
                        verticalCenter = true,
                    ) {
                        column(modifier = Modifier().weight(1f), spacing = 2f) {
                            text(
                                preset.name + if (preset.lastUsed) " · 上次使用" else "",
                                fontSize = 14f,
                                color = colors.textPrimary,
                                singleLine = true,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            text(
                                "${preset.params.size} 个参数",
                                fontSize = MicaStyle.fontSizeCaption,
                                color = colors.textSecondary,
                            )
                        }
                        button(
                            id = "vrc-panel.preset.apply.${preset.id}",
                            label = "应用",
                            kind = ButtonKind.Secondary,
                            enabled = !busy,
                            onClick = { onAction("apply-preset", preset.id) },
                        )
                        button(
                            id = "vrc-panel.preset.delete.${preset.id}",
                            label = "删除",
                            kind = ButtonKind.Ghost,
                            enabled = !busy,
                            onClick = { onAction("delete-preset", preset.id) },
                        )
                    }
                }
            }
        }
    }

    private fun UiScope.settingsSection(runtime: UiRuntime, colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("运行与轮盘", colors)
            text("运行模式", fontSize = 12f, color = colors.textSecondary)
            segmentedControl(
                id = "vrc-panel.settings.runtimeMode",
                options = listOf(
                    ChoiceItem("vr", "VR 模式（SteamVR）"),
                    ChoiceItem("desktop", "桌面调试模式（ovr-mock）"),
                ),
                selected = runtimeMode,
                modifier = Modifier().fillMaxWidth(),
                onSelect = { setDraft { runtimeMode = it } },
            )
            text(
                if (runtimeMode == "desktop") {
                    "桌面调试模式由开发用 ovr-mock-plugin 提供 mock OpenVR 运行时与预览窗口；发行 exe 不含该插件。"
                } else {
                    "VR 模式使用真实 SteamVR 的 openvr_api.dll；SteamVR 未启动或头显未连接时会显示错误，不会回退桌面窗口。"
                },
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            switch(
                id = "vrc-panel.settings.wheelEnabled",
                label = "启用左 X 径向轮盘（按住展开，移动手柄选择，松开确认）",
                checked = wheelEnabled,
                modifier = Modifier().fillMaxWidth(),
                onChange = { enabled -> setDraft { wheelEnabled = enabled } },
            )
            switch(
                id = "vrc-panel.settings.autoReplayPreset",
                label = "切换模型后自动重放上次使用的预设",
                checked = autoReplayPreset,
                modifier = Modifier().fillMaxWidth(),
                onChange = { enabled -> setDraft { autoReplayPreset = enabled } },
            )
            if (wheelRegistry.isNotEmpty()) {
                val visibleCount = wheelRegistry.count { it.defaultVisible }
                text(
                    "系统轮盘注册项 ${wheelRegistry.size} 个（默认显示 $visibleCount 个）",
                    fontSize = MicaStyle.fontSizeCaption,
                    color = colors.textSecondary,
                )
            }
        }
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            sectionTitle("OSC / 转发路由 / 代理", colors)
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                textField(
                    id = "vrc-panel.settings.oscHost",
                    value = oscHost,
                    label = "OSC 主机",
                    modifier = Modifier().weight(1f),
                    onChange = { setField { oscHost = it } },
                )
                textField(
                    id = "vrc-panel.settings.oscPort",
                    value = oscPort,
                    label = "OSC 端口",
                    numericOnly = true,
                    keyboardType = KeyboardType.Numeric,
                    maxLength = 5,
                    modifier = Modifier().weight(1f),
                    onChange = { setField { oscPort = it.filter(Char::isDigit) } },
                )
                textField(
                    id = "vrc-panel.settings.oscListenPort",
                    value = oscListenPort,
                    label = "出站监听端口",
                    numericOnly = true,
                    keyboardType = KeyboardType.Numeric,
                    maxLength = 5,
                    modifier = Modifier().weight(1f),
                    onChange = { setField { oscListenPort = it.filter(Char::isDigit) } },
                )
            }
            text(
                "OSC 转发路由表（在 VRChat 主目标之外复制消息到外部进程）",
                fontSize = 12f,
                color = colors.textSecondary,
            )
            if (oscRoutes.isEmpty()) {
                text("暂无路由", fontSize = MicaStyle.fontSizeCaption, color = colors.textSecondary)
            }
            for (route in oscRoutes) {
                column(
                    modifier = Modifier()
                        .fillMaxWidth()
                        .background(colors.surfaceAlt.withAlpha(0.6f), MicaStyle.radiusControl)
                        .padding(MicaStyle.space8),
                    spacing = 6f,
                ) {
                    row(modifier = Modifier().fillMaxWidth(), spacing = 6f) {
                        textField(
                            id = "vrc-panel.route.${route.id}.name",
                            value = route.name,
                            label = "名称",
                            modifier = Modifier().weight(1.0f),
                            onChange = { value -> updateRoute(route.id) { it.copy(name = value) } },
                        )
                        textField(
                            id = "vrc-panel.route.${route.id}.prefix",
                            value = route.addressPrefix,
                            label = "地址前缀（空=全部）",
                            modifier = Modifier().weight(1.3f),
                            onChange = { value -> updateRoute(route.id) { it.copy(addressPrefix = value) } },
                        )
                        textField(
                            id = "vrc-panel.route.${route.id}.host",
                            value = route.host,
                            label = "主机",
                            modifier = Modifier().weight(1.2f),
                            onChange = { value -> updateRoute(route.id) { it.copy(host = value) } },
                        )
                        textField(
                            id = "vrc-panel.route.${route.id}.port",
                            value = route.port.toString(),
                            label = "端口",
                            numericOnly = true,
                            keyboardType = KeyboardType.Numeric,
                            maxLength = 5,
                            modifier = Modifier().weight(0.7f),
                            onChange = { value ->
                                value.filter(Char::isDigit).toIntOrNull()?.let { port ->
                                    updateRoute(route.id) { it.copy(port = port) }
                                }
                            },
                        )
                    }
                    row(
                        modifier = Modifier().fillMaxWidth(),
                        spacing = MicaStyle.space8,
                        verticalCenter = true,
                    ) {
                        val outbound = route.direction.equals("outbound", ignoreCase = true)
                        segmentedControl(
                            id = "vrc-panel.route.${route.id}.direction",
                            options = listOf(
                                ChoiceItem("outbound", "出站转发", glyph = "upload"),
                                ChoiceItem("inbound", "入站转发", glyph = "download"),
                            ),
                            selected = if (outbound) "outbound" else "inbound",
                            modifier = Modifier().weight(1f),
                            onSelect = { direction ->
                                updateRoute(route.id) { it.copy(direction = direction) }
                            },
                        )
                        switch(
                            id = "vrc-panel.route.${route.id}.enabled",
                            label = "启用",
                            checked = route.enabled,
                            modifier = Modifier().width(120f),
                            onChange = { checked -> updateRoute(route.id) { it.copy(enabled = checked) } },
                        )
                        button(
                            id = "vrc-panel.route.${route.id}.delete",
                            label = "删除",
                            kind = ButtonKind.Ghost,
                            onClick = {
                                setDraft { oscRoutes = oscRoutes.filterNot { it.id == route.id } }
                            },
                        )
                    }
                }
            }
            button(
                id = "vrc-panel.route.add",
                label = "添加 OSC 路由",
                kind = ButtonKind.Secondary,
                leadingGlyph = "add",
                onClick = {
                    setDraft {
                        val index = nextRouteId
                        nextRouteId += 1
                        oscRoutes = oscRoutes + VrcPanelOscRoute(id = "route-$index", name = "路由 $index")
                    }
                },
            )
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                textField(
                    id = "vrc-panel.settings.proxyHost",
                    value = proxyHost,
                    label = "系统代理主机",
                    modifier = Modifier().weight(1f),
                    onChange = { setField { proxyHost = it } },
                )
                textField(
                    id = "vrc-panel.settings.proxyPort",
                    value = proxyPort,
                    label = "代理端口（留空直连）",
                    numericOnly = true,
                    keyboardType = KeyboardType.Numeric,
                    maxLength = 5,
                    modifier = Modifier().weight(1f),
                    onChange = { setField { proxyPort = it.filter(Char::isDigit) } },
                )
            }
            text(
                "本机默认使用 IPv4 系统代理；代理端口留空则直连（IPv6 不保证可连 VRChat）。",
                fontSize = MicaStyle.fontSizeCaption,
                color = colors.textSecondary,
            )
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                button(
                    id = "vrc-panel.settings.save",
                    label = "保存设置",
                    enabled = !busy,
                    onClick = { onAction("save-settings", "") },
                )
                button(
                    id = "vrc-panel.settings.reset",
                    label = "还原",
                    kind = ButtonKind.Secondary,
                    onClick = {
                        applyDraft(settings)
                        message = null
                        onInvalidate()
                    },
                )
            }
        }
    }

    private fun updateRoute(id: String, transform: (VrcPanelOscRoute) -> VrcPanelOscRoute) {
        oscRoutes = oscRoutes.map { if (it.id == id) transform(it) else it }
    }

    private fun UiScope.sectionTitle(title: String, colors: VrcColorScheme) {
        text(title, fontSize = 15f, weight = MicaStyle.weightSemiBold, color = colors.textPrimary)
        divider()
    }

    private fun twoFactorLabel(method: String): String = when (method) {
        "totp" -> "验证器 App"
        "otp" -> "备份恢复码"
        "emailOtp" -> "邮箱验证码"
        else -> method
    }
}

/** 插件页面主题：沿用 VrcTheme 云母配色，但把阴影改为低透明度中性色，避免桌面后端分层阴影发蓝发亮。 */
internal fun vrcPanelXrTheme(): VrcTheme = VrcTheme(
    colors = VrcColorSchemePresets.default.copy(shadow = UiColor.opaque(0x000000).withAlpha(0.08f)),
)
