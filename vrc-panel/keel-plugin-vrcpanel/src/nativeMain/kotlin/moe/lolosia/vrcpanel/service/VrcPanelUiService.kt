package moe.lolosia.vrcpanel.service

import moe.lolosia.vrcpanel.action.VrcPanelActions
import moe.lolosia.vrcpanel.api.VrcPanelUiApi
import moe.lolosia.vrcpanel.auth.AccountService
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.outfit.OutfitService
import moe.lolosia.vrcpanel.wheel.WheelService

/** `VrcPanelUiApi` 的门面实现：只把页面 RPC 转发到账号、动作、换装与轮盘服务。 */
internal class VrcPanelUiService(
    private val settingsProvider: () -> VrcPanelSettings,
    private val saveSettingsHandler: suspend (VrcPanelSettings) -> Unit,
    private val snapshotProvider: suspend () -> VrcPanelSnapshot,
    private val accountProvider: () -> AccountService?,
    private val actionsProvider: () -> VrcPanelActions?,
    private val outfitProvider: () -> OutfitService?,
    private val wheelProvider: () -> WheelService?,
    private val openConsoleHandler: suspend () -> String,
) : VrcPanelUiApi {

    override suspend fun state(): VrcPanelSnapshot = snapshotProvider()

    override suspend fun settings(): VrcPanelSettings = settingsProvider()

    override suspend fun saveSettings(settings: VrcPanelSettings) {
        saveSettingsHandler(settings)
    }

    override suspend fun login(request: LoginRequest): String =
        accountProvider()?.login(request.username, request.password) ?: "插件尚未就绪"

    override suspend fun verifyTwoFactor(request: TwoFactorRequest): String =
        accountProvider()?.verifyTwoFactor(request.code, request.method) ?: "插件尚未就绪"

    override suspend fun logout(): String = accountProvider()?.logout() ?: ""

    override suspend fun refresh(): String = actionsProvider()?.refreshFromPanel() ?: "插件尚未就绪"

    override suspend fun outfitState(): OutfitStateDto =
        outfitProvider()?.stateDto() ?: OutfitStateDto(hint = "换装服务尚未就绪")

    override suspend fun applyPreset(request: PresetRef): String =
        actionsProvider()?.applyPresetRequest(request.id) ?: "换装服务尚未就绪"

    override suspend fun deletePreset(request: PresetRef): String =
        actionsProvider()?.deletePresetRequest(request.id) ?: "换装服务尚未就绪"

    override suspend fun savePreset(request: SavePresetRequest): String =
        actionsProvider()?.savePresetFromRequest(request) ?: "换装服务尚未就绪"

    override suspend fun openConsole(): String = openConsoleHandler()

    override suspend fun wheelRegistry(): VrcPanelWheelRegistry =
        wheelProvider()?.registry() ?: VrcPanelWheelRegistry()
}
