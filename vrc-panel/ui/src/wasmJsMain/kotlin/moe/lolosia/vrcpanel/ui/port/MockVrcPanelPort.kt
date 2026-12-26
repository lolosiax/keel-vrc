package moe.lolosia.vrcpanel.ui.port

import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OscParamView
import moe.lolosia.vrcpanel.model.OscPresetView
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.port.VrcPanelPort

/** 浏览器开发模式下的内存实现，不触碰原生层。 */
class MockVrcPanelPort : VrcPanelPort {

    private var settings = VrcPanelSettings()
    private var loggedIn = false

    override suspend fun state(): VrcPanelSnapshot = VrcPanelSnapshot(
        running = true,
        overlayConnected = true,
        oscConnected = true,
        friendsOnline = 42,
        instanceCount = 7,
        loggedIn = loggedIn,
        accountName = if (loggedIn) "演示账号" else "",
        note = "Mock 模式：未连接 keel 宿主。",
        runtimeMode = settings.runtimeMode,
    )

    override suspend fun settings(): VrcPanelSettings = settings

    override suspend fun saveSettings(settings: VrcPanelSettings) {
        this.settings = settings
    }

    override suspend fun login(request: LoginRequest): String? {
        if (request.username.isBlank() || request.password.isBlank()) return "请输入账号和密码"
        loggedIn = true
        return null
    }

    override suspend fun verifyTwoFactor(request: TwoFactorRequest): String? {
        if (request.code.isBlank()) return "请输入验证码"
        return null
    }

    override suspend fun logout(): String? {
        loggedIn = false
        return null
    }

    override suspend fun refresh(): String? = null

    override suspend fun outfitState(): OutfitStateDto = OutfitStateDto(
        avatarId = "avtr_demo",
        avatarName = "演示模型",
        parameters = listOf(
            OscParamView("Clothes", "Int", "2"),
            OscParamView("Hair", "Int", "1"),
            OscParamView("Jacket", "Bool", "true"),
        ),
        presets = listOf(
            OscPresetView(
                id = "preset_demo",
                name = "女仆装",
                lastUsed = true,
                params = listOf(OscParamView("Clothes", "Int", "3")),
            ),
        ),
        oscEchoCount = 3,
        hint = "Mock 模式：未连接 VRChat OSC。",
    )

    override suspend fun applyPreset(request: PresetRef): String? {
        if (request.id.isBlank()) return "预设不存在"
        return null
    }

    override suspend fun deletePreset(request: PresetRef): String? {
        if (request.id.isBlank()) return "预设不存在"
        return null
    }

    override suspend fun savePreset(request: SavePresetRequest): String? = null

    override suspend fun openConsole(): String? = null

    override suspend fun wheelRegistry(): VrcPanelWheelRegistry = VrcPanelWheelRegistry(
        items = listOf(
            VrcPanelWheelRegistry.Item("vrc-panel.mute", "静音", "切换麦克风", "mute", true),
            VrcPanelWheelRegistry.Item("vrc-panel.main-menu", "主菜单", "打开 VR 主菜单", "main-menu", true),
            VrcPanelWheelRegistry.Item("vrc-panel.social", "社交", "好友与在线位置", "social", true),
            VrcPanelWheelRegistry.Item("vrc-translate.open", "实时翻译", "语音翻译设置", "translate", true),
            VrcPanelWheelRegistry.Item("vrc-vrcft.open", "面捕设置", "VRCFT 面捕控制", "face", true),
            VrcPanelWheelRegistry.Item("vrc-panel.outfit", "服装设置", "模型换装预设", "outfit", true),
        ),
    )
}
