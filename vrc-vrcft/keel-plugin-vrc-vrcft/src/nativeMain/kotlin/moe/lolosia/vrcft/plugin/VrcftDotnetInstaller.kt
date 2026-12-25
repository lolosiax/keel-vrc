package moe.lolosia.vrcft.plugin

import kotlin.concurrent.Volatile
import kotlinx.cinterop.*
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
import platform.windows.TerminateProcess
import platform.windows.WAIT_OBJECT_0
import platform.windows.WAIT_TIMEOUT
import platform.windows.WaitForSingleObject

/**
 * 运行 .NET 运行时安装脚本（PowerShell：下载→校验 SHA-512→解压到本地目录）的受控子进程。
 *
 * 安装过程中轮询部分下载文件大小供 UI 展示进度；停止或禁用插件时可终止该子进程。
 */
@OptIn(ExperimentalForeignApi::class)
internal class VrcftDotnetInstaller(
    private val scriptPath: String,
    private val targetDir: String,
    private val partFile: String,
) {
    @Volatile
    private var handle: HANDLE? = null

    @Volatile
    var pid: Int = 0
        private set

    class WaitResult(val done: Boolean, val exitCode: Int)

    /** 启动 PowerShell 安装脚本；成功返回空串，失败返回可展示错误。 */
    fun start(): String {
        val command = listOf(
            powershellPath(),
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            scriptPath,
            "-Url",
            VrcftDotnet.RUNTIME_URL,
            "-Sha512",
            VrcftDotnet.RUNTIME_SHA512,
            "-TargetDir",
            targetDir,
            "-PartFile",
            partFile,
        )
        return launch(command)
    }

    /** 已下载的 zip 字节数（用于估算进度）。 */
    fun downloadedBytes(): Long {
        val file = fopen(partFile, "rb") ?: return 0L
        try {
            if (fseek(file, 0, SEEK_END) != 0) return 0L
            return ftell(file).coerceAtLeast(0).toLong()
        } finally {
            fclose(file)
        }
    }

    /** 最多等待 [timeoutMs] 毫秒；进程退出时返回 done=true 与退出码。 */
    fun poll(timeoutMs: UInt): WaitResult {
        val current = handle ?: return WaitResult(done = true, exitCode = -1)
        val waited = WaitForSingleObject(current, timeoutMs)
        if (waited == WAIT_TIMEOUT.toUInt()) return WaitResult(done = false, exitCode = 0)
        if (waited != WAIT_OBJECT_0) return WaitResult(done = true, exitCode = -1)
        val code = memScoped {
            val value = alloc<DWORDVar>()
            if (GetExitCodeProcess(current, value.ptr) != 0) value.value.toInt() else -1
        }
        return WaitResult(done = true, exitCode = code)
    }

    /** 终止并关闭子进程（取消安装或收尾时调用）。 */
    fun cancel() {
        val current = handle
        handle = null
        if (current != null) {
            TerminateProcess(current, 1u)
            WaitForSingleObject(current, 2000u)
            CloseHandle(current)
        }
        pid = 0
    }

    /** CreateProcessW 传了 lpApplicationName 时不会按 PATH 搜索，必须给出 powershell.exe 的完整路径。 */
    private fun powershellPath(): String {
        val root = getenv("SystemRoot")?.toKString()?.trim()?.trimEnd('\\', '/')
            ?.takeIf { it.isNotEmpty() } ?: "C:\\Windows"
        return "$root\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"
    }

    private fun launch(args: List<String>): String = memScoped {
        val startup = alloc<STARTUPINFOW>()
        startup.cb = sizeOf<STARTUPINFOW>().toUInt()
        val info = alloc<PROCESS_INFORMATION>()
        val application = args.first()
        val commandLine = args.joinToString(" ") { arg -> "\"$arg\"" }
        val ok = CreateProcessW(
            lpApplicationName = application.wcstr.ptr,
            lpCommandLine = commandLine.wcstr.ptr,
            lpProcessAttributes = null,
            lpThreadAttributes = null,
            bInheritHandles = 0,
            dwCreationFlags = CREATE_NO_WINDOW.toUInt(),
            lpEnvironment = null,
            lpCurrentDirectory = null,
            lpStartupInfo = startup.ptr,
            lpProcessInformation = info.ptr,
        )
        if (ok == 0) return@memScoped "启动 PowerShell 失败（GetLastError=${GetLastError()}）"
        CloseHandle(info.hThread)
        val process = info.hProcess ?: return@memScoped "启动 PowerShell 失败：未返回进程句柄"
        handle = process
        pid = info.dwProcessId.toInt()
        ""
    }
}
