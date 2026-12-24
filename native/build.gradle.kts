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
    if (roots.any { File(it, "Microsoft Visual Studio/18").isDirectory }) {
        return "Visual Studio 18 2026"
    }
    return "Visual Studio 17 2022"
}

val cmake by lazy { cmakeExecutable() }
val generator by lazy { visualStudioGenerator() }

val nativeConfigure by tasks.registering(Exec::class) {
    group = "native"
    description = "用 CMake 配置原生工程（Visual Studio / x64）"
    onlyIf { isWindows }
    inputs.file(cmakeSource.file("CMakeLists.txt"))
    outputs.file(cmakeBuild.map { it.file("CMakeCache.txt") })
    commandLine(
        cmake,
        "-S", cmakeSource.asFile.absolutePath,
        "-B", cmakeBuild.get().asFile.absolutePath,
        "-G", generator,
        "-A", "x64",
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
    inputs.dir(cmakeSource.dir("third_party"))
    outputs.dir(releaseDir)
    commandLine(
        cmake,
        "--build", cmakeBuild.get().asFile.absolutePath,
        "--config", "Release",
    )
}
