package moe.lolosia.vrcft.plugin

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
import moe.lolosia.keel.api.Log
import platform.posix.*
import platform.windows.CREATE_NO_WINDOW
import platform.windows.CloseHandle
import platform.windows.CreateProcessW
import platform.windows.DWORDVar
import platform.windows.GetExitCodeProcess
import platform.windows.GetLastError
import platform.windows.HANDLE
import platform.windows.PROCESS_INFORMATION
import platform.windows.STARTUPINFOW
import platform.windows.STILL_ACTIVE
import platform.windows.TerminateProcess
import platform.windows.WaitForSingleObject

/**
 * 内嵌 VRCFT 无头宿主进程：用 dotnet.exe 启动 VrcftHost.dll（加载官方 VRCFaceTracking.Core）。
 *
 * 启动前把插件分配的 OSC 端口写入 VRCFT 配置并备份原值；停止时结束进程并恢复配置。
 * 运行期间可向 VRCFT 的 OSC 输入端口发送 `/avatar/change` 等控制消息。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrcftRuntime(
    private val dotnetExe: String,
    private val hostDllPath: String,
    val logFile: String,
    private val workingDir: String,
    val outPort: Int,
    val inPort: Int,
) {
    private var handle: HANDLE? = null
    private var configBackup: VrcftSettingsFile.Backup? = null

    @Volatile
    var pid: Int = 0
        private set

    @Volatile
    private var launched: Boolean = false

    /** 启动内嵌 VRCFT 宿主；成功返回空串，失败返回可展示错误。 */
    fun start(): String {
        if (launched) return ""
        val (backup, error) = VrcftSettingsFile.applyPorts(outPort, inPort)
        if (backup == null || error.isNotBlank()) return error.ifBlank { "写入 VRCFT 配置失败" }
        configBackup = backup
        val launchError = launchProcess()
        if (launchError.isNotBlank()) {
            VrcftSettingsFile.restore(backup)
            configBackup = null
            return launchError
        }
        launched = true
        return ""
    }

    fun isRunning(): Boolean {
        if (!launched) return false
        val current = handle ?: return false
        return memScoped {
            val code = alloc<DWORDVar>()
            GetExitCodeProcess(current, code.ptr) != 0 && code.value == STILL_ACTIVE
        }
    }

    /** 结束进程（先 TerminateProcess 再有限等待）并恢复 VRCFT 的 OSC 端口配置。 */
    fun stop() {
        val current = handle
        handle = null
        if (current != null) {
            TerminateProcess(current, 1u)
            WaitForSingleObject(current, STOP_WAIT_MS)
            CloseHandle(current)
        }
        if (launched) {
            launched = false
            Log.info("内嵌 VRCFT 已停止（PID=$pid）")
        }
        pid = 0
        val backup = configBackup
        configBackup = null
        if (backup != null) VrcftSettingsFile.restore(backup)
    }

    /** 把当前模型 id 作为 `/avatar/change` 发给 VRCFT，让其按模型参数表映射参数名。 */
    fun sendAvatarChange(avatarId: String): Boolean {
        if (avatarId.isBlank()) return false
        val packet = encodeString("/avatar/change") + encodeString(",s") + encodeString(avatarId)
        return sendUdp(packet)
    }

    /** 让 VRCFT 忽略模型参数表、强制发送全部参数（拿不到模型信息时的兜底）。 */
    fun sendForceRelevant(): Boolean {
        val packet = encodeString("/vrcft/settings/forceRelevant") + encodeString(",T")
        return sendUdp(packet)
    }

    private fun launchProcess(): String = memScoped {
        val startup = alloc<STARTUPINFOW>()
        startup.cb = sizeOf<STARTUPINFOW>().toUInt()
        val info = alloc<PROCESS_INFORMATION>()
        val commandLine = "\"$dotnetExe\" \"$hostDllPath\" --log-file \"$logFile\""
        val ok = CreateProcessW(
            lpApplicationName = dotnetExe.wcstr.ptr,
            lpCommandLine = commandLine.wcstr.ptr,
            lpProcessAttributes = null,
            lpThreadAttributes = null,
            bInheritHandles = 0,
            // 宿主是控制台程序，无窗口创建避免弹出控制台窗口
            dwCreationFlags = CREATE_NO_WINDOW.toUInt(),
            lpEnvironment = null,
            lpCurrentDirectory = workingDir.wcstr.ptr,
            lpStartupInfo = startup.ptr,
            lpProcessInformation = info.ptr,
        )
        if (ok == 0) return@memScoped "启动内嵌 VRCFT 失败（GetLastError=${GetLastError()}）"
        CloseHandle(info.hThread)
        val process = info.hProcess
        if (process == null) return@memScoped "启动内嵌 VRCFT 失败：未返回进程句柄"
        handle = process
        pid = info.dwProcessId.toInt()
        ""
    }

    private fun sendUdp(packet: ByteArray): Boolean {
        if (packet.isEmpty()) return false
        if (!memScoped {
                val data = alloc<WSADATA>()
                WSAStartup(0x0202u, data.ptr) == 0
            }
        ) return false
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd.toLong() < 0) return false
        try {
            return memScoped {
                val destination = alloc<sockaddr_in>()
                memset(destination.ptr, 0, sizeOf<sockaddr_in>().convert())
                destination.sin_family = AF_INET.convert()
                destination.sin_port = htons(inPort.toShort()).toUShort()
                destination.sin_addr.S_un.S_addr = inet_addr("127.0.0.1").convert()
                val sent = packet.usePinned { pinned ->
                    sendto(
                        fd,
                        pinned.addressOf(0),
                        packet.size,
                        0,
                        destination.ptr.reinterpret(),
                        sizeOf<sockaddr_in>().toInt(),
                    )
                }
                sent >= 0
            }
        } finally {
            closesocket(fd)
        }
    }

    private fun encodeString(text: String): ByteArray {
        val bytes = text.encodeToByteArray()
        // 至少补 1 个 NUL 并补齐到 4 字节边界
        val out = ByteArray(bytes.size + (4 - bytes.size % 4))
        bytes.copyInto(out)
        return out
    }

    companion object {
        private val STOP_WAIT_MS = 3000u
    }
}
