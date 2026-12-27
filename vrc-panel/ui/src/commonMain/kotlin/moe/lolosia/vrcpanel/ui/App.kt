package moe.lolosia.vrcpanel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelOscRoute
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.port.VrcPanelPort

/** 桌面控制面板：登录与 2FA、运行状态、显示/OSC 设置与打开终端。 */
@Composable
fun App(port: VrcPanelPort) {
    var snapshot by remember { mutableStateOf(VrcPanelSnapshot()) }
    var settings by remember { mutableStateOf(VrcPanelSettings()) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var twoFactorCode by remember { mutableStateOf("") }
    var twoFactorMethod by remember { mutableStateOf("totp") }
    var outfit by remember { mutableStateOf(OutfitStateDto()) }
    var presetName by remember { mutableStateOf("") }

    var oscHost by remember { mutableStateOf("127.0.0.1") }
    var oscPort by remember { mutableStateOf("9000") }
    var proxyHost by remember { mutableStateOf("127.0.0.1") }
    var proxyPort by remember { mutableStateOf("7890") }
    var runtimeMode by remember { mutableStateOf("vr") }
    var overlayEnabled by remember { mutableStateOf(false) }
    var wheelEnabled by remember { mutableStateOf(true) }
    var dashboardView by remember { mutableStateOf("webview") }
    var wheelLayout by remember { mutableStateOf(listOf<String>()) }
    var wheelIcons by remember { mutableStateOf(mapOf<String, String>()) }
    var wheelBoundaryStrength by remember { mutableStateOf(8) }
    var wheelRegistry by remember { mutableStateOf(listOf<VrcPanelWheelRegistry.Item>()) }
    var overlayOffsetX by remember { mutableStateOf("0.0") }
    var overlayOffsetY by remember { mutableStateOf("-0.29") }
    var overlayDistance by remember { mutableStateOf("1.35") }
    var overlayScale by remember { mutableStateOf("1.0") }
    var overlayOpacity by remember { mutableStateOf("0.85") }
    var fontPath by remember { mutableStateOf("") }
    var routes by remember { mutableStateOf(listOf<VrcPanelOscRoute>()) }
    var nextRouteId by remember { mutableStateOf(1) }
    val scope = rememberCoroutineScope()

    fun applyForm(next: VrcPanelSettings) {
        oscHost = next.oscHost
        oscPort = next.oscPort.toString()
        proxyHost = next.proxyHost
        proxyPort = if (next.proxyPort > 0) next.proxyPort.toString() else ""
        runtimeMode = next.runtimeMode
        overlayEnabled = next.overlayEnabled
        wheelEnabled = next.wheelEnabled
        dashboardView = next.dashboardView
        wheelLayout = next.wheelLayout
        wheelIcons = next.wheelIcons
        wheelBoundaryStrength = next.wheelBoundaryStrength.coerceIn(1, 20)
        overlayOffsetX = next.overlayOffsetX.toString()
        overlayOffsetY = next.overlayOffsetY.toString()
        overlayDistance = next.overlayDistance.toString()
        overlayScale = next.overlayScale.toString()
        overlayOpacity = next.overlayOpacity.toString()
        fontPath = next.fontPath
        routes = next.oscRoutes
    }

    suspend fun refreshState() {
        runCatching { port.state() }
            .onSuccess { snapshot = it }
            .onFailure { message = it.message ?: "读取状态失败" }
        runCatching { port.outfitState() }
            .onSuccess { outfit = it }
    }

    LaunchedEffect(Unit) {
        runCatching { port.settings() }
            .onSuccess {
                settings = it
                applyForm(it)
            }
        runCatching { port.wheelRegistry() }
            .onSuccess { wheelRegistry = it.items }
        while (true) {
            refreshState()
            delay(1000)
        }
    }

    LaunchedEffect(snapshot.pendingTwoFactor, snapshot.twoFactorMethods) {
        if (snapshot.pendingTwoFactor && snapshot.twoFactorMethods.isNotEmpty() &&
            twoFactorMethod !in snapshot.twoFactorMethods
        ) {
            twoFactorMethod = snapshot.twoFactorMethods.first()
        }
    }

    fun runBusy(block: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            val error = runCatching { block() }
                .getOrElse { it.message ?: "操作失败" }
            message = error?.takeIf { it.isNotBlank() }
            refreshState()
            busy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "VRC Panel",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "好友位置悬浮面板与模型换装预设 · 桌面控制面板",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = { runBusy { port.openConsole() } },
            ) {
                Text("打开终端")
            }
        }
        Spacer(Modifier.height(16.dp))

        Section("运行状态") {
            StatusLine("插件", if (snapshot.running) "运行中" else "未运行", snapshot.running)
            StatusLine(
                label = "悬浮窗口",
                value = when {
                    snapshot.overlayConnected && snapshot.runtimeMode == "desktop" -> "桌面调试模拟器已连接（ovr-mock）"
                    snapshot.overlayConnected -> "SteamVR 悬浮窗已连接"
                    snapshot.overlayError.isNotBlank() -> "未连接：${snapshot.overlayError}"
                    else -> "未连接"
                },
                ok = snapshot.overlayConnected,
            )
            StatusLine(
                label = "VRChat 账号",
                value = when {
                    snapshot.loggedIn && snapshot.accountName.isNotBlank() -> "已登录：${snapshot.accountName}"
                    snapshot.loggedIn -> "已登录：${snapshot.accountId}"
                    snapshot.pendingTwoFactor -> "等待两步验证，请在下方完成验证"
                    else -> "未登录"
                },
                ok = snapshot.loggedIn,
            )
            StatusLine(
                label = "实时通道",
                value = if (snapshot.pipelineConnected) "已连接实时事件" else "未连接",
                ok = snapshot.pipelineConnected,
            )
            StatusLine(
                label = "好友位置",
                value = "在线 ${snapshot.friendsOnline} 位 · ${snapshot.instanceCount} 个实例",
                ok = snapshot.friendsOnline > 0,
            )
            StatusLine(
                label = "OSC",
                value = if (snapshot.oscNote.isNotBlank()) snapshot.oscNote else if (snapshot.oscConnected) "监听中" else "未启动",
                ok = snapshot.oscConnected,
            )
            val notice = message
                ?: snapshot.lastError.takeIf { it.isNotBlank() }
                ?: snapshot.note.takeIf { it.isNotBlank() }
                ?: ""
            if (notice.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = notice,
                    fontSize = 13.sp,
                    color = if (message != null || snapshot.lastError.isNotBlank()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (snapshot.sessionSaved) {
                Text(
                    text = "会话 Cookie 已用 DPAPI 加密保存（不会写入日志）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Section("VRChat 登录") {
            if (snapshot.loggedIn) {
                Text(
                    text = "当前账号：${snapshot.accountName.ifBlank { snapshot.accountId }}",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { runBusy { port.refresh() } },
                        enabled = !busy,
                    ) {
                        Text(if (snapshot.friendsOnline > 0) "刷新好友位置" else "加载在线好友")
                    }
                    OutlinedButton(
                        onClick = { runBusy { port.logout() } },
                        enabled = !busy,
                    ) {
                        Text("退出登录")
                    }
                }
            } else if (snapshot.pendingTwoFactor) {
                Text(
                    text = "账号需要两步验证，请选择方式并输入验证码：",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (method in snapshot.twoFactorMethods.ifEmpty { listOf("totp", "otp", "emailOtp") }) {
                        val label = twoFactorLabel(method)
                        if (twoFactorMethod == method) {
                            Button(onClick = { twoFactorMethod = method }) { Text(label) }
                        } else {
                            OutlinedButton(onClick = { twoFactorMethod = method }) { Text(label) }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = twoFactorCode,
                        onValueChange = { twoFactorCode = it },
                        label = {
                            Text(
                                when (twoFactorMethod) {
                                    "totp", "emailOtp" -> "6 位数字验证码"
                                    "otp" -> "8 位备份恢复码"
                                    else -> "验证码"
                                },
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            runBusy {
                                port.verifyTwoFactor(TwoFactorRequest(code = twoFactorCode, method = twoFactorMethod))
                                    .also { if (it == null) twoFactorCode = "" }
                            }
                        },
                        enabled = !busy && twoFactorCode.isNotBlank(),
                    ) {
                        Text("验证")
                    }
                }
            } else {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("邮箱 / 用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        runBusy {
                            port.login(LoginRequest(username = username.trim(), password = password))
                                .also { if (it == null) password = "" }
                        }
                    },
                    enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                ) {
                    Text("登录 VRChat")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "账号密码仅用于换取临时会话，不会保存到配置或日志；会话 Cookie 用 Windows DPAPI 加密后存放在插件数据目录。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Section("模型与换装（OSC）") {
            val modelText = if (outfit.avatarId.isBlank()) {
                "尚未检测到当前模型"
            } else {
                "${outfit.avatarName.ifBlank { outfit.avatarId }}（${outfit.avatarId}）"
            }
            Text(
                text = "当前模型：$modelText",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "模型参数 ${outfit.parameters.size} 个 · 已收到回显 ${outfit.oscEchoCount} 条",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (outfit.hint.isNotBlank()) {
                Text(
                    text = outfit.hint,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("预设名称（留空自动命名）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        runBusy {
                            port.savePreset(SavePresetRequest(presetName.trim()))
                                .also { if (it == null) presetName = "" }
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("保存当前穿着")
                }
            }
            if (outfit.parameters.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "参数回显（前 12 项）：",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (param in outfit.parameters.take(12)) {
                    Text(
                        text = "${param.name}（${param.type}）= ${param.value.ifBlank { "—" }}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (outfit.presets.isEmpty()) {
                Text(
                    text = "暂无预设：在游戏内调整好穿着后点击「保存当前穿着」。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (preset in outfit.presets) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.name + if (preset.lastUsed) " · 上次使用" else "",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${preset.params.size} 个参数",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            onClick = { runBusy { port.applyPreset(PresetRef(preset.id)) } },
                            enabled = !busy,
                        ) {
                            Text("应用")
                        }
                        OutlinedButton(
                            onClick = { runBusy { port.deletePreset(PresetRef(preset.id)) } },
                            enabled = !busy,
                        ) {
                            Text("删除")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Section("运行模式与悬浮窗设置") {
            Text(
                text = "运行模式",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (runtimeMode == "vr") {
                    Button(onClick = { runtimeMode = "vr" }) { Text("VR 模式（SteamVR）") }
                } else {
                    OutlinedButton(onClick = { runtimeMode = "vr" }) { Text("VR 模式（SteamVR）") }
                }
                if (runtimeMode == "desktop") {
                    Button(onClick = { runtimeMode = "desktop" }) { Text("桌面调试模式（ovr-mock）") }
                } else {
                    OutlinedButton(onClick = { runtimeMode = "desktop" }) { Text("桌面调试模式（ovr-mock）") }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (runtimeMode == "desktop") {
                    "桌面调试模式由开发用 ovr-mock-plugin 提供 mock OpenVR 运行时与预览窗口；发行 exe 不含该插件。按住 R 或 Alt 展开轮盘，移动鼠标选择，松开进入子轮盘，点按 R/Alt 确认。"
                } else {
                    "VR 模式使用真实 SteamVR 的 openvr_api.dll；入口在 SteamVR Dashboard → Add-ons → VRC Panel。SteamVR 未启动或头显未连接时会显示错误，不会回退桌面窗口。"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "VR 悬浮窗画面",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dashboardView != "native") {
                    Button(onClick = { dashboardView = "webview" }) { Text("Keel WebView 控制面板（推荐）") }
                } else {
                    OutlinedButton(onClick = { dashboardView = "webview" }) { Text("Keel WebView 控制面板（推荐）") }
                }
                if (dashboardView == "native") {
                    Button(onClick = { dashboardView = "native" }) { Text("内置 RmlUi 面板") }
                } else {
                    OutlinedButton(onClick = { dashboardView = "native" }) { Text("内置 RmlUi 面板") }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "默认把 Keel WebView 的实时画面画进 SteamVR 的 VRC Panel 悬浮窗，所有插件的开关与配置都能在 VR 里用激光指针直接操作；WebView 未启动或不可用时自动回退内置 RmlUi 面板。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = overlayEnabled,
                    onCheckedChange = { overlayEnabled = it },
                )
                Text(
                    text = "启用旧版 HMD 跟随只读悬浮窗（默认关闭，主菜单已改为 SteamVR 世界内窗口）",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = wheelEnabled,
                    onCheckedChange = { wheelEnabled = it },
                )
                Text(
                    text = "启用左 X 径向轮盘（按住展开，移动手柄选择，松开确认）",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "轮盘默认绑定左 X（oculus_touch 配置）；需在 SteamVR 中把 VRChat 左 X 静音解绑。轮盘「主菜单」用 SteamVR 激光指针在世界内打开主面板，空扇区留白不响应。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "轮盘子菜单边界坡强度（临时调试）：${wheelBoundaryStrength}×（1 = 无坡，越大从主菜单跨入子菜单越费力）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = wheelBoundaryStrength.toFloat(),
                onValueChange = { wheelBoundaryStrength = it.roundToInt().coerceIn(1, 20) },
                valueRange = 1f..20f,
                steps = 18,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "轮盘扇区排布与图标（最多 8 个，0=右，逆时针每 45° 一个）",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val effectiveLayout = if (wheelLayout.isNotEmpty()) {
                wheelLayout
            } else {
                wheelRegistry.filter { it.defaultVisible }.map { it.id }
            }
            val selectedItems = effectiveLayout.mapNotNull { id -> wheelRegistry.find { it.id == id } }
            val displayItems = selectedItems + wheelRegistry.filter { it.id !in effectiveLayout }
            if (wheelRegistry.isEmpty()) {
                Text(
                    text = "尚未读取到轮盘注册表（插件初始化后刷新）。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            displayItems.forEach { item ->
                val index = effectiveLayout.indexOf(item.id)
                val selected = index >= 0
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { checked ->
                                wheelLayout = if (checked) {
                                    (effectiveLayout + item.id).distinct().take(8)
                                } else {
                                    effectiveLayout.filterNot { it == item.id }
                                }
                            },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (selected) "扇区 ${index + 1} · ${item.label}" else item.label,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (item.description.isNotBlank()) {
                                Text(
                                    text = item.description,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (selected) {
                            OutlinedButton(
                                onClick = {
                                    if (index > 0) {
                                        val next = effectiveLayout.toMutableList()
                                        val moved = next.removeAt(index)
                                        next.add(index - 1, moved)
                                        wheelLayout = next
                                    }
                                },
                                enabled = index > 0,
                            ) { Text("上移") }
                            OutlinedButton(
                                onClick = {
                                    if (index < effectiveLayout.lastIndex) {
                                        val next = effectiveLayout.toMutableList()
                                        val moved = next.removeAt(index)
                                        next.add(index + 1, moved)
                                        wheelLayout = next
                                    }
                                },
                                enabled = index < effectiveLayout.lastIndex,
                            ) { Text("下移") }
                        }
                    }
                    if (selected) {
                        OutlinedTextField(
                            value = wheelIcons[item.id].orEmpty(),
                            onValueChange = { value ->
                                wheelIcons = if (value.isBlank()) wheelIcons - item.id else wheelIcons + (item.id to value)
                            },
                            label = { Text("图标（默认 ${item.icon}；可填 bootstrap-icon 名或 32 位 TGA 路径）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(start = 40.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { wheelLayout = emptyList() }) { Text("恢复默认排布") }
                OutlinedButton(onClick = {
                    wheelLayout = emptyList()
                    wheelIcons = emptyMap()
                }) { Text("恢复默认图标") }
            }
            Text(
                text = "排布为空时按默认可见项自动排入空位；下游插件注册项默认不显示，勾选后才会占位。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = overlayOffsetX,
                    onValueChange = { overlayOffsetX = it },
                    label = { Text("左右偏移 X (米)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = overlayOffsetY,
                    onValueChange = { overlayOffsetY = it },
                    label = { Text("上下偏移 Y (米)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = overlayDistance,
                    onValueChange = { overlayDistance = it },
                    label = { Text("到头显距离 (米)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = overlayScale,
                    onValueChange = { overlayScale = it },
                    label = { Text("缩放倍率") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = overlayOpacity,
                onValueChange = { overlayOpacity = it },
                label = { Text("悬浮窗不透明度 (0.1 ~ 1.0)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = fontPath,
                onValueChange = { fontPath = it },
                label = { Text("字体文件路径（留空自动使用系统微软雅黑）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = oscHost,
                    onValueChange = { oscHost = it },
                    label = { Text("OSC 主机") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = oscPort,
                    onValueChange = { oscPort = it.filter(Char::isDigit) },
                    label = { Text("OSC 端口") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "OSC 转发路由表（在 VRChat 主目标之外复制消息到外部进程）",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            for (route in routes) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = route.name,
                        onValueChange = { value -> routes = routes.map { if (it.id == route.id) it.copy(name = value) else it } },
                        label = { Text("名称") },
                        singleLine = true,
                        modifier = Modifier.weight(1.0f),
                    )
                    OutlinedTextField(
                        value = route.addressPrefix,
                        onValueChange = { value -> routes = routes.map { if (it.id == route.id) it.copy(addressPrefix = value) else it } },
                        label = { Text("地址前缀（空=全部）") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f),
                    )
                    OutlinedTextField(
                        value = route.host,
                        onValueChange = { value -> routes = routes.map { if (it.id == route.id) it.copy(host = value) else it } },
                        label = { Text("主机") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f),
                    )
                    OutlinedTextField(
                        value = route.port.toString(),
                        onValueChange = { value ->
                            value.filter(Char::isDigit).toIntOrNull()?.let { port ->
                                routes = routes.map { if (it.id == route.id) it.copy(port = port) else it }
                            }
                        },
                        label = { Text("端口") },
                        singleLine = true,
                        modifier = Modifier.weight(0.7f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val outbound = route.direction.equals("outbound", ignoreCase = true)
                    if (outbound) {
                        Button(onClick = {
                            routes = routes.map { if (it.id == route.id) it.copy(direction = "outbound") else it }
                        }) { Text("出站转发") }
                    } else {
                        OutlinedButton(onClick = {
                            routes = routes.map { if (it.id == route.id) it.copy(direction = "outbound") else it }
                        }) { Text("出站转发") }
                    }
                    if (!outbound) {
                        Button(onClick = {
                            routes = routes.map { if (it.id == route.id) it.copy(direction = "inbound") else it }
                        }) { Text("入站转发") }
                    } else {
                        OutlinedButton(onClick = {
                            routes = routes.map { if (it.id == route.id) it.copy(direction = "inbound") else it }
                        }) { Text("入站转发") }
                    }
                    Checkbox(
                        checked = route.enabled,
                        onCheckedChange = { checked ->
                            routes = routes.map { if (it.id == route.id) it.copy(enabled = checked) else it }
                        },
                    )
                    Text("启用", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                    OutlinedButton(onClick = { routes = routes.filterNot { it.id == route.id } }) { Text("删除") }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = {
                val id = "route-${nextRouteId}"
                nextRouteId += 1
                routes = routes + VrcPanelOscRoute(id = id, name = "路由 $nextRouteId")
            }) { Text("添加 OSC 路由") }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = proxyHost,
                    onValueChange = { proxyHost = it },
                    label = { Text("系统代理主机") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = proxyPort,
                    onValueChange = { proxyPort = it.filter(Char::isDigit) },
                    label = { Text("代理端口（留空直连）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "本机默认使用 IPv4 系统代理；代理端口留空则直连（IPv6 不保证可连 VRChat）。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        val next = settings.copy(
                            runtimeMode = runtimeMode,
                            overlayEnabled = overlayEnabled,
                            wheelEnabled = wheelEnabled,
                            dashboardView = if (dashboardView == "native") "native" else "webview",
                            wheelLayout = wheelLayout.distinct().take(8),
                            wheelIcons = wheelIcons.mapValues { it.value.trim() }.filterValues { it.isNotBlank() },
                            wheelBoundaryStrength = wheelBoundaryStrength.coerceIn(1, 20),
                            overlayOffsetX = overlayOffsetX.toDoubleOrNull()?.coerceIn(-3.0, 3.0) ?: settings.overlayOffsetX,
                            overlayOffsetY = overlayOffsetY.toDoubleOrNull()?.coerceIn(-3.0, 3.0) ?: settings.overlayOffsetY,
                            overlayDistance = overlayDistance.toDoubleOrNull()?.coerceIn(0.4, 6.0) ?: settings.overlayDistance,
                            overlayScale = overlayScale.toDoubleOrNull()?.coerceIn(0.4, 4.0) ?: settings.overlayScale,
                            overlayOpacity = overlayOpacity.toDoubleOrNull()?.coerceIn(0.1, 1.0) ?: settings.overlayOpacity,
                            fontPath = fontPath.trim(),
                            oscHost = oscHost.trim().ifBlank { "127.0.0.1" },
                            oscPort = oscPort.toIntOrNull()?.coerceIn(1, 65535) ?: 9000,
                            proxyHost = proxyHost.trim().ifBlank { "127.0.0.1" },
                            proxyPort = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 0,
                            oscRoutes = routes.map { route ->
                                route.copy(
                                    name = route.name.trim(),
                                    addressPrefix = route.addressPrefix.trim(),
                                    host = route.host.trim().ifBlank { "127.0.0.1" },
                                    port = route.port.coerceIn(1, 65535),
                                )
                            },
                        )
                        runBusy {
                            port.saveSettings(next)
                            settings = next
                            null
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("保存设置")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            runCatching { port.settings() }.onSuccess {
                                settings = it
                                applyForm(it)
                                message = null
                            }
                        }
                    },
                ) {
                    Text("还原")
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        content()
    }
}

private fun twoFactorLabel(method: String): String = when (method) {
    "totp" -> "验证器 App（6 位数字）"
    "otp" -> "备份恢复码（8 位字母数字）"
    "emailOtp" -> "邮箱验证码（6 位数字）"
    else -> method
}

@Composable
private fun StatusLine(label: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.28f),
        )
        Text(
            text = value,
            fontSize = 13.sp,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.72f),
        )
    }
}
