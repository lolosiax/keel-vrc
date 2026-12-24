package moe.lolosia.vrcft.ui.port

import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.port.VrcftPort

/** 浏览器开发模式下的内存实现，不触碰原生层。 */
class MockVrcftPort : VrcftPort {

    private var settings = VrcftSettings()

    override suspend fun state(): VrcftSnapshot = VrcftSnapshot(
        enabled = settings.enabled,
        panelAvailable = true,
        avatarId = "avtr_demo",
        status = "Mock 模式：未连接 keel 宿主",
        runtimeRunning = settings.enabled,
        runtimePid = if (settings.enabled) 12345 else 0,
        listening = settings.enabled,
        listenPort = if (settings.enabled) 51234 else 0,
        recentParameters = listOf("v2/EyeLidLeft=0.82", "v2/JawOpen=0.15"),
    )

    override suspend fun settings(): VrcftSettings = settings

    override suspend fun saveSettings(settings: VrcftSettings) {
        this.settings = settings
    }

    override suspend fun openConsole(): String? = null
}
