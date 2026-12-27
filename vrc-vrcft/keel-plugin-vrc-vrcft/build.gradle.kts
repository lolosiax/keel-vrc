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
        // 桌面主面板宿主（keel-xr-ui 桌面运行时，替代 webview 壳；开发期从 mavenLocal 加载）
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-desktop:${libs.versions.keel.get()}@keel")
        runPluginFile(
            rootProject.file("vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel")
                .absolutePath,
        )
        // 开发调试：vrc-panel 的 desktop 模式依赖 keel-xr 的 ovr-mock-plugin 物化 mock openvr_api.dll（不进发行包）
        val keelXrDir = rootProject.file((rootProject.findProperty("keel.xr.dir") as String?) ?: "../keel-xr")
        runPluginFile(
            keelXrDir.resolve("ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel")
                .absolutePath,
        )
        // 联调系统轮盘：-Pkeel.run.xrUi=true 时从 mavenLocal 加载 keel-xr-ui 宿主插件
        if (providers.gradleProperty("keel.run.xrUi").orNull == "true") {
            runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-ui:${libs.versions.keel.get()}@keel")
        }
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
            // 系统轮盘声明/事件与宿主插件 PublicApi 来自上游 keel-xr
            implementation(libs.keel.xr.api)
            implementation(libs.keel.xr.ui)
            implementation(libs.keel.plugin.xr.ui.api)
            implementation(libs.keel.plugin.xr.desktop.api)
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

// 内嵌 VRCFT 核心：薄 C# 宿主加载官方 VRCFaceTracking.Core.dll（只抽 Core 与 OSC 原生库，不打包 WinUI/完整运行时）
val vrcftMeta = groovy.json.JsonSlurper().parse(rootProject.file("tools/thirdparty/vrcft.json")) as Map<*, *>
val vrcftVersion = vrcftMeta["version"] as String
val vrcftCoreDir = rootProject.layout.projectDirectory.dir(".cache/thirdparty/vrcft/$vrcftVersion/core")
val vrcftHostProject = rootProject.layout.projectDirectory.file("vrc-vrcft/host-csharp/VrcftHost.csproj")
val vrcftHostSourceDir = rootProject.layout.projectDirectory.dir("vrc-vrcft/host-csharp")
val vrcftHostOutputDir = layout.buildDirectory.dir("vrcft-host")

val fetchVrcft by tasks.registering(Exec::class) {
    group = "keel"
    description = "下载并校验 VRCFT 官方包、抽取 Core 程序集（tools/thirdparty/fetch-vrcft.ps1）"
    workingDir = rootProject.projectDir
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch-vrcft.ps1").absolutePath,
    )
    outputs.dir(vrcftCoreDir)
}

val buildHost by tasks.registering(Exec::class) {
    group = "keel"
    description = "构建无头 VRCFT 宿主（framework-dependent，仅需 .NET 10 运行时）"
    dependsOn(fetchVrcft)
    workingDir = rootProject.file("vrc-vrcft/host-csharp")
    commandLine(
        "dotnet", "build", vrcftHostProject.asFile.name,
        "-c", "Release",
        "-o", vrcftHostOutputDir.get().asFile.absolutePath,
        "--nologo",
    )
    inputs.files(
        fileTree(vrcftHostSourceDir) {
            include("**/*.cs", "**/*.csproj", "scripts/*.ps1")
            exclude("bin/**", "obj/**")
        },
    )
    inputs.dir(vrcftCoreDir)
    outputs.dir(vrcftHostOutputDir)
}

val copyVrcft by tasks.registering(Sync::class) {
    group = "keel"
    description = "把无头宿主、VRCFT Core 程序集与 .NET 运行时安装脚本复制进插件资源目录"
    dependsOn(buildHost)
    from(vrcftHostOutputDir) {
        include("*.exe", "*.dll", "*.json")
    }
    from(rootProject.layout.projectDirectory.dir("vrc-vrcft/host-csharp/scripts")) {
        include("dotnet-runtime.ps1")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/vrcft"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyUi, copyVrcft)
}

// 联调依赖的 vrc-panel .keel 来自同仓构建，ovr-mock 来自 sibling keel-xr，先打包避免用到过期产物
tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")
    dependsOn(rootProject.tasks.named("keelXrOvrMockPackage"))
}
