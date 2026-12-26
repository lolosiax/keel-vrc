package moe.lolosia.vrcpanel.api

import moe.lolosia.keel.ui.UiApi
import moe.lolosia.vrcpanel.model.LoginRequest
import moe.lolosia.vrcpanel.model.OutfitStateDto
import moe.lolosia.vrcpanel.model.PresetRef
import moe.lolosia.vrcpanel.model.SavePresetRequest
import moe.lolosia.vrcpanel.model.TwoFactorRequest
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelSnapshot
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry

/**
 * VRC Panel 页面的 UI API 契约。
 *
 * 页面侧 `VrcPanelUiProxy` 与插件侧 `VrcPanelUiDispatcher` 由 `keel-ui-ksp` 生成；
 * 失败时返回非空文案，空串表示成功。
 */
@UiApi("vrcpanel")
interface VrcPanelUiApi {

    suspend fun state(): VrcPanelSnapshot

    suspend fun settings(): VrcPanelSettings

    suspend fun saveSettings(settings: VrcPanelSettings)

    /** 用 VRChat 账号密码登录；需要两步验证成功时返回空串并进入待验证状态。 */
    suspend fun login(request: LoginRequest): String

    /** 提交两步验证码；成功返回空串。 */
    suspend fun verifyTwoFactor(request: TwoFactorRequest): String

    /** 清除本地会话并断开 Pipeline / 停止好友同步。 */
    suspend fun logout(): String

    /** 手动刷新在线好友位置；成功返回空串。 */
    suspend fun refresh(): String

    /** 当前模型与换装预设状态（供桌面面板展示与编辑）。 */
    suspend fun outfitState(): OutfitStateDto

    /** 应用一个预设（向 OSC 9000 发送整组参数）；成功返回空串。 */
    suspend fun applyPreset(request: PresetRef): String

    /** 删除一个预设；成功返回空串。 */
    suspend fun deletePreset(request: PresetRef): String

    /** 把当前 OSC 参数回显保存为新预设；成功返回空串。 */
    suspend fun savePreset(request: SavePresetRequest): String

    /** 请求打开 keel 控制台；空串表示成功。 */
    suspend fun openConsole(): String

    /** 当前轮盘注册表（内置项 + 下游插件注册项），供设置面板排布与勾选。 */
    suspend fun wheelRegistry(): VrcPanelWheelRegistry
}
