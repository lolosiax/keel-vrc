import moe.lolosia.keel.gradle.common.*
import moe.lolosia.keel.gradle.plugin.KeelDataMode

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.vrcpanel"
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
            name = "VrcPanel"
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
            windows {
                productName = "VRC Panel"
                fileDescription = "VRC Panel"
                companyName = "lolosia"
            }
        }
        // keelRun 只带 console 与桌面主面板宿主；旧 WebView 壳窗口容易误触关闭并触发宿主退出，开发启动不再加载
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-console:${libs.versions.keel.get()}@keel")
        // 桌面主面板宿主（keel-xr-ui 桌面运行时，替代 webview 壳；开发期从 mavenLocal 加载）
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-desktop:${libs.versions.keel.get()}@keel")
        // 开发调试：同进程加载 keel-xr 的 ovr-mock-plugin、vrc-translate 与 vrc-vrcft（仅 runPlugin，不进入单 exe）
        val keelXrDir = rootProject.file((rootProject.findProperty("keel.xr.dir") as String?) ?: "../keel-xr")
        runPluginFile(
            keelXrDir.resolve("ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel")
                .absolutePath,
        )
        runPluginFile(
            rootProject.file("vrc-translate/keel-plugin-vrc-translate/build/keel/keel-plugin-vrc-translate-0.1.0.keel")
                .absolutePath,
        )
        runPluginFile(
            rootProject.file("vrc-vrcft/keel-plugin-vrc-vrcft/build/keel/keel-plugin-vrc-vrcft-0.1.0.keel")
                .absolutePath,
        )
        runPluginFile(
            rootProject.file("vrc-vrcls/keel-plugin-vrc-vrcls/build/keel/keel-plugin-vrc-vrcls-0.1.0.keel")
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
            create("vrcp") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/vrcp.def"))
                includeDirs.allHeaders(rootProject.file("vrc-panel/native/include"))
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
            // 通用悬浮窗口/系统轮盘契约与宿主插件 PublicApi 来自上游 keel-xr
            api(libs.keel.xr.api)
            implementation(libs.keel.xr.ui)
            implementation(libs.keel.plugin.xr.ui.api)
            implementation(libs.keel.plugin.xr.desktop.api)
            implementation(project(":vrc-panel:core"))
        }
        nativeMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

// ---------------------------------------------------------------------------
// 插件资源：原生引擎 DLL 与 Compose 面板 wasm（WebView2 外壳由通用插件提供）
// ---------------------------------------------------------------------------
val copyNative by tasks.registering(Sync::class) {
    group = "keel"
    description = "把原生引擎 DLL 复制进插件资源目录"
    dependsOn(":vrc-panel:native:nativeBuild")
    from(rootProject.layout.projectDirectory.dir("vrc-panel/native/build/cmake/Release")) {
        include("vrcp_engine.dll")
    }
    into(layout.buildDirectory.dir("generated/pluginResources/native"))
}

val copyNativeUi by tasks.registering(Sync::class) {
    group = "keel"
    description = "把悬浮面板的 RML/RCSS 复制进插件资源目录（原生窗口启动时读取）"
    from(rootProject.layout.projectDirectory.dir("vrc-panel/native/ui"))
    into(layout.buildDirectory.dir("generated/pluginResources/native-ui"))
}

val copyUi by tasks.registering(Sync::class) {
    group = "keel"
    description = "把 Compose 控制面板 wasm 产物复制进插件资源目录（通用 WebView 壳读取 ui/）"
    dependsOn(":vrc-panel:ui:wasmJsBrowserDistribution")
    from(rootProject.layout.projectDirectory.dir("vrc-panel/ui/build/dist/wasmJs/productionExecutable"))
    into(layout.buildDirectory.dir("generated/pluginResources/ui"))
}

tasks.matching {
    it.name == "keelPackage" || it.name == "keelPackageRelease" || it.name == "keelPrepareRun"
}.configureEach {
    dependsOn(copyNative, copyNativeUi, copyUi)
}

// 开发启动时随同加载 mock 模拟器（keel-xr）、vrc-translate 与 vrc-vrcft，先打包其 .keel
tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(rootProject.tasks.named("keelXrOvrMockPackage"))
    dependsOn(":vrc-translate:keel-plugin-vrc-translate:keelPackage")
    dependsOn(":vrc-vrcft:keel-plugin-vrc-vrcft:keelPackage")
    dependsOn(":vrc-vrcls:keel-plugin-vrc-vrcls:keelPackage")
}
