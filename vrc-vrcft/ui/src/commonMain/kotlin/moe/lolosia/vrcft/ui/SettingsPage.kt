package moe.lolosia.vrcft.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.lolosia.vrcft.model.VrcftSnapshot

@Composable
internal fun SettingsPage(
    snapshot: VrcftSnapshot,
    enabled: Boolean,
    busy: Boolean,
    message: String?,
    onEnabledChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onOpenConsole: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader("设置", "插件开关、运行时与调试终端")
        SectionCard("常规") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = enabled, onCheckedChange = onEnabledChange)
                Column {
                    Text("启用内嵌 VRCFT 与表情转发", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "缺失 .NET 运行时时会先自动下载安装，再启动内嵌 VRCFT",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = "内嵌 VRCFT 由薄宿主加载官方 VRCFaceTracking.Core，不弹出原生窗口；" +
                    "追踪模块与 VRCFT 设置沿用 %APPDATA%\\VRCFaceTracking；停止或禁用时结束宿主并恢复 OSC 端口配置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (snapshot.provisioning) {
                Text(
                    text = snapshot.provisioningMessage.ifBlank { "正在准备 .NET 运行时…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy, onClick = onSave) {
                    Text("保存设置")
                }
                OutlinedButton(onClick = onOpenConsole) {
                    Text("打开终端")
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
        SectionCard("运行时") {
            StatusRow(".NET 运行时", snapshot.dotnetRuntime.ifBlank { "—" })
            StatusRow(
                "宿主进程",
                if (snapshot.runtimeRunning) "运行中 · PID ${snapshot.runtimePid}" else "未运行",
            )
            StatusRow(
                "OSC 监听",
                if (snapshot.listening) "127.0.0.1:${snapshot.listenPort}" else "未监听",
            )
            StatusRow("配置目录", "%APPDATA%\\VRCFaceTracking")
        }
    }
}
