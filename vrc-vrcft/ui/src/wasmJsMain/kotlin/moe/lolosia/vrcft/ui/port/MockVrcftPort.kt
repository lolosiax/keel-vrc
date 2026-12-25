package moe.lolosia.vrcft.ui.port

import moe.lolosia.vrcft.model.VrcftModuleStatus
import moe.lolosia.vrcft.model.VrcftParameterValue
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
        dotnetRuntime = "系统 .NET 10.0.16",
        runtimeRunning = settings.enabled,
        runtimePid = if (settings.enabled) 12345 else 0,
        listening = settings.enabled,
        listenPort = if (settings.enabled) 51234 else 0,
        parameterCount = 2,
        parametersForwarded = if (settings.enabled) 128 else 0,
        recentParameters = listOf("v2/EyeLidLeft=0.82", "v2/JawOpen=0.15"),
        parameters = listOf(
            VrcftParameterValue("v2/EyeLidLeft", "0.82"),
            VrcftParameterValue("v2/JawOpen", "0.15"),
        ),
        logs = listOf(
            "VRC VRCFT 已启用（enabled=${settings.enabled}）",
            "──── VRCFT 运行时日志 ────",
            "[Mock] VRCFT 运行时启动",
        ),
        modules = if (settings.enabled) {
            listOf(
                VrcftModuleStatus(
                    name = "Mock Tracking Module",
                    active = true,
                    usingEye = true,
                    usingExpression = true,
                ),
            )
        } else {
            emptyList()
        },
        hostStatusReady = settings.enabled,
        trackingActive = settings.enabled,
        eyeTrackingActive = settings.enabled,
        faceTrackingActive = settings.enabled,
    )

    override suspend fun settings(): VrcftSettings = settings

    override suspend fun saveSettings(settings: VrcftSettings) {
        this.settings = settings
    }

    override suspend fun openConsole(): String? = null

    override suspend fun moduleAction(command: String): String? = null
}
