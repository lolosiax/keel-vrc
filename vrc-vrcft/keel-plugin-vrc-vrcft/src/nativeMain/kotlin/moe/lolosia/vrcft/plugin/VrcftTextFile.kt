package moe.lolosia.vrcft.plugin

import kotlinx.cinterop.*
import platform.posix.*

/** 插件内部共用的轻量文本文件读写、目录创建与日志尾部读取。 */
@OptIn(ExperimentalForeignApi::class)
internal object VrcftTextFile {

    fun readText(path: String, maxBytes: Int = 4 * 1024 * 1024): String? {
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
                if (total > maxBytes) return null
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

    fun writeText(path: String, text: String): Boolean = writeBytes(path, text.encodeToByteArray())

    /** 读取文件全部字节；文件不存在或超过 [maxBytes] 返回 null。 */
    fun readBytes(path: String, maxBytes: Int): ByteArray? {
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
                if (total > maxBytes) return null
            }
            val result = ByteArray(total)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
            return result
        } finally {
            fclose(file)
        }
    }

    /** 先写临时文件再改名，避免宿主读到写了一半的命令文件。 */
    fun writeTextAtomic(path: String, text: String): Boolean {
        val temp = "$path.tmp"
        if (!writeText(temp, text)) {
            remove(temp)
            return false
        }
        if (rename(temp, path) != 0) {
            remove(temp)
            return false
        }
        return true
    }

    /** 文件字节数；文件不存在返回 -1。 */
    fun fileSize(path: String): Long {
        val file = fopen(path, "rb") ?: return -1L
        try {
            if (fseek(file, 0, SEEK_END) != 0) return -1L
            return ftell(file).coerceAtLeast(0).toLong()
        } finally {
            fclose(file)
        }
    }

    fun writeBytes(path: String, bytes: ByteArray): Boolean {
        val file = fopen(path, "wb") ?: return false
        try {
            if (bytes.isEmpty()) return true
            val written = bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1u, bytes.size.toULong(), file).toInt()
            }
            return written == bytes.size
        } finally {
            fclose(file)
        }
    }

    fun mkdirs(path: String) {
        var current = ""
        path.replace('\\', '/').split('/').filter { it.isNotEmpty() }.forEach { part ->
            current = if (current.isEmpty()) part else "$current/$part"
            if (current.endsWith(":")) return@forEach
            mkdir(current)
        }
    }

    /** 读取文件末尾最多 [maxBytes] 字节并返回最后 [maxLines] 行非空文本；文件不存在返回空列表。 */
    fun readTail(path: String, maxBytes: Int, maxLines: Int): List<String> {
        if (path.isBlank()) return emptyList()
        val file = fopen(path, "rb") ?: return emptyList()
        try {
            if (fseek(file, 0, SEEK_END) != 0) return emptyList()
            val total = ftell(file)
            if (total <= 0) return emptyList()
            val start = if (total > maxBytes) total - maxBytes else 0
            if (fseek(file, start, SEEK_SET) != 0) return emptyList()
            val length = total - start
            val buffer = ByteArray(length)
            val read = buffer.usePinned { pinned ->
                fread(pinned.addressOf(0), 1u, length.toULong(), file).toInt()
            }
            if (read <= 0) return emptyList()
            return buffer.copyOf(read).decodeToString()
                .split('\n')
                .map { it.trimEnd('\r') }
                .filter { it.isNotBlank() }
                .takeLast(maxLines)
        } finally {
            fclose(file)
        }
    }
}
