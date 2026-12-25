package moe.lolosia.vrcft.port

import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot

/** UI 依赖的插件端口；由 wasm 适配器与浏览器 Mock 分别实现。 */
interface VrcftPort {

    suspend fun state(): VrcftSnapshot

    suspend fun settings(): VrcftSettings

    suspend fun saveSettings(settings: VrcftSettings)

    /** 失败返回可展示错误，成功返回 null。 */
    suspend fun openConsole(): String?

    /** 官方模块库操作：refresh / install|<id> / uninstall|<id> / rate|<id>|<1-5>；失败返回可展示错误。 */
    suspend fun moduleAction(command: String): String?
}
