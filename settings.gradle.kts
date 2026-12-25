pluginManagement {
    repositories {
        // keel 的工具链插件发布在本机 ~/.m2；必须排在远程仓库前面
        mavenLocal()
        maven("https://maven.aliyun.com/repository/google") {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        maven("https://maven.aliyun.com/repository/public")
        // Compose Multiplatform 的桌面产物依赖 androidx.*（runtime-retain / savedstate / lifecycle）
        maven("https://maven.aliyun.com/repository/google") {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "keel-vrc"

// vrc-panel：SteamVR 悬浮面板 + VRChat 好友位置 / OSC 换装
include(":vrc-panel:core")
include(":vrc-panel:ui")
include(":vrc-panel:native")
include(":vrc-panel:keel-plugin-vrcpanel")
// @PublicApi 契约工件：由 keel-plugin-vrcpanel 的 KSP 生成并同步到 api 子工程；
// 同仓扩展插件直接依赖该工程，外部插件仍可经 publishToMavenLocal 消费 Maven 坐标
include(":vrc-panel:vrc-panel-api")
project(":vrc-panel:vrc-panel-api").projectDir = file("vrc-panel/keel-plugin-vrcpanel/api")

// vrc-vrcft：vrc-panel 的扩展插件（VRCFT 接入）
include(":vrc-vrcft:core")
include(":vrc-vrcft:ui")
include(":vrc-vrcft:keel-plugin-vrc-vrcft")

// vrc-translate：OpenVR 实时翻译（悬浮窗 + ASR + DeepSeek + VRChat OSC）
include(":vrc-translate:core")
include(":vrc-translate:ui")
include(":vrc-translate:native")
include(":vrc-translate:keel-plugin-vrc-translate")

// ovr-mock-plugin：开发调试用 OpenVR 运行时模拟器（mock openvr_api.dll + 键鼠虚拟手柄）
include(":ovr-mock-plugin:native")
include(":ovr-mock-plugin:keel-plugin-ovr-mock")
