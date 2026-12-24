import moe.lolosia.keel.gradle.common.*

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.vrcft"
version = "0.1.0"

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
        // 联调：同进程加载通用 WebView 壳与 console，并带上同仓的 vrc-panel 插件包
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-console:${libs.versions.keel.get()}@keel")
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-webview:${libs.versions.keel.get()}@keel")
        runPluginFile(
            rootProject.file("vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel")
                .absolutePath,
        )
    }
}

// keel-abi 静态库按 keel 版本解析；本项目自身版本 0.1.0 是插件版本
keelAbi {
    version = libs.versions.keel.get()
}

kotlin {
    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(libs.keel.api)
            api(libs.keel.ui)
            implementation(project(":vrc-vrcft:core"))
            // vrc-panel 通过 @PublicApi 暴露的契约镜像（VrcPanelPlugin / 访问器 / DTO），同仓直接依赖工程
            api(project(":vrc-panel:vrc-panel-api"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// 把 Compose 控制面板 wasm 产物复制进插件资源（通用 WebView 壳读取 ui/）
val copyUi by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 Compose 控制面板 wasm 产物复制进插件资源目录"
    dependsOn(":vrc-vrcft:ui:wasmJsBrowserDistribution")
    from(project(":vrc-vrcft:ui").layout.buildDirectory.dir("dist/wasmJs/productionExecutable"))
    into(layout.buildDirectory.dir("generated/pluginResources/ui"))
}

// 内嵌 VRCFT 运行时：拉取固定版本（tools/thirdparty/vrcft.json）并复制进插件资源（vrcft/）
val vrcftMeta = groovy.json.JsonSlurper().parse(rootProject.file("tools/thirdparty/vrcft.json")) as Map<*, *>
val vrcftVersion = vrcftMeta["version"] as String
val vrcftRuntimeDir = rootProject.layout.projectDirectory.dir(".cache/thirdparty/vrcft/$vrcftVersion/runtime")

val fetchVrcft by tasks.registering(Exec::class) {
    group = "keel"
    description = "下载并校验内嵌的 VRCFT 运行时（tools/thirdparty/fetch-vrcft.ps1）"
    workingDir = rootProject.projectDir
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch-vrcft.ps1").absolutePath,
    )
    outputs.dir(vrcftRuntimeDir)
}

val copyVrcft by tasks.registering(Sync::class) {
    group = "keel"
    description = "把内嵌的 VRCFT 运行时复制进插件资源目录"
    dependsOn(fetchVrcft)
    from(vrcftRuntimeDir)
    into(layout.buildDirectory.dir("generated/pluginResources/vrcft"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyUi, copyVrcft)
}

// 联调依赖的 vrc-panel .keel 来自同仓构建，先打包避免用到过期产物
tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")
}
