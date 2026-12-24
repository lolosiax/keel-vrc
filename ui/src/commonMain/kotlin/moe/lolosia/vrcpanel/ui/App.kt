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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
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
    var windowWidth by remember { mutableStateOf("1120") }
    var windowHeight by remember { mutableStateOf("760") }
    var fontPath by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun applyForm(next: VrcPanelSettings) {
        oscHost = next.oscHost
        oscPort = next.oscPort.toString()
        proxyHost = next.proxyHost
        proxyPort = if (next.proxyPort > 0) next.proxyPort.toString() else ""
        windowWidth = next.windowWidth.toString()
        windowHeight = next.windowHeight.toString()
        fontPath = next.fontPath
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
                    snapshot.overlayConnected && snapshot.displayMode == "window" -> "桌面预览窗口已打开（临时替代 OpenVR）"
                    snapshot.overlayConnected -> "已连接"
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
        Section("显示与 OSC 设置") {
            Text(
                text = "显示模式：桌面预览窗口（临时替代 OpenVR 悬浮窗）",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = windowWidth,
                    onValueChange = { windowWidth = it.filter(Char::isDigit) },
                    label = { Text("窗口宽 (dp)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = windowHeight,
                    onValueChange = { windowHeight = it.filter(Char::isDigit) },
                    label = { Text("窗口高 (dp)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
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
                            displayMode = "window",
                            windowWidth = windowWidth.toIntOrNull()?.coerceIn(480, 3840) ?: 1120,
                            windowHeight = windowHeight.toIntOrNull()?.coerceIn(360, 2560) ?: 760,
                            fontPath = fontPath.trim(),
                            oscHost = oscHost.trim().ifBlank { "127.0.0.1" },
                            oscPort = oscPort.toIntOrNull()?.coerceIn(1, 65535) ?: 9000,
                            proxyHost = proxyHost.trim().ifBlank { "127.0.0.1" },
                            proxyPort = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 0,
                        )
                        runBusy {
                            port.saveSettings(next)
                            settings = next
                            if (next.displayMode != snapshot.displayMode) {
                                "设置已保存；显示模式变更将在重新启用插件后生效"
                            } else {
                                null
                            }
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
