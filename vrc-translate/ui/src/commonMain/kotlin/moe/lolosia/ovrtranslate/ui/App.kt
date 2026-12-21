package moe.lolosia.ovrtranslate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.lolosia.ovrtranslate.engine.TranslationEngine
import moe.lolosia.ovrtranslate.engine.TranslationSnapshot
import moe.lolosia.ovrtranslate.model.HistoryItem
import moe.lolosia.ovrtranslate.model.LlmConfig
import moe.lolosia.ovrtranslate.model.TranslationSettings

@Composable
fun App(engine: TranslationEngine) {
    var snapshot by remember { mutableStateOf(TranslationSnapshot()) }
    var settings by remember { mutableStateOf(TranslationSettings()) }
    var settingsReady by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val loaded = runCatching { engine.settings() }.getOrNull()
        if (loaded != null) settings = loaded
        settingsReady = true
        while (true) {
            runCatching { engine.state() }
                .onSuccess { snapshot = it }
                .onFailure { message = it.message ?: "读取引擎状态失败" }
            delay(500)
        }
    }

    LaunchedEffect(settings, settingsReady) {
        if (!settingsReady) return@LaunchedEffect
        delay(250)
        engine.saveSettings(settings)
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp),
    ) {
        Header(
            snapshot = snapshot,
            busy = busy,
            onToggle = {
                scope.launch {
                    busy = true
                    message = if (snapshot.running) {
                        engine.stop()
                        null
                    } else {
                        engine.start()
                    }
                    busy = false
                }
            },
            onOpenConsole = {
                scope.launch {
                    val error = engine.openConsole()
                    if (error != null) message = error
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        StatusBar(snapshot = snapshot)
        val notice = message ?: snapshot.lastError.takeIf { it.isNotBlank() } ?: snapshot.note
        if (!notice.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = notice,
                color = if (snapshot.lastError.isNotBlank() || message != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.secondary
                },
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier.weight(1.1f).fillMaxHeight().verticalScroll(rememberScrollState()),
            ) {
                SettingsPanel(
                    settings = settings,
                    onChange = { settings = it; message = null },
                )
                Spacer(Modifier.height(12.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState()),
            ) {
                HistoryPanel(history = snapshot.history)
            }
        }
    }
}

@Composable
private fun Header(
    snapshot: TranslationSnapshot,
    busy: Boolean,
    onToggle: () -> Unit,
    onOpenConsole: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "OVR Translate",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "OpenVR 悬浮窗实时翻译 · 系统音频 → 中文 · 麦克风 → VRChat",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StatusDot(active = snapshot.running, label = if (snapshot.running) "运行中" else "已停止")
        Spacer(Modifier.width(12.dp))
        OutlinedButton(onClick = onOpenConsole) { Text("打开终端") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onToggle, enabled = !busy) {
            Text(if (snapshot.running) "停止引擎" else "启动引擎")
        }
    }
}

@Composable
private fun StatusDot(active: Boolean, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF4CD18A) else Color(0xFF697386)),
        )
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StatusBar(snapshot: TranslationSnapshot) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        StatusCard(
            title = "OpenVR 悬浮窗",
            value = when {
                snapshot.overlayConnected -> "已注入"
                snapshot.overlayError.isNotBlank() -> "未连接"
                else -> "等待中"
            },
            detail = snapshot.overlayError.ifBlank { "SteamVR Overlay" },
            ok = snapshot.overlayConnected,
            failed = snapshot.overlayError.isNotBlank(),
            modifier = Modifier.weight(1f),
        )
        StatusCard(
            title = "系统音频",
            value = if (snapshot.systemCapturing) "采集中" else "未采集",
            detail = snapshot.systemError.ifBlank { "WASAPI 回环" },
            ok = snapshot.systemCapturing,
            failed = snapshot.systemError.isNotBlank(),
            modifier = Modifier.weight(1f),
        )
        StatusCard(
            title = "麦克风",
            value = if (snapshot.micCapturing) "采集中" else "未采集",
            detail = snapshot.micError.ifBlank { "非独占共享采集" },
            ok = snapshot.micCapturing,
            failed = snapshot.micError.isNotBlank(),
            modifier = Modifier.weight(1f),
        )
        StatusCard(
            title = "处理统计",
            value = "分段 ${snapshot.segments} · 译文 ${snapshot.translations}",
            detail = "OSC 发送 ${snapshot.oscSent}",
            ok = snapshot.translations > 0,
            failed = false,
            modifier = Modifier.weight(1.2f),
        )
    }
}

