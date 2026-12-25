package moe.lolosia.vrcft.plugin

import kotlinx.cinterop.*
import platform.posix.getenv
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FindClose
import platform.windows.FindFirstFileW
import platform.windows.FindNextFileW
import platform.windows.GetFileAttributesW
import platform.windows.INVALID_FILE_ATTRIBUTES
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.WIN32_FIND_DATAW

/**
 * 薄 C# 宿主所需的 .NET 运行时（Microsoft.NETCore.App 10.x）探测与本地安装约定。
 *
 * 宿主是 framework-dependent；优先复用机器上已有的 .NET 10 运行时，
 * 缺失时由插件下载固定版本运行时 zip 并解压到插件 dataDir 下的 dotnet/ 目录。
 */
@OptIn(ExperimentalForeignApi::class)
internal object VrcftDotnet {

    const val RUNTIME_MAJOR = 10
    const val RUNTIME_VERSION = "10.0.16"
    const val RUNTIME_URL =
        "https://builds.dotnet.microsoft.com/dotnet/Runtime/10.0.16/dotnet-runtime-10.0.16-win-x64.zip"
    const val RUNTIME_SHA512 =
        "49d59abed15d08c1369a9b8b4441dc472ef95a915d38c0c1090d0b2d6b5fa9e430cf4e6a410629afeab54dac4b3b0d102ebcdc07ae3930f5954dcf8fe0c30858"
    const val RUNTIME_ZIP_BYTES = 36_983_775L

    const val HOST_DLL = "VrcftHost.dll"
    const val INSTALL_SCRIPT = "dotnet-runtime.ps1"

    class Install(
        val dotnetExe: String,
        val version: String,
        val local: Boolean,
    )

    fun localDir(dataDir: String): String = "$dataDir\\dotnet"

    fun installPartFile(dataDir: String): String = "$dataDir\\dotnet-runtime.zip.part"

    /** 查找可用 .NET 运行时：先看插件本地安装，再看环境变量与系统安装路径。 */
    fun findInstalled(dataDir: String): Install? {
        val localRoot = localDir(dataDir)
        candidates(localRoot).forEach { root ->
            val install = probeRoot(root) ?: return@forEach
            return Install(install.dotnetExe, install.version, root == localRoot)
        }
        return null
    }

    /** 只检查插件本地安装目录（下载解压后确认用）。 */
    fun findLocal(dataDir: String): Install? {
        val install = probeRoot(localDir(dataDir)) ?: return null
        return Install(install.dotnetExe, install.version, local = true)
    }

    private fun candidates(localRoot: String): List<String> = buildList {
        add(localRoot)
        envDir("DOTNET_ROOT")?.let { add(it) }
        envDir("ProgramFiles")?.let { add("$it\\dotnet") }
        envDir("ProgramFiles(x86)")?.let { add("$it\\dotnet") }
        envDir("LOCALAPPDATA")?.let { add("$it\\Microsoft\\dotnet") }
    }.distinct()

    private fun envDir(name: String): String? =
        getenv(name)?.toKString()?.trim()?.trimEnd('\\', '/')?.takeIf { it.isNotEmpty() }

    private fun probeRoot(root: String): Install? {
        val exe = "$root\\dotnet.exe"
        if (!fileExists(exe)) return null
        val shared = "$root\\shared\\Microsoft.NETCore.App"
        if (!isDirectory(shared)) return null
        val version = findRuntimeVersion(shared) ?: return null
        return Install(exe, version, local = false)
    }

    /** 在 shared/Microsoft.NETCore.App 下找第一个 `10.*` 版本目录。 */
    private fun findRuntimeVersion(sharedDir: String): String? = memScoped {
        val data = alloc<WIN32_FIND_DATAW>()
        val pattern = "$sharedDir\\$RUNTIME_MAJOR.*"
        val handle = FindFirstFileW(pattern.wcstr.ptr, data.ptr)
        if (handle == null || handle == INVALID_HANDLE_VALUE) return@memScoped null
        try {
            while (true) {
                val isDir = (data.dwFileAttributes and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
                if (isDir) {
                    val name = data.cFileName.toKString()
                    if (name.startsWith("$RUNTIME_MAJOR.")) return@memScoped name
                }
                if (FindNextFileW(handle, data.ptr) == 0) break
            }
            null
        } finally {
            FindClose(handle)
        }
    }

    private fun attributes(path: String): UInt = memScoped { GetFileAttributesW(path.wcstr.ptr) }

    private fun fileExists(path: String): Boolean = attributes(path) != INVALID_FILE_ATTRIBUTES

    private fun isDirectory(path: String): Boolean {
        val attrs = attributes(path)
        return attrs != INVALID_FILE_ATTRIBUTES && (attrs and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
    }
}
