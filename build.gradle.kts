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
