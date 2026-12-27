plugins {
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.ksp) apply false
}

val keelVersion = libs.versions.keel.get()
allprojects {
    // vrc-panel-api 由 keel.plugin.api 按 rootProject.version 生成并依赖同版本 keel-api
    version = keelVersion
}

// ovr-mock-plugin 归属 ../keel-xr；开发启动前按需打包其 .keel，仅用于 keelPrepareRun，不进入发行产物。
val keelXrDir = rootProject.file((rootProject.findProperty("keel.xr.dir") as String?) ?: "../keel-xr")
tasks.register<Exec>("keelXrOvrMockPackage") {
    group = "keel"
    description = "构建 sibling keel-xr 仓库里的开发调试用 ovr-mock-plugin"
    onlyIf {
        System.getProperty("os.name").startsWith("Windows", ignoreCase = true) &&
            keelXrDir.resolve("gradlew.bat").isFile
    }
    commandLine(
        "cmd", "/c",
        keelXrDir.resolve("gradlew.bat").absolutePath,
        "-p", keelXrDir.absolutePath,
        ":ovr-mock-plugin:keel-plugin-ovr-mock:keelPackage",
        "--console=plain",
    )
}

