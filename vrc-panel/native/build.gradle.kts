/*
 * 原生 DLL 的构建入口。
 *
 * C++ 源码不在 Gradle 的源码集里，这里只负责调 CMake；
 * 产物在 native/build/cmake/Release/，由 keel-plugin-vrcpanel 的资源同步任务取走。
 */
import java.io.File

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val cmakeSource = layout.projectDirectory
val cmakeBuild = layout.buildDirectory.dir("cmake")
val releaseDir = cmakeBuild.map { it.dir("Release") }

/**
 * 找 cmake 可执行文件：-Pnative.cmake > CMAKE 环境变量 > PATH > Visual Studio 自带 CMake。
 * 本机 VS 自带 cmake 默认不在 PATH 里，必须显式回退。
 */
fun cmakeExecutable(): String {
    (findProperty("native.cmake") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    System.getenv("CMAKE")?.takeIf { it.isNotBlank() }?.let { return it }
    val fromPath = System.getenv("PATH").orEmpty()
        .split(File.pathSeparator)
        .map { File(it, "cmake.exe") }
        .firstOrNull { it.isFile }
    if (fromPath != null) return fromPath.absolutePath
    val roots = listOfNotNull(
        System.getenv("ProgramFiles"),
        System.getenv("ProgramFiles(x86)"),
        "C:\\Program Files",
        "C:\\Program Files (x86)",
        "D:\\Program Files",
        "D:\\Program Files (x86)",
    )
    val editions = listOf("Community", "Professional", "Enterprise", "BuildTools")
    for (root in roots) {
        for (major in listOf("18", "17")) {
            for (edition in editions) {
                val candidate = File(
                    root,
                    "Microsoft Visual Studio/$major/$edition/Common7/IDE/CommonExtensions/Microsoft/CMake/CMake/bin/cmake.exe",
                )
                if (candidate.isFile) return candidate.absolutePath
            }
        }
    }
    return "cmake"
}

/** 当前 cmake 支持的生成器列表（用于避免 VS 版本与 cmake 版本不匹配）。 */
fun cmakeSupportedGenerators(cmakePath: String): String = try {
    val process = ProcessBuilder(cmakePath, "--help").redirectErrorStream(true).start()
    val text = process.inputStream.bufferedReader().readText()
    process.waitFor()
    text
} catch (_: Exception) {
    ""
}

/** 按本机已安装的 Visual Studio 选生成器；可用 -Pnative.generator 覆盖。 */
fun visualStudioGenerator(): String {
    (findProperty("native.generator") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    System.getenv("CMAKE_GENERATOR")?.takeIf { it.isNotBlank() }?.let { return it }
    val roots = listOfNotNull(
        System.getenv("ProgramFiles(x86)"),
        System.getenv("ProgramFiles"),
        "C:\\Program Files (x86)",
        "C:\\Program Files",
        "D:\\Program Files (x86)",
        "D:\\Program Files",
    )
    val candidates = buildList {
        if (roots.any { File(it, "Microsoft Visual Studio/18").isDirectory }) {
            add("Visual Studio 18 2026")
        }
        if (roots.any { File(it, "Microsoft Visual Studio/2022").isDirectory } ||
            File("C:\\Program Files (x86)/Microsoft Visual Studio/2019").isDirectory
        ) {
            add("Visual Studio 17 2022")
        }
    }
    val supported = cmakeSupportedGenerators(cmake)
    return candidates.firstOrNull { supported.contains(it) } ?: "Visual Studio 17 2022"
}

val cmake by lazy { cmakeExecutable() }
val generator by lazy { visualStudioGenerator() }

val thirdpartyManifest = rootProject.file("tools/thirdparty/manifest.json")
val thirdpartyCache = rootProject.layout.projectDirectory.dir(".cache/thirdparty")
val thirdpartyVersions = (groovy.json.JsonSlurper().parse(thirdpartyManifest) as Map<*, *>)["libraries"] as Map<*, *>
fun thirdpartyVersion(lib: String): String = (thirdpartyVersions[lib] as Map<*, *>)["version"] as String

val fetchThirdparty by tasks.registering(Exec::class) {
    group = "native"
    description = "按 tools/thirdparty/manifest.json 下载并校验 RmlUi/FreeType/OpenVR"
    workingDir = rootProject.projectDir
    inputs.file(thirdpartyManifest)
    inputs.file(rootProject.file("tools/thirdparty/fetch.ps1"))
    outputs.dirs(
        thirdpartyCache.dir("rmlui/${thirdpartyVersion("rmlui")}"),
        thirdpartyCache.dir("freetype/${thirdpartyVersion("freetype")}"),
        thirdpartyCache.dir("openvr/${thirdpartyVersion("openvr")}"),
    )
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch.ps1").absolutePath,
        "-Name", "rmlui,freetype,openvr",
    )
}

val nativeConfigure by tasks.registering(Exec::class) {
    group = "native"
    description = "用 CMake 配置原生工程（Visual Studio / x64）"
    onlyIf { isWindows }
    dependsOn(fetchThirdparty)
    inputs.file(cmakeSource.file("CMakeLists.txt"))
    outputs.file(cmakeBuild.map { it.file("CMakeCache.txt") })
    commandLine(
        cmake,
        "-S", cmakeSource.asFile.absolutePath,
        "-B", cmakeBuild.get().asFile.absolutePath,
        "-G", generator,
        "-A", "x64",
        "-DVRCP_THIRDPARTY_DIR=${thirdpartyCache.asFile.absolutePath}",
    )
}

val nativeBuild by tasks.registering(Exec::class) {
    group = "native"
    description = "编译原生 DLL（Release）"
    onlyIf { isWindows }
    dependsOn(nativeConfigure)
    inputs.file(cmakeSource.file("CMakeLists.txt"))
    inputs.dir(cmakeSource.dir("src"))
    inputs.dir(cmakeSource.dir("include"))
    inputs.dir(cmakeSource.dir("tools"))
    outputs.dir(releaseDir)
    commandLine(
        cmake,
        "--build", cmakeBuild.get().asFile.absolutePath,
        "--config", "Release",
    )
}
