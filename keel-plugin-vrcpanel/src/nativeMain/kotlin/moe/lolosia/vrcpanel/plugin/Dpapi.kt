package moe.lolosia.vrcpanel.plugin

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.windows.CryptProtectData
import platform.windows.CryptUnprotectData
import platform.windows.DATA_BLOB
import platform.windows.LocalFree

/**
 * Windows DPAPI 加解密（当前用户范围）。
 *
 * VRChat 会话 Cookie 只允许以 DPAPI 密文落盘；解密失败按没有会话处理，不尝试任何外部凭据源。
 */
@OptIn(ExperimentalForeignApi::class)
internal object Dpapi {

    private const val UI_FORBIDDEN = 0x1u
    private val entropyBytes = "vrc-panel.session.v1".encodeToByteArray()

    fun protect(plain: ByteArray): ByteArray? {
        if (plain.isEmpty()) return null
        return memScoped {
            plain.usePinned { plainPinned ->
                entropyBytes.usePinned { entropyPinned ->
                    val input = alloc<DATA_BLOB>()
                    input.cbData = plain.size.toUInt()
                    input.pbData = plainPinned.addressOf(0).reinterpret()
                    val entropy = alloc<DATA_BLOB>()
                    entropy.cbData = entropyBytes.size.toUInt()
                    entropy.pbData = entropyPinned.addressOf(0).reinterpret()
                    val output = alloc<DATA_BLOB>()
                    val ok = CryptProtectData(
                        input.ptr,
                        null,
                        entropy.ptr,
                        null,
                        null,
                        UI_FORBIDDEN,
                        output.ptr,
                    )
                    if (ok == 0) return@memScoped null
                    val bytes = copyAndFree(output)
                    bytes
                }
            }
        }
    }

    fun unprotect(cipher: ByteArray): ByteArray? {
        if (cipher.isEmpty()) return null
        return memScoped {
            cipher.usePinned { cipherPinned ->
                entropyBytes.usePinned { entropyPinned ->
                    val input = alloc<DATA_BLOB>()
                    input.cbData = cipher.size.toUInt()
                    input.pbData = cipherPinned.addressOf(0).reinterpret()
                    val entropy = alloc<DATA_BLOB>()
                    entropy.cbData = entropyBytes.size.toUInt()
                    entropy.pbData = entropyPinned.addressOf(0).reinterpret()
                    val output = alloc<DATA_BLOB>()
                    val ok = CryptUnprotectData(
                        input.ptr,
                        null,
                        entropy.ptr,
                        null,
                        null,
                        UI_FORBIDDEN,
                        output.ptr,
                    )
                    if (ok == 0) return@memScoped null
                    val bytes = copyAndFree(output)
                    bytes
                }
            }
        }
    }

    private fun copyAndFree(blob: DATA_BLOB): ByteArray? {
        val data = blob.pbData ?: return null
        val size = blob.cbData.toInt()
        if (size <= 0) {
            LocalFree(blob.pbData?.reinterpret())
            return null
        }
        val bytes = data.readBytes(size)
        LocalFree(blob.pbData?.reinterpret())
        return bytes
    }
}
