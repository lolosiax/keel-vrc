package moe.lolosia.vrcpanel.auth

import moe.lolosia.vrcpanel.platform.WinFile

/**
 * VRChat 会话 Cookie 的持久化：DPAPI 加密后写入插件数据目录的 `session.bin`。
 *
 * 文件内容只包含 Cookie 键值与分隔换行，不包含账号密码；读写失败时静默降级为未登录。
 */
internal class SessionStore(private val path: String) {

    fun exists(): Boolean = WinFile.exists(path)

    fun save(cookies: Map<String, String>): Boolean {
        if (cookies.isEmpty()) return false
        val text = cookies.entries.joinToString("\n") { "${it.key}=${it.value}" }
        val encrypted = Dpapi.protect(text.encodeToByteArray()) ?: return false
        return WinFile.writeBytes(path, encrypted)
    }

    fun load(): Map<String, String>? {
        val encrypted = WinFile.readBytes(path) ?: return null
        val plain = Dpapi.unprotect(encrypted) ?: return null
        val cookies = linkedMapOf<String, String>()
        plain.decodeToString().lineSequence().forEach { line ->
            val index = line.indexOf('=')
            if (index <= 0) return@forEach
            val name = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) cookies[name] = value
        }
        return cookies.ifEmpty { null }
    }

    fun clear() {
        WinFile.delete(path)
    }
}
