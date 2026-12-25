package moe.lolosia.vrcft.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.lolosia.vrcft.model.VrcftSnapshot

@Composable
internal fun HomePage(snapshot: VrcftSnapshot) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader("主页", "内嵌 VRCFaceTracking 的运行状态与表情转发")
        if (!snapshot.enabled) {
            HintCard("尚未启用：到「设置」页勾选“启用内嵌 VRCFT 与表情转发”并保存。")
        }
        if (snapshot.lastError.isNotBlank()) {
            ErrorCard(snapshot.lastError)
        }
        SectionCard("追踪状态") {
            StatusRow("运行状态", snapshot.status.ifBlank { "—" })
            StatusRow(
                "内嵌 VRCFT",
                if (snapshot.runtimeRunning) "运行中 · PID ${snapshot.runtimePid}" else "未运行",
            )
            StatusRow(".NET 运行时", snapshot.dotnetRuntime.ifBlank { "—" })
            StatusRow("VRC Panel 桥接", if (snapshot.panelAvailable) "可用" else "不可用")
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
        }
        SectionCard("当前模型") {
            StatusRow("模型 ID", snapshot.avatarId.ifBlank { "—" })
            StatusRow("参数数量", "${snapshot.parameterCount}")
        }
        SectionCard("最近参数") {
            if (snapshot.recentParameters.isEmpty()) {
                Text(
                    text = "暂无表情参数",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                snapshot.recentParameters.forEach { item ->
                    Text(text = item, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun formatAge(ageMs: Long): String = when {
    ageMs < 0 -> "从未"
    ageMs < 1000 -> "${ageMs}ms"
    else -> "${ageMs / 1000}s"
}
