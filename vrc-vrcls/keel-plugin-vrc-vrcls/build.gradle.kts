import moe.lolosia.keel.gradle.common.*

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.keelPlugin)
}

group = "moe.lolosia.vrcls"
version = "0.1.0"

keel {
    plugin {
        keelVersion = libs.versions.keel.get()
        target("mingwX64")
        buildType = "DEBUG"
        resources("build/generated/pluginResources")
        // 桌面页面由 keel-xr-desktop 承载，控制台用于查看运行日志
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-console:${libs.versions.keel.get()}@keel")
        runPlugin("moe.lolosia.keel.plugins:keel-plugin-xr-desktop:${libs.versions.keel.get()}@keel")
        // 同仓 vrc-panel：OSC / 聊天框通道（开发时加载其 .keel 产物）
        runPluginFile(
            rootProject.file("vrc-panel/keel-plugin-vrcpanel/build/keel/keel-plugin-vrcpanel-0.1.0.keel")
                .absolutePath,
        )
        // 开发调试：vrc-panel 的 desktop 模式依赖 sibling keel-xr 的 ovr-mock-plugin（不进发行包）
        val keelXrDir = rootProject.file((rootProject.findProperty("keel.xr.dir") as String?) ?: "../keel-xr")
        runPluginFile(
            keelXrDir.resolve("ovr-mock-plugin/keel-plugin-ovr-mock/build/keel/keel-plugin-ovr-mock-0.1.0.keel")
                .absolutePath,
        )
        // 联调声明式 UI 悬浮窗口：-Pkeel.run.xrUi=true 时从 mavenLocal 加载 keel-xr-ui 宿主插件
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
            // 桌面页面与 VR 悬浮窗口协议来自上游 keel-xr
            implementation(libs.keel.xr.api)
            implementation(libs.keel.xr.ui)
            implementation(libs.keel.plugin.xr.ui.api)
            implementation(libs.keel.plugin.xr.desktop.api)
            implementation(project(":vrc-vrcls:core"))
            // vrc-panel 的 @PublicApi 契约镜像（聊天框发送通道），缺席时降级
            api(project(":vrc-panel:vrc-panel-api"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// 联调依赖的 vrc-panel .keel 来自同仓构建，ovr-mock 来自 sibling keel-xr，先打包避免用到过期产物
tasks.matching { it.name == "keelPrepareRun" }.configureEach {
    dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelPackage")
    dependsOn(rootProject.tasks.named("keelXrOvrMockPackage"))
}
