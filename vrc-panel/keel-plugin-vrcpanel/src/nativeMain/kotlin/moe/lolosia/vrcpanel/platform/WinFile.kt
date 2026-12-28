package moe.lolosia.vrcpanel.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.remove

/**
 * 插件侧最小文件读写（POSIX FILE*，路径按 UTF-8 传给 CRT）。
 *
 * 只覆盖 DPAPI 会话文件与 VRChat OSC 参数 JSON：整个读 / 整个写 / 删除，不做通用 IO 抽象。
 */
@OptIn(ExperimentalForeignApi::class)
internal object WinFile {

    fun exists(path: String): Boolean {
        val file = fopen(path, "rb") ?: return false
        fclose(file)
        return true
    }

    fun readBytes(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            val chunks = mutableListOf<ByteArray>()
            var total = 0
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = buffer.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1uL, buffer.size.toULong(), file).toInt()
                }
                if (read <= 0) break
                chunks += buffer.copyOf(read)
                total += read
                if (total > 8 * 1024 * 1024) return null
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

    fun writeBytes(path: String, bytes: ByteArray): Boolean {
        val file = fopen(path, "wb") ?: return false
        try {
            if (bytes.isEmpty()) return true
            val written = bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1uL, bytes.size.toULong(), file).toInt()
            }
            return written == bytes.size
        } finally {
            fclose(file)
        }
    }

    fun delete(path: String): Boolean = remove(path) == 0
}
