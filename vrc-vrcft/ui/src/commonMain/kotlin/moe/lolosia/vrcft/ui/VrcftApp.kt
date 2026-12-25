package moe.lolosia.vrcft.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.port.VrcftPort

private enum class VrcftPage(val label: String, val glyph: FluentGlyph) {
    HOME("主页", FluentGlyph.HOME),
    OUTPUT("输出", FluentGlyph.LIST),
    MODULES("官方模块库", FluentGlyph.DOCUMENT),
    SETTINGS("追踪设置", FluentGlyph.PENCIL),
}

/**
 * 控制面板：仿照 VRCFT 的 WinUI NavigationView 结构（窄图标导航栏 + 页面大标题），
 * 主页布局对应原生 MainPage.xaml；缺失 .NET 运行时下载期间主页显示等待界面。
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

    // 用 Surface 提供亮色默认文字前景；否则未显式指定 color 的 Text 会落到黑色
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TitleBar()
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                NavigationRail(page = page, snapshot = snapshot, onSelect = { page = it })
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Text(
                        text = page.label,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(start = 24.dp, top = 6.dp, bottom = 10.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        when {
                            page == VrcftPage.HOME && snapshot.provisioning -> ProvisioningPage(snapshot)
                            page == VrcftPage.HOME -> HomePage(
                                snapshot = snapshot,
                                onOpenModules = { page = VrcftPage.MODULES },
                                onOpenSettings = { page = VrcftPage.SETTINGS },
                            )
                            page == VrcftPage.OUTPUT -> OutputPage(snapshot)
                            page == VrcftPage.MODULES -> ModuleRegistryPage(
                                snapshot = snapshot,
                                onAction = { command ->
                                    scope.launch {
                                        val error = port.moduleAction(command)
                                        if (!error.isNullOrBlank()) message = error
                                    }
                                },
                            )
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
    }
}

/** 对应原生应用的标题栏：小图标 + 应用名。 */
@Composable
private fun TitleBar() {
    Row(
        modifier = Modifier.height(32.dp).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "VRCFaceTracking",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** NavigationView 紧凑模式：48dp 宽图标栏，选中项带圆角底色与左侧强调条。 */
@Composable
private fun NavigationRail(page: VrcftPage, snapshot: VrcftSnapshot, onSelect: (VrcftPage) -> Unit) {
    Column(
        modifier = Modifier.width(48.dp).fillMaxHeight(),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Top,
    ) {
        VrcftPage.entries.filter { it != VrcftPage.SETTINGS }.forEach { item ->
            RailItem(label = item.label, glyph = item.glyph, selected = item == page, onClick = { onSelect(item) })
        }
        Spacer(Modifier.weight(1f))
        RailItem(
            label = VrcftPage.SETTINGS.label,
            glyph = VrcftPage.SETTINGS.glyph,
            selected = page == VrcftPage.SETTINGS,
            onClick = { onSelect(VrcftPage.SETTINGS) },
        )
    }
}

@Composable
private fun RailItem(label: String, glyph: FluentGlyph, selected: Boolean, onClick: () -> Unit) {
    val pill = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
    val foreground = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(width = 48.dp, height = 44.dp)
            .padding(vertical = 4.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .width(40.dp)
                .height(36.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(pill),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                FluentIcon(glyph = glyph, tint = foreground, size = 16.dp)
            }
        }
    }
}
