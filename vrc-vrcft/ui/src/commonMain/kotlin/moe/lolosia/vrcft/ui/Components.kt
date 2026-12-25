package moe.lolosia.vrcft.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.lolosia.vrcft.model.VrcftSnapshot

/** VRCFT 原生卡片统一样式：6dp 圆角、1dp 描边、LayerFill 底色。 */
@Composable
internal fun VrcftCard(
    modifier: Modifier = Modifier,
    padding: Int = 15,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface, shape)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .padding(padding.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** WinUI SettingsCard 风格的单行设置项：左图标 + 标题/说明，右侧控件。 */
@Composable
internal fun SettingsCard(
    glyph: FluentGlyph,
    title: String,
    description: String = "",
    trailing: @Composable () -> Unit = {},
) {
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface, shape)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FluentIcon(glyph = glyph, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 18.dp)
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

/** WinUI WarningBlock：图标 + 标题/说明/操作链接 + 右侧忽略按钮。 */
@Composable
internal fun WarningBlock(
    title: String,
    description: String,
    actionText: String = "",
    onAction: (() -> Unit)? = null,
    dismissLabel: String = "忽略",
    onDismiss: (() -> Unit)? = null,
) {
    VrcftCard(modifier = Modifier.padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            FluentIcon(
                glyph = FluentGlyph.WARNING,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 20.dp,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.width(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = description,
                        fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (actionText.isNotBlank() && onAction != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = actionText,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onAction),
                    )
                }
            }
            if (onDismiss != null) {
                Spacer(Modifier.width(15.dp))
                OutlinedButton(onClick = onDismiss) {
                    Text(dismissLabel)
                }
            }
        }
    }
}

@Composable
internal fun StatusRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor,
        )
    }
}

@Composable
internal fun HintCard(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
            .padding(14.dp),
    )
}

@Composable
internal fun ErrorCard(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(6.dp))
            .padding(14.dp),
    )
}

@Composable
internal fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(8.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
        )
    }
}

/**
 * 从宿主日志里识别已加载的追踪模块名（如 Pico4SAFTExtTrackingModule）。
 * 薄宿主只通过日志文件回传运行时状态，这里作为模块卡片的展示数据来源。
 */
internal fun detectedModules(snapshot: VrcftSnapshot): List<String> {
    val modules = mutableListOf<String>()
    val marker = "Loading External Module "
    snapshot.logs.forEach { line ->
        val index = line.indexOf(marker)
        if (index < 0) return@forEach
        val rest = line.substring(index + marker.length)
        val name = rest.substringBefore(',').substringBefore(' ').trim()
        if (name.isNotBlank() && name !in modules) modules += name
    }
    return modules
}

/** 当前是否有收到参数；用来判断模块是否处于激活状态。 */
internal fun trackingActive(snapshot: VrcftSnapshot): Boolean =
    snapshot.runtimeRunning && snapshot.parameterCount > 0

/** 推断追踪能力文案：参数表里出现 Eye 前缀视为眼追，其余视为面捕。 */
internal fun trackingCapabilities(snapshot: VrcftSnapshot): List<String> {
    if (!trackingActive(snapshot)) return emptyList()
    val names = buildList {
        addAll(snapshot.parameters.map { it.name })
        snapshot.recentParameters.forEach { add(it.substringBefore('=')) }
    }
    val eye = names.any { it.startsWith("Eye") || it.startsWith("Eyes") }
    val face = names.any { !it.startsWith("Eye") && !it.startsWith("Eyes") }
    return buildList {
        if (eye) add("眼追已激活")
        if (face) add("面捕已激活")
        if (isEmpty()) add("追踪已激活")
    }
}
