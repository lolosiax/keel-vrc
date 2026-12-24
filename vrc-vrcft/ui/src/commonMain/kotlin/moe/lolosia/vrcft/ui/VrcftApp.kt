package moe.lolosia.vrcft.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.port.VrcftPort

/** 控制面板：展示内嵌 VRCFT 运行时与 VRC Panel 桥接状态，并提供启用开关。 */
@Composable
fun VrcftApp(port: VrcftPort) {
    var snapshot by remember { mutableStateOf(VrcftSnapshot()) }
    var enabled by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        runCatching { port.settings() }
            .onSuccess { enabled = it.enabled }
        while (true) {
            runCatching { port.state() }
                .onSuccess { snapshot = it }
                .onFailure { message = it.message ?: "读取状态失败" }
            delay(1000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "VRC VRCFT",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "VRC Panel 扩展 · 内嵌 VRCFaceTracking 运行时，接收表情参数并经 VRC Panel 转发给 VRChat",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "运行状态",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            StatusRow("VRC Panel 桥接", if (snapshot.panelAvailable) "可用" else "不可用")
            StatusRow("当前模型", snapshot.avatarId.ifBlank { "—" })
            StatusRow("状态", snapshot.status.ifBlank { "—" })
            StatusRow(
                "内嵌 VRCFT",
                if (snapshot.runtimeRunning) "运行中 · PID ${snapshot.runtimePid}" else "未运行",
            )
            StatusRow(
                "OSC 监听",
                if (snapshot.listening) "127.0.0.1:${snapshot.listenPort}" else "未监听",
            )
            StatusRow(
                "数据包",
                if (snapshot.packetsReceived == 0L) {
                    "尚未收到"
                } else {
                    "${snapshot.packetsReceived} 个 · ${formatAge(snapshot.lastPacketAgeMs)}前"
                },
            )
            StatusRow(
                "表情参数",
                "${snapshot.parameterCount} 个 · 已转发 ${snapshot.parametersForwarded} 次",
            )
            if (snapshot.recentParameters.isNotEmpty()) {
                Text(
                    text = "最近参数",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = snapshot.recentParameters.joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (snapshot.lastError.isNotBlank()) {
                Text(
                    text = snapshot.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                )
                Column {
                    Text("启用内嵌 VRCFT 与表情转发", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "从 keel 包内释放并启动 VRCFaceTracking，自动分配本机端口并写入其配置",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = "追踪模块与 VRCFT 设置仍读取 %APPDATA%\\VRCFaceTracking；" +
                    "停止或禁用时会结束内嵌进程并恢复原先的 OSC 端口配置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            runCatching { port.saveSettings(VrcftSettings(enabled = enabled)) }
                                .onSuccess { message = "设置已保存" }
                                .onFailure { message = it.message ?: "保存设置失败" }
                            busy = false
                        }
                    },
                ) {
                    Text("保存设置")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            runCatching { port.openConsole() }
                                .onSuccess { error -> if (error != null) message = error }
                                .onFailure { message = it.message ?: "打开终端失败" }
                        }
                    },
                ) {
                    Text("打开终端")
                }
            }
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun formatAge(ageMs: Long): String = when {
    ageMs < 0 -> "从未"
    ageMs < 1000 -> "${ageMs}ms"
    else -> "${ageMs / 1000}s"
}
