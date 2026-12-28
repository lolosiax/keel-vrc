package moe.lolosia.vrcft.registry

import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcft.host.VrcftRuntime
import moe.lolosia.vrcft.model.VrcftHostStatus
import moe.lolosia.vrcft.model.VrcftRegistryState
import moe.lolosia.vrcft.util.VrcftTextFile

/**
 * 内嵌 VRCFT 宿主产物与模块库服务：命令/上传通道、registry.json、host-status.json、
 * 模块图片清单与实时日志尾部的读写与缓存。
 */
internal class RegistryService(private val runtimeRunning: () -> Boolean) {

    private val json = Json { ignoreUnknownKeys = true }
    private val commandMutex = Mutex()

    @Volatile
    private var hostLogFile = ""
    @Volatile
    private var moduleImageFile = ""
    @Volatile
    private var hostStatusFile = ""
    @Volatile
    private var registryFile = ""
    @Volatile
    private var registryCommandsDir = ""
    @Volatile
    private var registryUploadsDir = ""
    @Volatile
    private var cachedModuleImages: Map<String, String> = emptyMap()
    @Volatile
    private var moduleImagesSize: Long = -1L
    @Volatile
    private var moduleImagesCheckedAt: TimeMark? = null
    private var registryParseErrorNoted = false
    private var commandSeq = 0L

    val logFile: String
        get() = hostLogFile

    fun configure(dir: String) {
        hostLogFile = "$dir\\vrcft-host.log"
        moduleImageFile = "$dir\\module-images\\module-images.txt"
        hostStatusFile = VrcftRuntime.statusFilePath(dir)
        val registryDir = "$dir\\registry"
        registryFile = "$registryDir\\registry.json"
        registryCommandsDir = "$registryDir\\commands"
        registryUploadsDir = "$registryDir\\uploads"
        cachedModuleImages = emptyMap()
        moduleImagesSize = -1L
        moduleImagesCheckedAt = null
        registryParseErrorNoted = false
        commandSeq = 0L
    }

    fun clear() {
        hostLogFile = ""
        moduleImageFile = ""
        hostStatusFile = ""
        registryFile = ""
        registryCommandsDir = ""
        registryUploadsDir = ""
        cachedModuleImages = emptyMap()
        moduleImagesSize = -1L
        moduleImagesCheckedAt = null
        registryParseErrorNoted = false
        commandSeq = 0L
    }

    fun hostLogTail(): List<String> =
        VrcftTextFile.readTail(hostLogFile, HOST_LOG_TAIL_BYTES, HOST_LOG_TAIL_LINES)

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun moduleAction(command: String): String {
        val text = command.trim()
        if (text.isEmpty()) return "命令为空"
        if (!runtimeRunning()) return "内嵌 VRCFT 未运行"
        val dir = registryCommandsDir
        if (dir.isBlank()) return "模块库通道尚未就绪"
        VrcftTextFile.mkdirs(dir)
        val payload = if (text.startsWith(UPLOAD_ZIP_PREFIX)) {
            val parts = text.split('|', limit = 3)
            if (parts.size < 3) return "安装包数据不完整"
            val name = sanitizeZipName(parts[1])
            val bytes = try {
                Base64.Default.decode(parts[2])
            } catch (e: Throwable) {
                Log.error("模块安装包 Base64 解码失败：$name", cause = e)
                return "安装包解码失败"
            }
            val uploads = registryUploadsDir
            if (uploads.isBlank()) return "上传目录尚未就绪"
            VrcftTextFile.mkdirs(uploads)
            val zipPath = "$uploads\\$name"
            if (!VrcftTextFile.writeBytes(zipPath, bytes)) {
                Log.error("写入模块安装包失败：$zipPath（${bytes.size} 字节）")
                return "写入安装包失败"
            }
            Log.info("模块安装包已落盘：$zipPath（${bytes.size} 字节）")
            "installzip|$zipPath"
        } else {
            text
        }
        return commandMutex.withLock {
            commandSeq += 1
            // 每个命令一个唯一文件，宿主按文件名顺序消费，避免连续操作互相覆盖
            val file = "$dir\\${commandSeq.toString().padStart(8, '0')}.txt"
            if (VrcftTextFile.writeTextAtomic(file, payload)) {
                Log.info("模块库命令已提交：${payload.take(80)}")
                ""
            } else {
                Log.error("写入模块库命令失败：$file")
                "写入模块库命令失败"
            }
        }
    }

