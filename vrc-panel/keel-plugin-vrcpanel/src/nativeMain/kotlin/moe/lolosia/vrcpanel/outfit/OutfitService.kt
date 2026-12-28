package moe.lolosia.vrcpanel.outfit

import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.model.OscParamView
import moe.lolosia.vrcpanel.model.OscPresetView
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.osc.OscService
import moe.lolosia.vrcpanel.platform.WinFile
import platform.posix.time

/**
 * 换装预设与 OSC 模型参数服务（M3 MVP）。
 *
 * - 读取 VRChat 生成的 `<avtr>.json` 参数表（容忍 UTF-8 BOM）；
 * - 记录 9001 回显的当前参数值；
 * - 预设按模型保存在插件数据目录的 `osc-presets.json`，不修改 VRChat 自身配置；
 * - 应用预设时按序发送 `/avatar/parameters/<name>`；收到 `/avatar/change` 后可按设置重放上次预设。
 */
internal class OutfitService(
    private val storePath: String,
    private val oscProvider: () -> OscService?,
    private val autoReplayProvider: () -> Boolean,
    private val onChanged: () -> Unit,
) {

    @Serializable
    data class StoredParam(val type: String, val value: String)

    @Serializable
    data class StoredPreset(
        val id: String,
        val name: String,
        val avatarId: String,
        val params: Map<String, StoredParam>,
        val updatedAt: Long = 0L,
    )

    @Serializable
    data class StoredFile(
        val lastUsed: Map<String, String> = emptyMap(),
        val presets: List<StoredPreset> = emptyList(),
    )

    private data class AvatarParam(val name: String, val type: String, val address: String)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val mutex = Mutex()

    @Volatile
    var avatarId: String = ""
        private set

    @Volatile
    var avatarName: String = ""
        private set

    @Volatile
    var paramCount: Int = 0
        private set

    @Volatile
    var configError: String = ""
        private set

    /** 当前模型是否已加载到 VRChat 生成的 OSC 参数配置。 */
    val configAvailable: Boolean
        get() = avatarId.isNotBlank() && configError.isBlank()

    @Volatile
    var lastNote: String = ""
        private set

    @Volatile
    private var avatarParams: List<AvatarParam> = emptyList()

    @Volatile
    private var currentValues: Map<String, StoredParam> = emptyMap()

    private var presets: List<StoredPreset> = emptyList()
    private var lastUsed: Map<String, String> = emptyMap()

    init {
        loadFromDisk()
    }

    suspend fun loadAvatar(newAvatarId: String, configText: String?): String {
        val parsed = parseConfig(newAvatarId, configText)
        val note = mutex.withLock {
            avatarId = newAvatarId
            avatarName = parsed?.first ?: newAvatarId
            avatarParams = parsed?.second ?: emptyList()
            paramCount = avatarParams.size
            configError = if (parsed == null) "未找到模型参数配置（请确认 VRChat 已开启 OSC 并加载模型）" else ""
            currentValues = emptyMap()
            lastNote = ""
            if (parsed == null) {
                "模型 $newAvatarId 未找到 OSC 参数配置"
            } else {
                "当前模型：${avatarName}（${paramCount} 个参数）"
            }
        }
        onChanged()
        return note
    }

    fun onParam(name: String, value: OscService.Value) {
        val next = currentValues.toMutableMap()
        next[name] = toStored(value)
        currentValues = next
    }

    suspend fun saveCurrent(rawName: String): String {
        val error = mutex.withLock {
            if (avatarId.isBlank()) {
                return@withLock "尚未检测到当前模型：请先在游戏内开启 OSC 并切换一次模型"
            }
            val values = currentValues
            if (values.isEmpty()) {
                return@withLock "尚未收到任何参数回显：请先在游戏内调整穿着后再保存"
            }
            val name = rawName.trim().ifBlank {
                "当前穿着 ${presets.count { it.avatarId == avatarId } + 1}"
            }
            val id = "preset_${time(null)}_${presets.size + 1}"
            val preset = StoredPreset(
                id = id,
                name = name,
                avatarId = avatarId,
                params = values.toMap(),
                updatedAt = time(null).toLong(),
            )
            presets = presets + preset
            lastUsed = lastUsed + (avatarId to id)
            saveToDiskLocked()
            lastNote = "已保存预设：$name（${values.size} 个参数）"
            ""
        }
        if (error.isEmpty()) onChanged()
        return error
    }

    /** 当前模型按保存顺序的第 index 个预设 id（从 0 开始），不存在时返回 null。 */
    suspend fun presetIdByIndex(index: Int): String? = mutex.withLock {
        if (index < 0) return@withLock null
        presets.filter { it.avatarId == avatarId }.getOrNull(index)?.id
    }

    suspend fun applyPreset(presetId: String): String {
        val error = mutex.withLock {
            val preset = presets.firstOrNull { it.id == presetId } ?: return@withLock "预设不存在"
            if (preset.avatarId != avatarId) return@withLock "预设属于其它模型，请先切换到对应模型"
            val osc = oscProvider() ?: return@withLock "OSC 服务尚未就绪"
            val updated = currentValues.toMutableMap()
            for ((name, stored) in preset.params) {
                if (!osc.sendParameter(name, toOscValue(stored))) {
                    return@withLock "发送 OSC 参数失败：$name"
                }
                updated[name] = stored
            }
            currentValues = updated
            lastUsed = lastUsed + (avatarId to preset.id)
            saveToDiskLocked()
            val echoTip = if (osc.receivedCount == 0) "（未收到 VRChat OSC 回显，请确认游戏内已开启 OSC）" else ""
            lastNote = "已应用预设：${preset.name}（${preset.params.size} 个参数）$echoTip"
            ""
        }
        if (error.isEmpty()) onChanged()
        return error
    }

    suspend fun deletePreset(presetId: String): String {
        val error = mutex.withLock {
            val preset = presets.firstOrNull { it.id == presetId } ?: return@withLock "预设不存在"
            presets = presets.filterNot { it.id == presetId }
            lastUsed = lastUsed.filterValues { it != presetId }
            saveToDiskLocked()
            lastNote = "已删除预设：${preset.name}"
            ""
        }
        if (error.isEmpty()) onChanged()
        return error
    }

    /** 收到 `/avatar/change` 后调用：按设置重放该模型上次使用的预设。 */
    suspend fun autoReplay(): String {
        if (!autoReplayProvider()) return ""
        val presetId = mutex.withLock { lastUsed[avatarId] } ?: return ""
        if (presetId.isBlank()) return ""
        val error = applyPreset(presetId)
        return if (error.isBlank()) lastNote else "自动重放失败：$error"
    }

    suspend fun clear() {
        mutex.withLock {
            avatarId = ""
            avatarName = ""
            avatarParams = emptyList()
            paramCount = 0
            configError = ""
            currentValues = emptyMap()
            lastNote = ""
        }
        onChanged()
    }

    suspend fun stateDto(): OutfitStateDto = mutex.withLock {
        val values = currentValues
        val params = avatarParams.map { param ->
            val stored = values[param.name]
            OscParamView(name = param.name, type = param.type, value = stored?.value.orEmpty())
        }
        val used = lastUsed[avatarId]
        val views = presetsForCurrentLocked().map { preset ->
            OscPresetView(
                id = preset.id,
                name = preset.name,
                lastUsed = preset.id == used,
                params = preset.params.entries.map { (name, stored) ->
                    OscParamView(name = name, type = stored.type, value = stored.value)
                },
            )
        }
        val hint = when {
            avatarId.isBlank() ->
                "等待 VRChat 发送 /avatar/change：请确认游戏内已开启 OSC（启动参数 --osc=9000:9001 或 Action Menu → Options → OSC）。"
            configError.isNotBlank() -> configError
            values.isEmpty() -> "尚未收到参数回显；在游戏内调整穿着后回到这里点击「保存当前穿着」。"
            else -> "已收到 ${values.size} 个参数回显。"
        }
        OutfitStateDto(
            avatarId = avatarId,
            avatarName = avatarName,
            parameters = params,
            presets = views,
            oscEchoCount = oscProvider()?.receivedCount ?: 0,
            hint = hint,
        )
    }

    suspend fun buildRows(): List<EngineApi.Row> = mutex.withLock {
        val used = lastUsed[avatarId]
        presetsForCurrentLocked()
            .sortedWith(compareByDescending<StoredPreset> { it.id == used }.thenByDescending { it.updatedAt })
            .map { preset ->
                val summary = preset.params.entries.take(4)
                    .joinToString("、") { (name, stored) -> "$name=${stored.value}" }
                    .let { text -> if (preset.params.size > 4) "$text 等 ${preset.params.size} 个" else text }
                EngineApi.Row(
                    key = clipUtf8(preset.id, 191),
                    title = clipUtf8(preset.name, 191),
                    meta = clipUtf8(
                        "${preset.params.size} 个参数" + if (preset.id == used) " · 上次使用" else "",
                        191,
                    ),
                    friends = clipUtf8(if (summary.isBlank()) "无参数" else "参数：$summary", 255),
                    primaryAction = "apply-preset",
                    primaryLabel = "应用",
                    secondaryAction = "delete-preset",
                    secondaryLabel = "删除",
                    secondaryArg = clipUtf8(preset.id, 191),
                )
            }
    }

    private fun presetsForCurrentLocked(): List<StoredPreset> =
        presets.filter { it.avatarId == avatarId }

    private fun loadFromDisk() {
        val bytes = WinFile.readBytes(storePath) ?: return
        val parsed = runCatching {
            json.decodeFromString(StoredFile.serializer(), bytes.decodeToString())
        }.getOrNull()
        if (parsed != null) {
            presets = parsed.presets
            lastUsed = parsed.lastUsed
            Log.info("已加载换装预设：${presets.size} 个（$storePath）")
        } else {
            Log.error("换装预设文件解析失败，忽略旧数据：$storePath")
        }
    }

    private fun saveToDiskLocked() {
        val data = json.encodeToString(
            StoredFile.serializer(),
            StoredFile(lastUsed = lastUsed, presets = presets),
        )
        if (!WinFile.writeBytes(storePath, data.encodeToByteArray())) {
            Log.error("保存换装预设失败：$storePath")
        }
    }

    private fun parseConfig(expectedId: String, text: String?): Pair<String, List<AvatarParam>>? {
        if (text == null) return null
        return runCatching {
            val cleaned = text.removePrefix("\uFEFF").trim()
            val root = json.parseToJsonElement(cleaned) as JsonObject
            val name = (root["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: expectedId
            val params = (root["parameters"] as? JsonArray)?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val paramName = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val input = obj["input"] as? JsonObject
                val output = obj["output"] as? JsonObject
                val type = (input?.get("type") as? JsonPrimitive)?.contentOrNull
                    ?: (output?.get("type") as? JsonPrimitive)?.contentOrNull
                    ?: "Bool"
                val address = (input?.get("address") as? JsonPrimitive)?.contentOrNull
                    ?: (output?.get("address") as? JsonPrimitive)?.contentOrNull
                    ?: "/avatar/parameters/$paramName"
                AvatarParam(paramName, type, address)
            } ?: emptyList()
            name to params
        }.onFailure {
            Log.error("OSC 模型参数配置解析失败：$expectedId", cause = it)
        }.getOrNull()
    }

    private fun toStored(value: OscService.Value): StoredParam = when (value) {
        is OscService.Value.IntValue -> StoredParam("Int", value.value.toString())
        is OscService.Value.FloatValue -> StoredParam("Float", value.value.toString())
        is OscService.Value.BoolValue -> StoredParam("Bool", if (value.value) "true" else "false")
        is OscService.Value.StringValue -> StoredParam("String", value.value)
    }

    private fun toOscValue(stored: StoredParam): OscService.Value = when (stored.type) {
        "Int" -> OscService.Value.IntValue(stored.value.toIntOrNull() ?: 0)
        "Float" -> OscService.Value.FloatValue(stored.value.toFloatOrNull() ?: 0f)
        "Bool" -> OscService.Value.BoolValue(stored.value.equals("true", ignoreCase = true) || stored.value == "1")
        "String" -> OscService.Value.StringValue(stored.value)
        else -> stored.value.toIntOrNull()?.let { OscService.Value.IntValue(it) }
            ?: stored.value.toFloatOrNull()?.let { OscService.Value.FloatValue(it) }
            ?: OscService.Value.BoolValue(stored.value.equals("true", ignoreCase = true))
    }

    private fun clipUtf8(text: String, maxBytes: Int): String {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return text
        var end = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val pair = ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()
            val byteCount = when {
                pair -> 4
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                else -> 3
            }
            if (end + byteCount > maxBytes) break
            end += byteCount
            index += if (pair) 2 else 1
        }
        return text.substring(0, index)
    }
}
