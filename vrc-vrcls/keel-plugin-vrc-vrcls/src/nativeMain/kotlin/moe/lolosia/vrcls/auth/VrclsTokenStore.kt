package moe.lolosia.vrcls.auth

import moe.lolosia.vrcls.platform.WinFile

/**
 * VRCLS 令牌与账号摘要的持久化：DPAPI 加密后写入插件数据目录的 `vrcls-auth.bin`。
 *
 * 文件只包含访问/刷新令牌与展示用用户名、登录模式，不保存密码；读写失败时静默降级为未登录。
 */
internal class VrclsTokenStore(private val path: String) {

    data class Session(
        val accessToken: String = "",
        val refreshToken: String = "",
        val username: String = "",
        val authMode: String = "none",
    )

    fun save(session: Session): Boolean {
        val text = buildString {
            appendLine("access_token=${session.accessToken}")
            appendLine("refresh_token=${session.refreshToken}")
            appendLine("username=${session.username}")
            appendLine("auth_mode=${session.authMode}")
        }.trimEnd()
        val encrypted = Dpapi.protect(text.encodeToByteArray()) ?: return false
        return WinFile.writeBytes(path, encrypted)
    }

    fun load(): Session? {
        val encrypted = WinFile.readBytes(path) ?: return null
        val plain = Dpapi.unprotect(encrypted) ?: return null
        val values = linkedMapOf<String, String>()
        plain.decodeToString().lineSequence().forEach { line ->
            val index = line.indexOf('=')
            if (index <= 0) return@forEach
            val name = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            if (name.isNotEmpty()) values[name] = value
        }
        val access = values["access_token"].orEmpty()
        val refresh = values["refresh_token"].orEmpty()
        if (access.isEmpty() && refresh.isEmpty()) return null
        return Session(
            accessToken = access,
            refreshToken = refresh,
            username = values["username"].orEmpty(),
            authMode = values["auth_mode"]?.takeIf { it.isNotEmpty() } ?: "account",
        )
    }

    fun clear() {
        WinFile.delete(path)
    }
}
