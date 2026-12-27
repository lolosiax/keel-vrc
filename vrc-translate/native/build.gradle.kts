/*
 * 原生 DLL 的构建入口。
 *
 * C++ 源码不在 Gradle 的源码集里，这里只负责调 CMake；
 * 产物在 native/build/cmake/Release/，由 keel-plugin-vrc-translate 的资源同步任务取走。
 */
import java.io.File

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val cmakeSource = layout.projectDirectory
val cmakeBuild = layout.buildDirectory.dir("cmake")
val releaseDir = cmakeBuild.map { it.dir("Release") }

/** 按本机已安装的 Visual Studio 选生成器；可用 -Pnative.generator 覆盖。 */
fun visualStudioGenerator(): String {
    (findProperty("native.generator") as String?)?.takeIf { it.isNotBlank() }?.let { return it }
    System.getenv("CMAKE_GENERATOR")?.takeIf { it.isNotBlank() }?.let { return it }
    val roots = listOfNotNull(
        System.getenv("ProgramFiles(x86)"),
        System.getenv("ProgramFiles"),
        "C:\\Program Files (x86)",
        "C:\\Program Files",
    )
    if (roots.any { File(it, "Microsoft Visual Studio/18").isDirectory }) {
        return "Visual Studio 18 2026"
    }
    return "Visual Studio 17 2022"
}

val thirdpartyManifest = rootProject.file("tools/thirdparty/manifest.json")
val thirdpartyCache = rootProject.layout.projectDirectory.dir(".cache/thirdparty")
val thirdpartyVersions = (groovy.json.JsonSlurper().parse(thirdpartyManifest) as Map<*, *>)["libraries"] as Map<*, *>
fun thirdpartyVersion(lib: String): String = (thirdpartyVersions[lib] as Map<*, *>)["version"] as String

val fetchThirdparty by tasks.registering(Exec::class) {
    group = "native"
    description = "按 tools/thirdparty/manifest.json 下载并校验 nlohmann/json"
    workingDir = rootProject.projectDir
    inputs.file(thirdpartyManifest)
    inputs.file(rootProject.file("tools/thirdparty/fetch.ps1"))
    outputs.dir(thirdpartyCache.dir("nlohmann-json/${thirdpartyVersion("nlohmann-json")}"))
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch.ps1").absolutePath,
        "-Name", "nlohmann-json",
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
        "cmake",
        "-S", cmakeSource.asFile.absolutePath,
        "-B", cmakeBuild.get().asFile.absolutePath,
        "-G", visualStudioGenerator(),
        "-A", "x64",
        "-DOVRT_THIRDPARTY_DIR=${thirdpartyCache.asFile.absolutePath}",
    )
}

val nativeBuild by tasks.registering(Exec::class) {
    group = "native"
    description = "编译原生 DLL（Release）"
    onlyIf { isWindows }
    dependsOn(nativeConfigure)
    inputs.dir(cmakeSource.dir("src"))
    inputs.dir(cmakeSource.dir("include"))
    outputs.dir(releaseDir)
    commandLine(
        "cmake",
        "--build", cmakeBuild.get().asFile.absolutePath,
        "--config", "Release",
    )
}
