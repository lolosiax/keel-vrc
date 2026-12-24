package moe.lolosia.vrcft.plugin

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.serialization.json.*
import platform.posix.*

/**
 * 读写 VRCFT 的 LocalSettings.json，把 OSC 端口指向本插件分配的端口。
 *
 * 配置目录沿用 `%APPDATA%\VRCFaceTracking`（模块 CustomLibs 与其它设置保持原样）；
 * 停止时只恢复 OSC 端口这三个键，不覆盖运行期间 VRCFT 写入的其它设置。
 */
@OptIn(ExperimentalForeignApi::class)
internal object VrcftSettingsFile {

    private const val OUT_PORT_KEY = "OSCOutPort"
    private const val IN_PORT_KEY = "OSCInPort"
    private const val ADDRESS_KEY = "OSCAddress"
    private val json = Json { ignoreUnknownKeys = true }

    /** 写入前的原值，停止时用来只恢复这几个键。 */
    class Backup(val path: String, val previous: Map<String, JsonElement>)

    private fun settingsPath(): String? {
        val appData = getenv("APPDATA")?.toKString() ?: return null
        return "$appData\\VRCFaceTracking\\VRCFaceTracking\\ApplicationData\\LocalSettings.json"
    }

    /** 把 OSC 输出/输入端口写成 127.0.0.1 的指定端口；失败返回错误文案。 */
    fun applyPorts(outPort: Int, inPort: Int): Pair<Backup?, String> {
        val path = settingsPath() ?: return null to "未找到 APPDATA 环境变量"
        mkdirs(path.substringBeforeLast('\\'))
        val obj = parseObject(readText(path)) ?: return null to "VRCFT 配置文件解析失败：$path"
        val previous = buildMap {
            listOf(OUT_PORT_KEY, IN_PORT_KEY, ADDRESS_KEY).forEach { key ->
                obj[key]?.let { put(key, it) }
            }
        }
        val updated = buildJsonObject {
            obj.forEach { (key, value) -> put(key, value) }
            put(OUT_PORT_KEY, JsonPrimitive(outPort.toString()))
            put(IN_PORT_KEY, JsonPrimitive(inPort.toString()))
            put(ADDRESS_KEY, JsonPrimitive("\"127.0.0.1\""))
        }
        if (!writeText(path, json.encodeToString(JsonObject.serializer(), updated))) {
            return null to "写入 VRCFT 配置失败：$path"
        }
        return Backup(path, previous) to ""
    }

    /** 恢复写入前的 OSC 端口键；保留运行期间 VRCFT 写入的其它设置。 */
    fun restore(backup: Backup) {
        val obj = parseObject(readText(backup.path)) ?: return
        val restored = buildJsonObject {
            obj.forEach { (key, value) ->
                if (key != OUT_PORT_KEY && key != IN_PORT_KEY && key != ADDRESS_KEY) put(key, value)
            }
            backup.previous.forEach { (key, value) -> put(key, value) }
        }
        writeText(backup.path, json.encodeToString(JsonObject.serializer(), restored))
    }

    private fun parseObject(raw: String?): JsonObject? {
        val text = raw?.removePrefix("\uFEFF")?.trim() ?: return buildJsonObject {}
        if (text.isEmpty()) return buildJsonObject {}
        return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }

    private fun readText(path: String): String? {
        val file = fopen(path, "rb") ?: return null
        try {
            val chunks = mutableListOf<ByteArray>()
            var total = 0
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = buffer.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1u, buffer.size.toULong(), file).toInt()
                }
                if (read <= 0) break
                chunks += buffer.copyOf(read)
                total += read
                if (total > 4 * 1024 * 1024) return null
            }
            val result = ByteArray(total)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
            return result.decodeToString()
        } finally {
            fclose(file)
        }
    }

    private fun writeText(path: String, text: String): Boolean {
        val file = fopen(path, "wb") ?: return false
        try {
            val bytes = text.encodeToByteArray()
            if (bytes.isEmpty()) return true
            val written = bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1u, bytes.size.toULong(), file).toInt()
            }
            return written == bytes.size
        } finally {
            fclose(file)
        }
    }

    private fun mkdirs(path: String) {
        var current = ""
        path.replace('\\', '/').split('/').filter { it.isNotEmpty() }.forEach { part ->
            current = if (current.isEmpty()) part else "$current/$part"
            if (current.endsWith(":")) return@forEach
            mkdir(current)
        }
    }
}