    /** 拖入的 zip 文件名只保留安全字符，避免写到缓存目录之外。 */
    private fun sanitizeZipName(raw: String): String {
        val base = raw.substringAfterLast('\\').substringAfterLast('/')
            .filter { it.isLetterOrDigit() || it in "._-()[] " }
            .trim()
            .ifBlank { "module.zip" }
        return if (base.endsWith(".zip", ignoreCase = true)) base else "$base.zip"
    }

    /** 读取宿主 RegistryBridge 写出的官方模块库状态；文件缺失/解析失败时保持加载中。 */
    fun loadRegistry(running: Boolean): VrcftRegistryState {
        if (!running) return VrcftRegistryState(loading = false)
        val path = registryFile
        if (path.isBlank()) return VrcftRegistryState(loading = false)
        val text = VrcftTextFile.readText(path, 2 * 1024 * 1024)
            ?: return VrcftRegistryState(loading = true)
        return try {
            val state = json.decodeFromString(VrcftRegistryState.serializer(), text)
            registryParseErrorNoted = false
            state
        } catch (e: Throwable) {
            if (!registryParseErrorNoted) {
                registryParseErrorNoted = true
                Log.error("解析官方模块库状态失败：$path", cause = e)
            }
            VrcftRegistryState(loading = true)
        }
    }

    /** 读取宿主写出的结构化运行状态（模块、眼/面追踪是否激活）；pid 不匹配或文件缺失视为尚未就绪。 */
    fun loadHostStatus(liveRuntime: VrcftRuntime?): VrcftHostStatus? {
        if (liveRuntime == null) return null
        val path = hostStatusFile
        if (path.isBlank()) return null
        val text = VrcftTextFile.readText(path, 512 * 1024) ?: return null
        val status = runCatching {
            json.decodeFromString(VrcftHostStatus.serializer(), text)
        }.getOrNull() ?: return null
        if (status.pid != 0 && status.pid != liveRuntime.pid) return null
        return status
    }

    /**
     * 读取宿主导出的模块图片清单（模块名|base64）。
     * 宿主会持续重写该文件；这里按文件大小变化或每 30 秒重新读取，避免模块安装/重载后图片停留在旧缓存。
     */
    fun loadModuleImages(running: Boolean): Map<String, String> {
        if (!running) {
            moduleImagesSize = -1L
            moduleImagesCheckedAt = null
            return emptyMap()
        }
        val path = moduleImageFile
        if (path.isBlank()) return cachedModuleImages
        val size = VrcftTextFile.fileSize(path)
        if (size <= 0L) return cachedModuleImages
        val checkedAt = moduleImagesCheckedAt
        val due = checkedAt == null || checkedAt.elapsedNow() >= MODULE_IMAGE_RECHECK
        if (size == moduleImagesSize && !due) return cachedModuleImages
        val text = VrcftTextFile.readText(path, 8 * 1024 * 1024)
        moduleImagesSize = size
        moduleImagesCheckedAt = TimeSource.Monotonic.markNow()
        if (text == null) return cachedModuleImages
        val parsed = text.lineSequence()
            .mapNotNull { line ->
                val separator = line.indexOf('|')
                if (separator <= 0) return@mapNotNull null
                val name = line.substring(0, separator).trim()
                val image = line.substring(separator + 1).trim()
                if (name.isEmpty() || image.isEmpty()) null else name to image
            }
            .toMap()
        if (parsed.isNotEmpty()) cachedModuleImages = parsed
        return cachedModuleImages
    }

    companion object {
        const val UPLOAD_ZIP_PREFIX = "uploadzip|"
        private const val HOST_LOG_TAIL_BYTES = 64 * 1024
        private const val HOST_LOG_TAIL_LINES = 120
        private val MODULE_IMAGE_RECHECK = 30.seconds
    }
}
