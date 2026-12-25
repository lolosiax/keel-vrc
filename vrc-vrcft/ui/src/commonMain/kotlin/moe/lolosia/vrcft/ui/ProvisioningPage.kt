package moe.lolosia.vrcft.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.lolosia.vrcft.model.VrcftSnapshot

/** 缺失 .NET 运行时时的等待界面：显示下载/安装进度，完成后自动进入主页。 */
@Composable
internal fun ProvisioningPage(snapshot: VrcftSnapshot) {
    val progress = snapshot.provisioningProgress
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "正在等待运行时下载",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = snapshot.provisioningMessage.ifBlank { "正在下载 .NET 运行时…" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        ProgressBar(
            fraction = if (progress in 0..100) progress / 100f else 0.35f,
            modifier = Modifier.width(320.dp),
        )
        if (progress in 0..100) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "$progress%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "安装完成后会自动启动 VRCFT 并显示主界面；可在「设置」中取消启用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
