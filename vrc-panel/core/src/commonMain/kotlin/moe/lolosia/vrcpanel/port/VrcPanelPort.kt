package moe.lolosia.vrcpanel.port

import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry

/**
 * 控制面板依赖的端口：wasm 页面经 WebView2 桥访问插件，浏览器开发模式用内存 Mock。
 */
interface VrcPanelPort {

    suspend fun state(): VrcPanelSnapshot

    suspend fun settings(): VrcPanelSettings

    suspend fun saveSettings(settings: VrcPanelSettings)

    suspend fun login(request: LoginRequest): String?

    suspend fun verifyTwoFactor(request: TwoFactorRequest): String?

    suspend fun logout(): String?

    suspend fun refresh(): String?

    suspend fun outfitState(): OutfitStateDto

    suspend fun applyPreset(request: PresetRef): String?

    suspend fun deletePreset(request: PresetRef): String?

    suspend fun savePreset(request: SavePresetRequest): String?

    /** 请求打开 keel 控制台窗口；成功返回 null，失败返回可展示错误。 */
    suspend fun openConsole(): String?

    /** 当前轮盘注册表（内置项 + 下游插件注册项）。 */
    suspend fun wheelRegistry(): VrcPanelWheelRegistry
}
