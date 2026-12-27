plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    // 目标集合 / 生成目录源集 / 发布配置 / 编译顺序由 keel.plugin.api 负责
    alias(libs.plugins.keelPluginApi)
}

// 契约 DTO 直接引用上游 keel-xr-api 的 @Serializable 类型，发布后的 vrc-panel-api 需传递依赖它。
plugins.withId("org.jetbrains.kotlin.multiplatform") {
    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
        sourceSets.getByName("commonMain").dependencies {
            api(libs.keel.xr.api)
        }
    }
}

// 多模块工程里 keelApiGenerate 注册在插件子工程上，keel.plugin.api 只按 rootProject 查找，
// 这里显式补上生成顺序依赖，保证 api 构建前先生成 @PublicApi 镜像。
tasks.configureEach {
    if (name.startsWith("compileKotlin") || name.endsWith("KotlinMetadata") ||
        name.lowercase().endsWith("sourcesjar") || name.startsWith("generateKotlin")
    ) {
        dependsOn(":vrc-panel:keel-plugin-vrcpanel:keelApiGenerate")
    }
}
