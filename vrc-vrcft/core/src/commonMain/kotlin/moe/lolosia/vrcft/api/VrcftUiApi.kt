package moe.lolosia.vrcft.api

import moe.lolosia.keel.ui.UiApi
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot

/**
 * VRC VRCFT 页面的 UI API 契约。
 *
 * 页面侧 `VrcftUiProxy` 与插件侧 `VrcftUiDispatcher` 由 `keel-ui-ksp` 生成；
 * 失败时返回非空文案，空串表示成功。
 */
@UiApi("vrcft")
interface VrcftUiApi {

    suspend fun state(): VrcftSnapshot

    suspend fun settings(): VrcftSettings

    suspend fun saveSettings(settings: VrcftSettings)

    /** 请求打开 keel 控制台；空串表示成功。 */
    suspend fun openConsole(): String

    /** 官方模块库操作：refresh / install|<id> / uninstall|<id> / rate|<id>|<1-5>；空串表示已受理。 */
    suspend fun moduleAction(command: String): String
}
