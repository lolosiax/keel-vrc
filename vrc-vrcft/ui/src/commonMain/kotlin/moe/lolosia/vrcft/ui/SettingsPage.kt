package moe.lolosia.vrcft.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.lolosia.vrcft.model.VrcftSnapshot

/** 对应 VRCFT 原生 SettingsPage.xaml 的 SettingsCard 列表布局。 */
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
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        SettingsCard(
            glyph = FluentGlyph.PENCIL,
            title = "启用内嵌 VRCFT 与表情转发",
            description = "缺失 .NET 运行时自动下载安装后再启动；不弹出原生窗口，追踪模块沿用 %APPDATA%\\VRCFaceTracking",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = enabled, onCheckedChange = onEnabledChange)
                    Spacer(Modifier.width(10.dp))
                    Button(enabled = !busy, onClick = onSave) {
                        Text("保存")
                    }
                }
            },
        )
        if (snapshot.provisioning) {
            Text(
                text = snapshot.provisioningMessage.ifBlank { "正在准备 .NET 运行时…" },
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
        if (message != null) {
            Text(
                text = message,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
        SettingsCard(
            glyph = FluentGlyph.INFO,
            title = "运行时",
            description = "内嵌 VRCFT 由薄宿主加载官方 VRCFaceTracking.Core；不修改 LocalSettings.json，停止或禁用时通知宿主优雅退出",
            trailing = {
                Text(
                    text = snapshot.dotnetRuntime.ifBlank { "未检测到 .NET 运行时" },
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        SettingsCard(
            glyph = FluentGlyph.OSC,
            title = "宿主与 OSC",
            description = "VRCFT 宿主输出参数到插件监听端口，再由 VRC Panel 转发到 VRChat",
            trailing = {
                Text(
                    text = buildString {
                        append(if (snapshot.runtimeRunning) "PID ${snapshot.runtimePid}" else "未运行")
                        append(" · ")
                        append(if (snapshot.listening) "监听 ${snapshot.listenPort}" else "未监听")
                    },
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        SettingsCard(
            glyph = FluentGlyph.COPY,
            title = "调试终端",
            description = "在 Keel 控制台查看 VRC VRCFT 的实时日志",
            trailing = {
                OutlinedButton(onClick = onOpenConsole) {
                    Text("打开终端")
                }
            },
        )
        Spacer(Modifier.padding(bottom = 4.dp))
        Text(
            text = "关于",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 1.dp, top = 29.dp, bottom = 5.dp),
        )
        SettingsCard(
            glyph = FluentGlyph.INFO,
            title = "VRCFaceTracking",
            description = "薄宿主复用官方 VRCFaceTracking.Core 5.1.1.0 的追踪与 OSC 管线，界面由本插件提供",
            trailing = {
                Text(
                    text = "5.1.1.0",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }
}
