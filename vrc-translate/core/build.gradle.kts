import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

/**
 * 跨平台共享模型与 UI 契约：只有纯 Kotlin，不引用任何平台 API，也不带 Compose。
 *
 * `keel-ui-ksp` 按 `@UiApi` 接口生成 `TranslationUiProxy` 与 `TranslationUiDispatcher`，
 * 分别给 `ui`（wasmJs 页面）和 `keel-plugin-vrc-translate`（插件侧）消费。
 */
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.ksp)
}

kotlin {
    jvmToolchain(21)

    jvm()
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs { browser() }
    mingwX64()
    linuxX64()
    linuxArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.keel.ui)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// 生成物需要同时被 Native 插件与 wasmJs 页面（以及两者的 commonMain 元数据编译）看到，
// 因此只在 commonMain metadata 上跑一次，再把生成目录挂进 commonMain 源集。
val kspProcessor = "moe.lolosia.keel.toolchain:keel-ui-ksp:${libs.versions.keel.get()}"
dependencies {
    add("kspCommonMainMetadata", kspProcessor)
}

kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(
    layout.buildDirectory.dir("generated/ksp/metadata/commonMain/kotlin"),
)

tasks.configureEach {
    if (name != "kspCommonMainKotlinMetadata" &&
        (name.startsWith("ksp") || name.startsWith("compileKotlin") ||
            name.startsWith("compileCommonMain") || name.startsWith("compileTestKotlin"))
    ) {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}
