package moe.lolosia.vrcpanel.ui.port

import moe.lolosia.vrcpanel.api.VrcPanelUiApi
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.port.VrcPanelPort

/** 经 keel-ui 生成的代理访问插件侧服务。 */
class WasmVrcPanelPort(private val api: VrcPanelUiApi) : VrcPanelPort {

    override suspend fun state(): VrcPanelSnapshot = api.state()

    override suspend fun settings(): VrcPanelSettings = api.settings()

    override suspend fun saveSettings(settings: VrcPanelSettings) {
        runCatching { api.saveSettings(settings) }
    }

    override suspend fun login(request: LoginRequest): String? =
        runCall { api.login(request) }

    override suspend fun verifyTwoFactor(request: TwoFactorRequest): String? =
        runCall { api.verifyTwoFactor(request) }

    override suspend fun logout(): String? = runCall { api.logout() }

    override suspend fun refresh(): String? = runCall { api.refresh() }

    override suspend fun outfitState(): OutfitStateDto = api.outfitState()

    override suspend fun applyPreset(request: PresetRef): String? =
        runCall { api.applyPreset(request) }

    override suspend fun deletePreset(request: PresetRef): String? =
        runCall { api.deletePreset(request) }

    override suspend fun savePreset(request: SavePresetRequest): String? =
        runCall { api.savePreset(request) }

    override suspend fun openConsole(): String? = runCall { api.openConsole() }

    override suspend fun wheelRegistry(): VrcPanelWheelRegistry = api.wheelRegistry()

    private suspend fun runCall(block: suspend () -> String): String? =
        runCatching { block() }
            .getOrElse { it.message ?: "请求失败" }
            .takeIf { it.isNotBlank() }
}
