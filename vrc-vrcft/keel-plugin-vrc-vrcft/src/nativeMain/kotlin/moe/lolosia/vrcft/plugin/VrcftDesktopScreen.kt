package moe.lolosia.vrcft.plugin

import kotlin.math.roundToInt
import moe.lolosia.keelxr.ui.runtime.ButtonKind
import moe.lolosia.keelxr.ui.runtime.ChoiceItem
import moe.lolosia.keelxr.ui.runtime.ContentAlignment
import moe.lolosia.keelxr.ui.graphics.UiColor
import moe.lolosia.keelxr.ui.runtime.HorizontalAlignment
import moe.lolosia.keelxr.ui.runtime.ImageFit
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
import moe.lolosia.vrcft.model.VrcftModuleStatus
import moe.lolosia.vrcft.model.VrcftRegistryModule
import moe.lolosia.vrcft.model.VrcftSnapshot

/**
 * VRCFT 桌面主页面（keel-xr-ui）：沿用原 Compose 页面的左侧图标导航 + 四页结构
 * （主页 / 输出 / 官方模块库 / 追踪设置），主题跟随 VrcTheme。
 * 模块图片经 keel-xr-ui Image 节点（base64 → keel-image 解码）绘制。
 */
class VrcftDesktopScreen(
    private val onAction: (String, String) -> Unit,
    private val onInvalidate: () -> Unit,
) : UiScreen {

    var snapshot: VrcftSnapshot = VrcftSnapshot()
    var enabled: Boolean = false
    var busy: Boolean = false
    var message: String? = null
    var copyStatus: String = ""
    var selectedModuleId: String = ""
    var page: String = "home"
    private var dismissedModules: Boolean = false
    private var enabledTouched: Boolean = false

    fun updateSnapshot(next: VrcftSnapshot): Boolean {
        if (next == snapshot) return false
        snapshot = next
        return true
    }

    fun syncSettings(value: Boolean, force: Boolean = false): Boolean {
        if (!force && enabledTouched) return false
        if (enabled == value) return false
        enabled = value
        return true
    }

    fun markSettingsSaved() {
        enabledTouched = false
    }

    fun setMessage(next: String?) {
        message = next
    }

    fun setCopyStatus(next: String) {
        copyStatus = next
    }

    override fun build(ui: UiScope, runtime: UiRuntime) {
        val colors = runtime.theme.colors
        ui.column(
            modifier = Modifier().fillMaxWidth().height(runtime.viewportHeight).padding(MicaStyle.space16),
            spacing = MicaStyle.space12,
        ) {
            row(modifier = Modifier().fillMaxWidth().weight(1f), spacing = MicaStyle.space12) {
                navigationRail(
                    id = "vrcft.nav",
                    items = NAV_ITEMS,
                    selected = page,
                    onSelect = { next ->
                        if (page != next) {
                            page = next
                            onInvalidate()
                        }
                    },
                )
                column(modifier = Modifier().weight(1f).fillMaxHeight(), spacing = MicaStyle.space8) {
                    row(
                        modifier = Modifier().fillMaxWidth(),
                        spacing = MicaStyle.space8,
                        verticalCenter = true,
                    ) {
                        text(
                            pageLabel(page),
                            fontSize = 26f,
                            weight = MicaStyle.weightSemiBold,
                            color = colors.inkStrong,
                            modifier = Modifier().weight(1f),
                        )
                    }
                    when (page) {
                        "output" -> outputPage(runtime, colors)
                        "modules" -> modulesPage(runtime, colors)
                        "settings" -> settingsPage(runtime, colors)
                        else -> homePage(runtime, colors)
                    }
                }
            }
        }
    }

    private fun pageLabel(id: String): String = NAV_ITEMS.firstOrNull { it.id == id }?.label ?: "主页"

    // ---- 主页 ----

    private fun UiScope.homePage(runtime: UiRuntime, colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcft.home") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space12) {
                if (snapshot.provisioning) {
                    card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                        text(
                            "正在准备 .NET 运行时",
                            fontSize = 16f,
                            weight = MicaStyle.weightSemiBold,
                            color = colors.textPrimary,
                        )
                        progress(
                            value = if (snapshot.provisioningProgress >= 0) snapshot.provisioningProgress / 100f else 0f,
                            label = snapshot.provisioningMessage.ifBlank { "下载/安装 .NET 运行时…" },
                            indeterminate = snapshot.provisioningProgress < 0,
                            tone = UiTone.Info,
                            modifier = Modifier().fillMaxWidth(),
                        )
                    }
                }
                for (module in snapshot.modules) {
                    moduleCard(runtime, colors, module)
                }
                if (snapshot.lastError.isNotBlank()) {
                    warningCard(colors, "运行错误", snapshot.lastError)
                }
                if (!snapshot.enabled) {
                    warningCard(
                        colors = colors,
                        title = "未启用内嵌 VRCFT",
                        description = "到设置页启用并保存后开始追踪与表情转发。",
                        actionText = "前往设置",
                        actionKey = "vrcft.home.link.settings",
                        onAction = {
                            page = "settings"
                            onInvalidate()
                        },
                    )
                } else if (snapshot.runtimeRunning && snapshot.hostStatusReady &&
                    snapshot.modules.isEmpty() && !dismissedModules
                ) {
                    warningCard(
                        colors = colors,
                        title = "没有安装模块",
                        description = "您似乎没有安装任何模块。",
                        actionText = "从官方模块库安装",
                        actionKey = "vrcft.home.link.modules",
                        onAction = {
                            page = "modules"
                            onInvalidate()
                        },
                        showDismiss = true,
                        onDismiss = {
                            dismissedModules = true
                            onInvalidate()
                        },
                    )
                }
                oscStatusCard(colors)
                avatarStatusCard(colors)
            }
        }
    }

    private fun UiScope.moduleCard(
        runtime: UiRuntime,
        colors: VrcColorScheme,
        module: VrcftModuleStatus,
    ) {
        val active = snapshot.runtimeRunning && module.active
        val exactImage = snapshot.moduleImages[module.name]
        val singleModuleImage = exactImage == null && snapshot.modules.size == 1 && snapshot.moduleImages.size == 1
        val imageBase64 = exactImage ?: if (singleModuleImage) snapshot.moduleImages.values.first() else null
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                if (!imageBase64.isNullOrBlank()) {
                    imageBase64(
                        base64 = imageBase64,
                        modifier = Modifier().width(220f).height(140f),
                        contentScale = ImageFit.Cover,
                        cornerRadius = MicaStyle.radiusControl,
                        placeholderBackground = colors.surfaceAlt,
                        placeholderIcon = "image",
                        key = "vrcft.module.image.${module.name}",
                    )
                } else {
                    box(
                        modifier = Modifier()
                            .width(64f)
                            .height(64f)
                            .background(colors.surfaceAlt, MicaStyle.radiusControl),
                        contentAlignment = ContentAlignment.Center,
                    ) {
                        icon(name = "user", size = 40f, color = colors.textSecondary)
                    }
                }
                column(modifier = Modifier().weight(1f), spacing = 4f) {
                    text(
                        module.name.ifBlank { "未命名模块" },
                        fontSize = 20f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    val caps = trackingCapabilities()
                    if (caps.isEmpty()) {
                        text(
                            if (snapshot.runtimeRunning) "等待追踪数据" else "未运行",
                            fontSize = 13f,
                            color = colors.textSecondary,
                        )
                    } else {
                        for (caption in caps) {
                            text(caption, fontSize = 13f, color = colors.textSecondary)
                        }
                    }
                }
                // 模块启停由 VRCFT 宿主决定，界面只展示只读状态；不用禁用开关（桌面后端禁用态不画滑钮）
                badge(
                    label = if (active) "追踪中" else "未激活",
                    tone = if (active) UiTone.Success else UiTone.Neutral,
                )
            }
        }
    }

    private fun trackingCapabilities(): List<String> {
        if (!snapshot.runtimeRunning || !snapshot.trackingActive) return emptyList()
        return buildList {
            if (snapshot.eyeTrackingActive) add("眼追已激活")
            if (snapshot.faceTrackingActive) add("面捕已激活")
            if (isEmpty()) add("追踪已激活")
        }
    }

    private fun UiScope.warningCard(
        colors: VrcColorScheme,
        title: String,
        description: String,
        actionText: String = "",
        actionKey: String = "",
        onAction: (() -> Unit)? = null,
        showDismiss: Boolean = false,
        onDismiss: (() -> Unit)? = null,
    ) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space4) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12) {
                icon(name = "warning", size = 22f, color = colors.warning)
                column(modifier = Modifier().weight(1f), spacing = 4f) {
                    text(
                        title,
                        fontSize = 17f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    if (description.isNotBlank()) {
                        text(description, fontSize = 14f, color = colors.textSecondary)
                    }
                    if (actionText.isNotBlank() && onAction != null) {
                        link(
                            text = actionText,
                            key = actionKey.ifBlank { "vrcft.warning.link.${title.take(8)}" },
                            fontSize = 14f,
                            onClick = onAction,
                        )
                    }
                }
                if (showDismiss && onDismiss != null) {
                    button(
                        id = "vrcft.warning.dismiss",
                        label = "忽略",
                        kind = ButtonKind.Ghost,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }

    private fun UiScope.oscStatusCard(colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                icon(name = "globe", size = 22f, color = colors.textPrimary)
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        "OSC 状态",
                        fontSize = 15f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    text(
                        if (snapshot.listening) "监听端口：${snapshot.listenPort}" else "监听未启动",
                        fontSize = 13f,
                        color = colors.textSecondary,
                    )
                    text(
                        "发送端口：" + if (snapshot.panelAvailable) "9000（VRChat）" else "—",
                        fontSize = 13f,
                        color = colors.textSecondary,
                    )
                }
                column(spacing = 2f, horizontalAlignment = HorizontalAlignment.End) {
                    text(
                        "数据包 ${snapshot.packetsReceived}",
                        fontSize = 13f,
                        color = colors.textSecondary,
                    )
                    text(
                        "已转发 ${snapshot.parametersForwarded}",
                        fontSize = 13f,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }

    private fun UiScope.avatarStatusCard(colors: VrcColorScheme) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                icon(name = "user", size = 22f, color = colors.textPrimary)
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        "模型状态",
                        fontSize = 15f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    text(
                        when {
                            snapshot.avatarId.isNotBlank() -> snapshot.avatarId
                            snapshot.panelAvailable -> "等待模型加载..."
                            else -> "VRC Panel 不可用"
                        },
                        fontSize = 13f,
                        color = colors.textSecondary,
                        singleLine = true,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                text(
                    "${snapshot.parameterCount} 参数",
                    fontSize = 13f,
                    color = colors.textSecondary,
                )
            }
        }
    }

    // ---- 输出 ----

    private fun UiScope.outputPage(runtime: UiRuntime, colors: VrcColorScheme) {
        val logs = snapshot.logs
        card(modifier = Modifier().fillMaxWidth(), spacing = 0f) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                button(
                    id = "vrcft.output.copy",
                    label = "复制日志",
                    kind = ButtonKind.Secondary,
                    leadingGlyph = "copy",
                    onClick = { onAction("copy-logs", "") },
                )
                text(
                    copyStatus.ifBlank { "共 ${logs.size} 行" },
                    fontSize = 13f,
                    color = colors.textSecondary,
                )
            }
        }
        card(modifier = Modifier().fillMaxWidth().weight(1f), spacing = 4f) {
            if (logs.isEmpty()) {
                text("暂无日志", fontSize = 13f, color = colors.textSecondary)
            } else {
                scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcft.logs") {
                    column(modifier = Modifier().fillMaxWidth(), spacing = 2f) {
                        for (line in logs) {
                            text(
                                line,
                                fontSize = 12f,
                                color = colors.textSecondary,
                                monospace = true,
                                modifier = Modifier().fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- 官方模块库 ----

    private fun UiScope.modulesPage(runtime: UiRuntime, colors: VrcColorScheme) {
        val registry = snapshot.registry
        val selected = registry.modules.firstOrNull { it.moduleId == selectedModuleId }
            ?: registry.modules.firstOrNull()
        card(modifier = Modifier().fillMaxWidth(), spacing = 0f) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        "从官方模块库在线浏览、安装与管理追踪模块；桌面端也可把 .zip 拖入窗口安装",
                        fontSize = 13f,
                        color = colors.textSecondary,
                    )
                    if (registry.message.isNotBlank()) {
                        text(registry.message, fontSize = 12f, color = colors.accent)
                    }
                    message?.takeIf { it.isNotBlank() }?.let { notice ->
                        text(notice, fontSize = 12f, color = colors.danger)
                    }
                }
                button(
                    id = "vrcft.registry.refresh",
                    label = "刷新",
                    kind = ButtonKind.Secondary,
                    leadingGlyph = "refresh",
                    onClick = { onAction("module-action", "refresh") },
                )
            }
        }
        card(modifier = Modifier().fillMaxWidth().weight(1f), spacing = 0f) {
            row(modifier = Modifier().fillMaxWidth().weight(1f), spacing = MicaStyle.space12) {
                column(modifier = Modifier().width(300f).fillMaxHeight(), spacing = 4f) {
                    text(
                        "官方模块库",
                        fontSize = 14f,
                        weight = MicaStyle.weightSemiBold,
                        color = colors.textPrimary,
                    )
                    if (registry.error.isNotBlank()) {
                        text(registry.error, fontSize = 12f, color = colors.danger)
                    }
                    if (registry.modules.isEmpty()) {
                        text(
                            if (registry.loading) "正在加载模块列表…" else "暂无模块",
                            fontSize = 13f,
                            color = colors.textSecondary,
                        )
                    } else {
                        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcft.registry.list") {
                            column(modifier = Modifier().fillMaxWidth(), spacing = 4f) {
                                for (module in registry.modules) {
                                    listItem(
                                        id = "vrcft.registry.item.${module.moduleId}",
                                        title = module.moduleName.ifBlank { "未命名模块" },
                                        subtitle = "${module.authorName.ifBlank { "未知作者" }} · ${stateLabel(module)}",
                                        selected = module.moduleId == selected?.moduleId,
                                        modifier = Modifier().fillMaxWidth(),
                                        onClick = {
                                            selectedModuleId = module.moduleId
                                            onInvalidate()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                box(modifier = Modifier().width(1f).fillMaxHeight().background(colors.outline)) {}
                if (selected == null) {
                    box(
                        modifier = Modifier().weight(1f).fillMaxHeight(),
                        contentAlignment = ContentAlignment.Center,
                    ) {
                        text(
                            "从列表中选择一个项目。",
                            fontSize = 18f,
                            weight = MicaStyle.weightSemiBold,
                            color = colors.textSecondary,
                        )
                    }
                } else {
                    column(modifier = Modifier().weight(1f).fillMaxHeight()) {
                        moduleDetail(runtime, colors, selected)
                    }
                }
            }
        }
    }

    private fun UiScope.moduleDetail(runtime: UiRuntime, colors: VrcColorScheme, module: VrcftRegistryModule) {
        val local = module.local || module.moduleId.isBlank() || module.moduleId.all { it == '0' || it == '-' }
        val awaitingRestart = module.installationState == 3
        val buttonText = when {
            local -> "本地模块"
            awaitingRestart -> "请重启 VRCFT"
            module.installationState == 1 -> "卸载模块"
            module.installationState == 2 -> "更新模块"
            else -> "安装模块"
        }
        val buttonEnabled = !local && !awaitingRestart && module.moduleId.isNotBlank()
        scroll(
            modifier = Modifier().fillMaxWidth().weight(1f),
            key = "vrcft.registry.detail.${module.moduleId}",
        ) {
            column(
                modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12),
                spacing = MicaStyle.space8,
            ) {
                text(
                    module.moduleName.ifBlank { "未命名模块" },
                    fontSize = 22f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.inkStrong,
                )
                button(
                    id = "vrcft.registry.action",
                    label = buttonText,
                    enabled = buttonEnabled,
                    onClick = {
                        val verb = if (module.installationState == 1) "uninstall" else "install"
                        onAction("module-action", "$verb|${module.moduleId}")
                    },
                )
                divider()
                detailField(colors, "作者", module.authorName)
                detailField(colors, "版本", module.version)
                detailField(colors, "下载量", module.downloads.toString())
                text(
                    "评分",
                    fontSize = 14f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.textPrimary,
                )
                row(verticalCenter = true, spacing = MicaStyle.space8) {
                    rating(
                        id = "vrcft.registry.rating",
                        value = module.rating.roundToInt().coerceIn(0, 5),
                        max = 5,
                        readOnly = local || module.moduleId.isBlank(),
                        enabled = !local && module.moduleId.isNotBlank(),
                        onChange = { star ->
                            onAction("module-action", "rate|${module.moduleId}|$star")
                        },
                    )
                    text(
                        if (module.ratings > 0) {
                            "${module.rating.coerceIn(0f, 5f)} · ${module.ratings} 次评分"
                        } else {
                            "暂无评分"
                        },
                        fontSize = 12f,
                        color = colors.textSecondary,
                    )
                }
                if (module.modulePageUrl.isNotBlank()) {
                    link(
                        text = module.modulePageUrl,
                        key = "vrcft.registry.page.${module.moduleId}",
                        fontSize = 13f,
                        onClick = { onAction("open-url", module.modulePageUrl) },
                    )
                }
                detailField(colors, "上次更新", module.lastUpdated)
                detailField(colors, "描述", module.moduleDescription)
                detailField(colors, "使用说明", module.usageInstructions)
            }
        }
    }

    private fun UiScope.detailField(colors: VrcColorScheme, title: String, value: String) {
        text(
            title,
            fontSize = 13f,
            weight = MicaStyle.weightMedium,
            color = colors.textPrimary,
        )
        text(
            value.ifBlank { "—" },
            fontSize = 13f,
            color = colors.textSecondary,
            modifier = Modifier().fillMaxWidth(),
        )
    }

    private fun stateLabel(module: VrcftRegistryModule): String = when (module.installationState) {
        1 -> "已安装"
        2 -> "可更新"
        3 -> "等待重启"
        else -> "未安装"
    }

    // ---- 追踪设置 ----

    private fun UiScope.settingsPage(runtime: UiRuntime, colors: VrcColorScheme) {
        scroll(modifier = Modifier().fillMaxWidth().weight(1f), key = "vrcft.settings") {
            column(modifier = Modifier().fillMaxWidth().padding(MicaStyle.space12), spacing = MicaStyle.space8) {
                card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                        column(modifier = Modifier().weight(1f), spacing = 2f) {
                            text(
                                "启用内嵌 VRCFT 与表情转发",
                                fontSize = 14f,
                                weight = MicaStyle.weightSemiBold,
                                color = colors.textPrimary,
                            )
                            text(
                                "开关修改后立即生效；缺失 .NET 运行时自动下载安装后再启动，不弹出原生窗口，追踪模块沿用 %APPDATA%\\VRCFaceTracking",
                                fontSize = 12f,
                                color = colors.textSecondary,
                            )
                        }
                        switch(
                            id = "vrcft.settings.enabled",
                            label = "",
                            checked = enabled,
                            enabled = !busy,
                            onChange = { value ->
                                setEnabledDraft(value)
                                onAction("save-settings", "")
                            },
                        )
                    }
                    if (snapshot.provisioning) {
                        progress(
                            value = if (snapshot.provisioningProgress >= 0) snapshot.provisioningProgress / 100f else 0f,
                            label = snapshot.provisioningMessage.ifBlank { "正在准备 .NET 运行时…" },
                            indeterminate = snapshot.provisioningProgress < 0,
                            tone = UiTone.Info,
                            modifier = Modifier().fillMaxWidth(),
                        )
                    }
                    message?.takeIf { it.isNotBlank() }?.let { notice ->
                        text(notice, fontSize = 13f, color = colors.textSecondary)
                    }
                }
                settingsCard(
                    colors = colors,
                    title = "运行时",
                    description = "内嵌 VRCFT 由薄宿主加载官方 VRCFaceTracking.Core；不修改 LocalSettings.json，停止或禁用时通知宿主优雅退出",
                    trailing = snapshot.dotnetRuntime.ifBlank { "未检测到 .NET 运行时" },
                )
                settingsCard(
                    colors = colors,
                    title = "宿主与 OSC",
                    description = "VRCFT 宿主输出参数到插件监听端口，再由 VRC Panel 转发到 VRChat",
                    trailing = buildString {
                        append(if (snapshot.runtimeRunning) "PID ${snapshot.runtimePid}" else "未运行")
                        append(" · ")
                        append(if (snapshot.listening) "监听 ${snapshot.listenPort}" else "未监听")
                    },
                )
                card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space8) {
                    row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                        column(modifier = Modifier().weight(1f), spacing = 2f) {
                            text(
                                "调试终端",
                                fontSize = 14f,
                                weight = MicaStyle.weightMedium,
                                color = colors.textPrimary,
                            )
                            text(
                                "在 Keel 控制台查看 VRC VRCFT 的实时日志",
                                fontSize = 12f,
                                color = colors.textSecondary,
                            )
                        }
                        button(
                            id = "vrcft.settings.console",
                            label = "打开终端",
                            kind = ButtonKind.Secondary,
                            onClick = { onAction("open-console", "") },
                        )
                    }
                }
                text(
                    "关于",
                    fontSize = 14f,
                    weight = MicaStyle.weightSemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier().padding(MicaStyle.space4, 0f),
                )
                settingsCard(
                    colors = colors,
                    title = "VRCFaceTracking",
                    description = "薄宿主复用官方 VRCFaceTracking.Core 5.1.1.0 的追踪与 OSC 管线，界面由本插件提供",
                    trailing = "5.1.1.0",
                )
            }
        }
    }

    private fun UiScope.settingsCard(
        colors: VrcColorScheme,
        title: String,
        description: String,
        trailing: String,
    ) {
        card(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space4) {
            row(modifier = Modifier().fillMaxWidth(), spacing = MicaStyle.space12, verticalCenter = true) {
                icon(name = "settings", size = 20f, color = colors.textSecondary)
                column(modifier = Modifier().weight(1f), spacing = 2f) {
                    text(
                        title,
                        fontSize = 14f,
                        weight = MicaStyle.weightMedium,
                        color = colors.textPrimary,
                    )
                    if (description.isNotBlank()) {
                        text(description, fontSize = 12f, color = colors.textSecondary)
                    }
                }
                text(
                    trailing,
                    fontSize = 13f,
                    color = colors.textSecondary,
                    modifier = Modifier().width(220f),
                )
            }
        }
    }

    private fun setEnabledDraft(value: Boolean) {
        enabled = value
        // 开关本地先即时反馈，保存成功后由插件调用 markSettingsSaved 复位；失败则回滚
        enabledTouched = true
        onInvalidate()
    }

    companion object {
        private val NAV_ITEMS = listOf(
            ChoiceItem("home", "主页", glyph = "home"),
            ChoiceItem("output", "输出", glyph = "log"),
            ChoiceItem("modules", "官方模块库", glyph = "download"),
            ChoiceItem("settings", "追踪设置", glyph = "settings"),
        )
    }
}

/**
 * 插件页面主题：沿用 VrcTheme 云母配色，但把阴影改为低透明度中性色。
 * 桌面后端当前用多层半透明圆角矩形模拟阴影，云母预设的蓝调高透明度阴影会叠成明显的蓝色光晕。
 */
internal fun vrcftXrTheme(): VrcTheme = VrcTheme(
    colors = VrcColorSchemePresets.default.copy(shadow = UiColor.opaque(0x000000).withAlpha(0.08f)),
)
