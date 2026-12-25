package moe.lolosia.vrcft.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import moe.lolosia.vrcft.model.VrcftSnapshot

/** 对应 VRCFT 原生 MainPage.xaml：模块卡片、警告块、OSC 状态卡、模型状态卡。 */
@Composable
internal fun HomePage(
    snapshot: VrcftSnapshot,
    onOpenModules: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var dismissedModules by remember { mutableStateOf(false) }
    var lastPackets by remember { mutableStateOf(snapshot.packetsReceived) }
    var lastForwarded by remember { mutableStateOf(snapshot.parametersForwarded) }
    var incomingRate by remember { mutableStateOf(0L) }
    var outgoingRate by remember { mutableStateOf(0L) }

    LaunchedEffect(snapshot.packetsReceived, snapshot.parametersForwarded) {
        val packetDelta = snapshot.packetsReceived - lastPackets
        if (packetDelta >= 0) incomingRate = packetDelta
        lastPackets = snapshot.packetsReceived
        val forwardDelta = snapshot.parametersForwarded - lastForwarded
        if (forwardDelta >= 0) outgoingRate = forwardDelta
        lastForwarded = snapshot.parametersForwarded
    }

    val modules = snapshot.modules
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        modules.forEach { module ->
            // 结构化状态的 Name 与图片导出的键都来自 ModuleMetadata.Name（显示名，如 "Pico 4 Pro / Enterprise"）；
            // 仅当名称对不上且只有一个模块/一张图片时按顺序配对。
            val name = module.name
            val exactImage = snapshot.moduleImages[name]
            val singleModuleImage = exactImage == null && modules.size == 1 && snapshot.moduleImages.size == 1
            val displayName = if (singleModuleImage) snapshot.moduleImages.keys.first() else name
            ModuleCard(
                name = displayName,
                snapshot = snapshot,
                active = snapshot.runtimeRunning && module.active,
                imageBase64 = exactImage ?: if (singleModuleImage) snapshot.moduleImages.values.first() else null,
            )
        }

        if (snapshot.lastError.isNotBlank()) {
            WarningBlock(title = "运行错误", description = snapshot.lastError)
        }
        if (!snapshot.enabled) {
            WarningBlock(
                title = "未启用内嵌 VRCFT",
                description = "到设置页启用并保存后开始追踪与表情转发。",
                actionText = "前往设置",
                onAction = onOpenSettings,
            )
        } else if (snapshot.runtimeRunning && snapshot.hostStatusReady && modules.isEmpty() && !dismissedModules) {
            WarningBlock(
                title = "没有安装模块",
                description = "您似乎没有安装任何模块。",
                actionText = "从官方模块库安装",
                onAction = onOpenModules,
                onDismiss = { dismissedModules = true },
            )
        }

        OscStatusCard(snapshot = snapshot, incomingRate = incomingRate, outgoingRate = outgoingRate)
        AvatarStatusCard(snapshot = snapshot)
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalEncodingApi::class)
@Composable
private fun ModuleCard(name: String, snapshot: VrcftSnapshot, active: Boolean, imageBase64: String?) {
    val moduleImage: ImageBitmap? = remember(imageBase64) {
        imageBase64?.let { encoded ->
            runCatching {
                Base64.Default.decode(encoded).decodeToImageBitmap()
            }.getOrNull()
        }
    }
    VrcftCard(padding = 15) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (moduleImage != null) {
                val ratio = moduleImage.width.toFloat() / moduleImage.height.coerceAtLeast(1)
                val imageWidth = (150f * ratio).coerceIn(60f, 260f)
                Image(
                    bitmap = moduleImage,
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .height(150.dp)
                        .width(imageWidth.dp),
                )
                Spacer(Modifier.width(15.dp))
            } else {
                FluentIcon(
                    glyph = FluentGlyph.AVATAR,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 48.dp,
                    modifier = Modifier.padding(end = 15.dp),
                )
            }
            Column(modifier = Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(
                    text = name,
                    fontSize = 26.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val capabilities = trackingCapabilities(snapshot)
                if (capabilities.isEmpty()) {
                    Text(
                        text = if (snapshot.runtimeRunning) "等待追踪数据" else "未运行",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    capabilities.forEach { caption ->
                        Text(
                            text = caption,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "追踪开关",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(10.dp))
                // 薄宿主始终开启已加载模块的追踪，这里用只读开关反映当前状态
                Switch(checked = active, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun OscStatusCard(snapshot: VrcftSnapshot, incomingRate: Long, outgoingRate: Long) {
    VrcftCard(modifier = Modifier.padding(top = 20.dp), padding = 15) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                FluentIcon(
                    glyph = FluentGlyph.OSC,
                    tint = MaterialTheme.colorScheme.onSurface,
                    size = 20.dp,
                )
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(
                        text = "OSC状态",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (snapshot.listening) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = "监听端口：",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = snapshot.listenPort.toString(),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Text(
                            text = "监听未启动",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = "发送端口：",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (snapshot.panelAvailable) "9000（VRChat）" else "—",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = incomingRate.toString(),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "m/s 传入",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = outgoingRate.toString(),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "m/s 传出",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun AvatarStatusCard(snapshot: VrcftSnapshot) {
    VrcftCard(modifier = Modifier.padding(top = 20.dp), padding = 15) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                FluentIcon(
                    glyph = FluentGlyph.AVATAR,
                    tint = MaterialTheme.colorScheme.onSurface,
                    size = 20.dp,
                )
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(
                        text = "模型状态",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = when {
                            snapshot.avatarId.isNotBlank() -> snapshot.avatarId
                            snapshot.panelAvailable -> "等待模型加载..."
                            else -> "VRC Panel 不可用"
                        },
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = snapshot.parameterCount.toString(),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "参数",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
