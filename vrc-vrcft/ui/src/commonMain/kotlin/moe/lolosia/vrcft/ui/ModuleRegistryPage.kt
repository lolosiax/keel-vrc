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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import moe.lolosia.vrcft.model.VrcftRegistryModule
import moe.lolosia.vrcft.model.VrcftSnapshot

/**
 * 对应 VRCFT 原生 ModuleRegistryPage.xaml + ModuleRegistryDetailControl.xaml（Apache-2.0）：
 * 顶部工具条卡片 + 左侧模块列表 + 右侧详情（安装/更新/卸载/评分）。
 */
@Composable
internal fun ModuleRegistryPage(snapshot: VrcftSnapshot, onAction: (String) -> Unit) {
    val registry = snapshot.registry
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = registry.modules.firstOrNull { it.moduleId == selectedId }
        ?: registry.modules.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VrcftCard(padding = 5) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FluentIcon(
                    glyph = FluentGlyph.DOCUMENT,
                    tint = MaterialTheme.colorScheme.onSurface,
                    size = 20.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "从官方模块库在线浏览、安装与管理追踪模块；也可把模块 .zip 拖入窗口安装",
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (registry.message.isNotBlank()) {
                        Text(
                            text = registry.message,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                OutlinedButton(onClick = { onAction("refresh") }) {
                    Text("刷新")
                }
            }
        }
        VrcftCard(modifier = Modifier.weight(1f), padding = 5) {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.width(300.dp).fillMaxHeight()) {
                    Text(
                        text = "官方模块库",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 6.dp),
                    )
                    if (registry.error.isNotBlank()) {
                        Text(
                            text = registry.error,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    if (registry.modules.isEmpty()) {
                        Text(
                            text = if (registry.loading) "正在加载模块列表…" else "暂无模块",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    } else {
                        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                            registry.modules.forEach { module ->
                                ModuleListItem(
                                    module = module,
                                    selected = module.moduleId == selected?.moduleId,
                                    onClick = { selectedId = module.moduleId },
                                )
                            }
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .padding(vertical = 10.dp)
                        .background(MaterialTheme.colorScheme.outline),
                )
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (selected == null) {
                        Text(
                            text = "从列表中选择一个项目。",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        ModuleDetail(module = selected, onAction = onAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModuleListItem(module: VrcftRegistryModule, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 1.dp)
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = module.moduleName.ifBlank { "未命名模块" },
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = module.authorName.ifBlank { "未知作者" },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stateLabel(module),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ModuleDetail(module: VrcftRegistryModule, onAction: (String) -> Unit) {
    val local = module.local || module.moduleId.isBlank() || module.moduleId.all { it == '0' || it == '-' }
    val awaitingRestart = module.installationState == 3
    val buttonText = when {
        local -> "本地模块"
        awaitingRestart -> "请重启 VRCFT"
        module.installationState == 1 -> "卸载模块"
        module.installationState == 2 -> "更新模块"
        else -> "安装模块"
    }
    val buttonEnabled = !local && !awaitingRestart && module.moduleId.isNotBlank()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = module.moduleName.ifBlank { "未命名模块" },
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Button(
            enabled = buttonEnabled,
            onClick = {
                val verb = if (module.installationState == 1) "uninstall" else "install"
                onAction("$verb|${module.moduleId}")
            },
        ) {
            Text(buttonText)
        }
        DividerLine()
        DetailField("作者", module.authorName)
        DetailField("版本", module.version)
        DetailField("下载量", module.downloads.toString())
        Text(
            text = "评分",
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val filled = module.rating.roundToInt().coerceIn(0, 5)
            repeat(5) { index ->
                val star = index + 1
                Text(
                    text = "★",
                    fontSize = 20.sp,
                    color = if (star <= filled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(enabled = !local && module.moduleId.isNotBlank()) {
                            onAction("rate|${module.moduleId}|$star")
                        }
                        .padding(horizontal = 2.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (module.ratings > 0) {
                    "${module.rating.coerceIn(0f, 5f)} · ${module.ratings} 次评分"
                } else {
                    "暂无评分"
                },
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DetailField("模块页面", module.modulePageUrl)
        DetailField("上次更新", module.lastUpdated)
        DetailField("描述", module.moduleDescription)
        DetailField("使用说明", module.usageInstructions)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun DividerLine() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.outline),
    )
}

@Composable
private fun DetailField(title: String, value: String) {
    Text(
        text = title,
        fontSize = 16.sp,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 6.dp),
    )
    Text(
        text = value.ifBlank { "—" },
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun stateLabel(module: VrcftRegistryModule): String = when {
    module.installationState == 1 -> "已安装"
    module.installationState == 2 -> "可更新"
    module.installationState == 3 -> "等待重启"
    else -> "未安装"
}
