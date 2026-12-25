package moe.lolosia.vrcft.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.port.VrcftPort

private enum class VrcftPage(val label: String) {
    HOME("主页"),
    PARAMETERS("参数"),
    OUTPUT("输出"),
    SETTINGS("设置"),
}

/**
 * 控制面板：按 VRCFT 的结构分主页 / 参数 / 输出 / 设置；
 * 缺失 .NET 运行时下载安装期间主页显示等待界面，安装完成后再进入正常主界面。
 */
@Composable
fun VrcftApp(port: VrcftPort) {
    var snapshot by remember { mutableStateOf(VrcftSnapshot()) }
    var enabled by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(VrcftPage.HOME) }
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

    // 用 Surface 提供亮色默认文字前景；否则未显式指定 color 的 Text 会落到黑色，在深色主题下看不清
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            Sidebar(page = page, snapshot = snapshot, onSelect = { page = it })
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when {
                    page == VrcftPage.HOME && snapshot.provisioning -> ProvisioningPage(snapshot)
                    page == VrcftPage.HOME -> HomePage(snapshot)
                    page == VrcftPage.PARAMETERS -> ParametersPage(snapshot)
                    page == VrcftPage.OUTPUT -> OutputPage(snapshot)
                    else -> SettingsPage(
                        snapshot = snapshot,
                        enabled = enabled,
                        busy = busy,
                        message = message,
                        onEnabledChange = { enabled = it },
                        onSave = {
                            scope.launch {
                                busy = true
                                runCatching { port.saveSettings(VrcftSettings(enabled = enabled)) }
                                    .onSuccess { message = "设置已保存" }
                                    .onFailure { message = it.message ?: "保存设置失败" }
                                busy = false
                            }
                        },
                        onOpenConsole = {
                            scope.launch {
                                runCatching { port.openConsole() }
                                    .onSuccess { error -> if (error != null) message = error }
                                    .onFailure { message = it.message ?: "打开终端失败" }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Sidebar(page: VrcftPage, snapshot: VrcftSnapshot, onSelect: (VrcftPage) -> Unit) {
    Column(
        modifier = Modifier
            .width(184.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "VRC VRCFT",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "VRCFaceTracking",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        VrcftPage.entries.forEach { item ->
            NavItem(label = item.label, selected = item == page, onClick = { onSelect(item) })
        }
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor(snapshot)),
            )
            Text(
                text = statusText(snapshot),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NavItem(label: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val foreground = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = foreground,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

private fun statusText(snapshot: VrcftSnapshot): String = when {
    snapshot.provisioning -> "等待运行时下载…"
    snapshot.runtimeRunning -> "运行中"
    snapshot.enabled -> "未运行"
    else -> "未启用"
}

@Composable
private fun statusColor(snapshot: VrcftSnapshot): Color = when {
    snapshot.provisioning -> MaterialTheme.colorScheme.primary
    snapshot.runtimeRunning -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
