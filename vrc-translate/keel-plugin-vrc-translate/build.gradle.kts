import moe.lolosia.keel.gradle.common.*
import moe.lolosia.keel.gradle.plugin.KeelDataMode

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.vrctranslate"
version = "0.1.0"

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        // keelRun / keelPackage 用 debug，保留断点与符号
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
        // 单 exe：把本插件的 .keel 注入预编译 launcher，产物内嵌 bundle
        executable {
            enabled = true
            name = "OvrTranslate"
            // 桌面应用：数据根落到 %LOCALAPPDATA%\Keel，与其它 keel 插件共用
            dataMode = KeelDataMode.USERDATA
            appId = "Keel"
            // GUI 子系统，双击不弹控制台
            console = false
            buildType = "DEBUG"
            compression = "zstd"
            compressionLevel = 19
            include("moe.lolosia.keel.plugins:keel-plugin-console:${libs.versions.keel.get()}@keel")
            include("moe.lolosia.keel.plugins:keel-plugin-webview:${libs.versions.keel.get()}@keel")
            // 强依赖同仓 vrc-panel：单 exe 内嵌其 .keel，但不内嵌 ovr-mock-plugin
            include(project(":vrc-panel:keel-plugin-vrcpanel"))
            windows {
                productName = "OVR Translate"
                fileDescription = "OVR Translate"
                companyName = "lolosia"
            }
        }
        // keelRun 也带上 console 与通用 WebView 壳插件，便于开发时查看
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-console:${libs.versions.keel.get()}@keel")
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-webview:${libs.versions.keel.get()}@keel")
        // 桌面主面板宿主（keel-xr-ui 桌面运行时，替代 webview 壳；开发期从 mavenLocal 加载）
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-desktop:${libs.versions.keel.get()}@keel")
        // 强依赖同仓 vrc-panel；开发时同时加载 ovr-mock-plugin（仅 runPlugin，不进单 exe）
        runPluginFile(
            rootProject.file("vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel")
                .absolutePath,
        )
        val keelXrDir = rootProject.file((rootProject.findProperty("keel.xr.dir") as String?) ?: "../keel-xr")
        runPluginFile(
            keelXrDir.resolve("ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel")
                .absolutePath,
        )
        // 联调新声明式 UI / 系统轮盘：-Pkeel.run.xrUi=true 时从 mavenLocal 加载 keel-xr-ui 宿主插件
        if (providers.gradleProperty("keel.run.xrUi").orNull == "true") {
            runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-ui:${libs.versions.keel.get()}@keel")
        }
    }
}

// keel-abi 静态库按 keel 版本解析；本项目自身版本是插件版本（0.1.0）
keelAbi {
    version = libs.versions.keel.get()
}

kotlin {
    mingwX64 {
        compilations.getByName("main").cinterops {
            create("ovrtranslate") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/ovrtranslate.def"))
                includeDirs.allHeaders(rootProject.file("vrc-translate/native/include"))
            }
        }
    }

    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(libs.keel.api)
            api(libs.keel.ui)
            // 悬浮窗描述/事件与 vrc-panel-api 共用上游 keel-xr 契约类型
            implementation(libs.keel.xr.api)
            // 翻译字幕窗口使用 keel-xr-ui 声明式 UI 核心与宿主插件契约
            implementation(libs.keel.xr.ui)
            implementation(libs.keel.plugin.xr.ui.api)
            implementation(libs.keel.plugin.xr.desktop.api)
            implementation(project(":vrc-translate:core"))
            // vrc-panel 通过 @PublicApi 暴露的契约镜像（VrcPanelPlugin / 访问器），vrc-panel 缺席时降级
            api(project(":vrc-panel:vrc-panel-api"))
        }
        nativeMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

// ---------------------------------------------------------------------------
// 插件资源：引擎 DLL、Compose 面板 wasm 与 whisper 运行时（WebView2 外壳由通用插件提供）
// ---------------------------------------------------------------------------
val copyNative by tasks.registering(Sync::class) {
    group = "keel"
    description = "把原生引擎 DLL 复制进插件资源目录"
    dependsOn(":vrc-translate:native:nativeBuild")
    from(rootProject.layout.projectDirectory.dir("vrc-translate/native/build/cmake/Release")) {
        include("ovrt_engine.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

val copyUi by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 Compose 控制面板 wasm 产物复制进插件资源目录（通用 WebView 壳读取 ui/）"
    dependsOn(":vrc-translate:ui:wasmJsBrowserDistribution")
    from(rootProject.layout.projectDirectory.dir("vrc-translate/ui/build/dist/wasmJs/productionExecutable"))
    into(layout.buildDirectory.dir("generated/pluginResources/ui"))
}

val thirdpartyManifest = rootProject.file("tools/thirdparty/manifest.json")
val thirdpartyVersions = (groovy.json.JsonSlurper().parse(thirdpartyManifest) as Map<*, *>)["libraries"] as Map<*, *>
val whisperVersion = (thirdpartyVersions["whisper-windows"] as Map<*, *>)["version"] as String
val whisperCacheDir = rootProject.layout.projectDirectory.dir(".cache/thirdparty/whisper-windows/$whisperVersion")

val fetchWhisper by tasks.registering(Exec::class) {
    group = "keel"
    description = "按 tools/thirdparty/manifest.json 下载并校验 whisper.cpp Windows 运行时"
    workingDir = rootProject.projectDir
    inputs.file(thirdpartyManifest)
    inputs.file(rootProject.file("tools/thirdparty/fetch.ps1"))
    outputs.dir(whisperCacheDir)
    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("tools/thirdparty/fetch.ps1").absolutePath,
        "-Name", "whisper-windows",
    )
}

val copyWhisper by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 whisper-cli 与依赖 DLL 复制进插件资源目录"
    dependsOn(fetchWhisper)
    from(whisperCacheDir)
    into(layout.buildDirectory.dir("generated/pluginResources/whisper"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative, copyUi, copyWhisper)
}

// 联调依赖的 vrc-panel .keel 来自同仓构建，ovr-mock-plugin 来自 sibling keel-xr，先打包避免用到过期产物
tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")
    dependsOn(rootProject.tasks.named("keelXrOvrMockPackage"))
}

// 单 exe 内嵌 vrc-panel，打包前确保其 .keel 已生成
tasks.matching {
    it.name == "keelExecutableMingwX64" || it.name == "keelPackage" || it.name == "keelPackageRelease"
}.configureEach {
    dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")
}
