package moe.lolosia.vrcft.host

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.*
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcft.util.VrcftTextFile
import platform.posix.*
import platform.windows.CREATE_NO_WINDOW
import platform.windows.CloseHandle
import platform.windows.CreateProcessW
import platform.windows.DWORDVar
import platform.windows.GetCurrentProcessId
import platform.windows.GetExitCodeProcess
import platform.windows.GetLastError
import platform.windows.HANDLE
import platform.windows.PROCESS_INFORMATION
import platform.windows.STARTUPINFOW
import platform.windows.STILL_ACTIVE
import platform.windows.TerminateProcess
import platform.windows.WAIT_OBJECT_0
import platform.windows.WAIT_TIMEOUT
import platform.windows.WaitForSingleObject

/**
 * 内嵌 VRCFT 无头宿主进程：用 dotnet.exe 启动 VrcftHost.dll（加载官方 VRCFaceTracking.Core）。
 *
 * 不读写 VRCFT 的 LocalSettings.json，OSC 端口与配置目录均通过启动参数传入。
 * 停止时写 stop 文件请求宿主优雅退出（结束追踪线程、清理模块与校准），超时再强制结束进程；
 * 同时把父进程 pid 传给宿主，Keel 宿主被强杀时由宿主自行退出，避免残留 dotnet 进程。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrcftRuntime(
    private val dotnetExe: String,
    private val hostDllPath: String,
    val logFile: String,
    private val workingDir: String,
    private val imageDir: String,
    private val registryDir: String,
    private val stopFile: String,
    val outPort: Int,
    val inPort: Int,
) {
    private val statusFile: String = statusFilePath(workingDir)
    private var handle: HANDLE? = null

    @Volatile
    var pid: Int = 0
        private set

    @Volatile
    private var launched: Boolean = false

    /** 启动内嵌 VRCFT 宿主；成功返回空串，失败返回可展示错误。不修改 VRCFT 的 LocalSettings.json。 */
    fun start(): String {
        if (launched) return ""
        // 清掉上一轮遗留的 stop 文件，避免新宿主启动后立即退出
        remove(stopFile)
        val launchError = launchProcess()
        if (launchError.isNotBlank()) return launchError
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

    /** 先写 stop 文件等宿主优雅退出；超过等待时限仍未退出则 TerminateProcess 并关闭句柄。 */
    fun stop() {
        val current = handle
        val wasAlive = launched && current != null && isRunning()
        handle = null
        if (current != null) {
            val requested = VrcftTextFile.writeText(stopFile, "stop")
            var exited = false
            if (requested) {
                val deadline = TimeSource.Monotonic.markNow() + GRACEFUL_WAIT_MS.milliseconds
                while (true) {
                    val wait = WaitForSingleObject(current, STOP_POLL_MS)
                    if (wait == WAIT_OBJECT_0) {
                        exited = true
                        break
                    }
                    if (wait != WAIT_TIMEOUT.toUInt()) break
                    if (deadline.hasPassedNow()) break
                }
            } else {
                Log.warn("写入 VRCFT 停止文件失败：$stopFile")
            }
            if (!exited) {
                Log.warn("内嵌 VRCFT 未在 ${GRACEFUL_WAIT_MS}ms 内优雅退出，强制终止（PID=$pid）")
                TerminateProcess(current, 1u)
                WaitForSingleObject(current, FORCE_WAIT_MS)
            }
            CloseHandle(current)
        }
        if (launched) {
            launched = false
            // 进程已经自己退出（崩溃）时不再打印“已停止”，由插件侧记录异常退出
            if (wasAlive) Log.info("内嵌 VRCFT 已停止（PID=$pid）")
        }
        pid = 0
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
        val commandLine = "\"$dotnetExe\" \"$hostDllPath\" --log-file \"$logFile\" --image-dir \"$imageDir\"" +
            " --registry-dir \"$registryDir\" --out-port $outPort --in-port $inPort --address 127.0.0.1" +
            " --stop-file \"$stopFile\" --status-file \"$statusFile\"" +
            " --parent-pid ${GetCurrentProcessId()}"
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
        private const val STOP_POLL_MS = 50u
        private const val GRACEFUL_WAIT_MS = 2500
        private const val FORCE_WAIT_MS = 1000u

        private const val STOP_FILE_NAME = "vrcft-host.stop"
        private const val STATUS_FILE_NAME = "host-status.json"

        fun stopFilePath(dir: String): String = "$dir\\$STOP_FILE_NAME"

        fun statusFilePath(dir: String): String = "$dir\\$STATUS_FILE_NAME"
    }
}