@Composable
private fun StatusCard(
    title: String,
    value: String,
    detail: String,
    ok: Boolean,
    failed: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = when {
        failed -> MaterialTheme.colorScheme.error
        ok -> Color(0xFF4CD18A)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        Text(title, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = accent)
        Spacer(Modifier.height(2.dp))
        Text(
            detail,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

@Composable
private fun SettingsPanel(
    settings: TranslationSettings,
    onChange: (TranslationSettings) -> Unit,
) {
    SectionCard(title = "悬浮窗位置与样式") {
        SliderRow(
            label = "上下位置",
            valueText = "${formatFixed2(settings.overlayOffsetY)} m",
            value = settings.overlayOffsetY,
            range = -1.2f..0.6f,
            onChange = { onChange(settings.copy(overlayOffsetY = it)) },
        )
        SliderRow(
            label = "左右位置",
            valueText = "${formatFixed2(settings.overlayOffsetX)} m",
            value = settings.overlayOffsetX,
            range = -1.2f..1.2f,
            onChange = { onChange(settings.copy(overlayOffsetX = it)) },
        )
        SliderRow(
            label = "缩放",
            valueText = "${formatFixed2(settings.overlayScale)}x",
            value = settings.overlayScale,
            range = 0.4f..2.0f,
            onChange = { onChange(settings.copy(overlayScale = it)) },
        )
        SliderRow(
            label = "远近",
            valueText = "${formatFixed2(settings.overlayDistance)} m",
            value = settings.overlayDistance,
            range = 0.5f..3.0f,
            onChange = { onChange(settings.copy(overlayDistance = it)) },
        )
        SliderRow(
            label = "不透明度",
            valueText = "${(settings.overlayOpacity * 100).roundToInt()}%",
            value = settings.overlayOpacity,
            range = 0.15f..1.0f,
            onChange = { onChange(settings.copy(overlayOpacity = it)) },
        )
    }
    Spacer(Modifier.height(12.dp))
    SectionCard(title = "采集与输出") {
        ToggleRow("系统音频翻译并显示到悬浮窗", settings.systemEnabled) {
            onChange(settings.copy(systemEnabled = it))
        }
        ToggleRow("麦克风翻译并输出 VRChat 聊天框", settings.micEnabled) {
            onChange(settings.copy(micEnabled = it))
        }
        ToggleRow("注入 OpenVR 悬浮窗", settings.overlayEnabled) {
            onChange(settings.copy(overlayEnabled = it))
        }
        ToggleRow("启用 VRChat OSC", settings.oscEnabled) {
            onChange(settings.copy(oscEnabled = it))
        }
        ChoiceRow(
            label = "系统音频语种",
            options = listOf("auto" to "自动", "ja" to "日语", "en" to "英语"),
            selected = settings.systemLanguage,
            onSelect = { onChange(settings.copy(systemLanguage = it)) },
        )
        ChoiceRow(
            label = "麦克风语种",
            options = listOf("auto" to "自动", "zh" to "中文", "en" to "英语", "ja" to "日语"),
            selected = settings.micLanguage,
            onSelect = { onChange(settings.copy(micLanguage = it)) },
        )
        ChoiceRow(
            label = "麦克风译文目标",
            options = listOf("en" to "英语", "ja" to "日语", "zh" to "中文"),
            selected = settings.micTargetLanguage,
            onSelect = { onChange(settings.copy(micTargetLanguage = it)) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("OSC 主机", settings.oscHost, Modifier.weight(1.4f)) {
                onChange(settings.copy(oscHost = it))
            }
            Field("OSC 端口", settings.oscPort.toString(), Modifier.weight(0.8f)) {
                it.toIntOrNull()?.let { port -> onChange(settings.copy(oscPort = port)) }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    SectionCard(title = "大模型（AUTODL DeepSeek）") {
        Field("Base URL", settings.llm.baseUrl) {
            onChange(settings.copy(llm = settings.llm.copy(baseUrl = it)))
        }
        Field("Completions Path", settings.llm.completionsPath) {
            onChange(settings.copy(llm = settings.llm.copy(completionsPath = it)))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("模型", settings.llm.model, Modifier.weight(1.2f)) {
                onChange(settings.copy(llm = settings.llm.copy(model = it)))
            }
            Field("超时（秒）", settings.llm.timeoutSeconds.toString(), Modifier.weight(0.6f)) {
                it.toIntOrNull()?.let { seconds ->
                    onChange(settings.copy(llm = settings.llm.copy(timeoutSeconds = seconds)))
                }
            }
        }
        Field("API Key", settings.llm.apiKey, password = true) {
            onChange(settings.copy(llm = settings.llm.copy(apiKey = it)))
        }
        Field("HTTP 代理（留空直连）", settings.proxy) { onChange(settings.copy(proxy = it)) }
    }
    Spacer(Modifier.height(12.dp))
    SectionCard(title = "ASR / 运行时") {
        Field("Whisper 模型文件名", settings.whisperModelFile) {
            onChange(settings.copy(whisperModelFile = it))
        }
        Field("Whisper 模型下载地址", settings.whisperModelUrl) {
            onChange(settings.copy(whisperModelUrl = it))
        }
        Field("openvr_api.dll（留空自动查找）", settings.openvrDll) {
            onChange(settings.copy(openvrDll = it))
        }
        Text(
            text = "模型下载到插件数据目录的 whisper/ 目录；首次启动若不存在会自动下载。",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        content()
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Double,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Double) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(valueText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.toFloat().coerceIn(range.start, range.endInclusive),
            onValueChange = { raw ->
                val rounded = (raw * 100).roundToInt() / 100.0
                onChange(rounded)
            },
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun formatFixed2(value: Double): String {
    val scaled = (value * 100).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val absolute = abs(scaled)
    return "$sign${absolute / 100}.${(absolute % 100).toString().padStart(2, '0')}"
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(118.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (code, name) ->
                val active = code == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (active) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        .clickable { onSelect(code) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        name,
                        fontSize = 12.sp,
                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    )
}

@Composable
private fun HistoryPanel(history: List<HistoryItem>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "实时翻译记录（${history.size}）",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (history.isEmpty()) {
            Text("暂无翻译记录，等待音频输入…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        history.forEach { item -> HistoryCard(item) }
    }
}

@Composable
private fun HistoryCard(item: HistoryItem) {
    val channelName = if (item.channel == "mic") "麦克风" else "系统"
    val channelColor = if (item.channel == "mic") MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(channelColor.copy(alpha = 0.18f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(channelName, fontSize = 11.sp, color = channelColor)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "${item.time} · ${languageLabel(item.language)}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
        if (item.original.isNotBlank()) {
            Text(item.original, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.translated.isNotBlank()) {
            Text(
                item.translated,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (item.status.isNotBlank() && item.status != "ok") {
            Text(
                item.status,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun languageLabel(code: String): String = when (code.lowercase()) {
    "ja", "jp" -> "日语"
    "en" -> "英语"
    "zh", "cn" -> "中文"
    "ko" -> "韩语"
    "" -> "未知"
    else -> code
}
