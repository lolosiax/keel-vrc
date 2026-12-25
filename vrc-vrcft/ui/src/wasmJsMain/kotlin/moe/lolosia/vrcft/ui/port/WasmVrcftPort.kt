package moe.lolosia.vrcft.ui.port

import moe.lolosia.vrcft.api.VrcftUiApi
import moe.lolosia.vrcft.model.VrcftSettings
import moe.lolosia.vrcft.model.VrcftSnapshot
import moe.lolosia.vrcft.port.VrcftPort

/** 经 keel-ui 生成的代理访问插件侧服务。 */
class WasmVrcftPort(private val api: VrcftUiApi) : VrcftPort {

    override suspend fun state(): VrcftSnapshot = api.state()

    override suspend fun settings(): VrcftSettings = api.settings()

    override suspend fun saveSettings(settings: VrcftSettings) {
        runCatching { api.saveSettings(settings) }
    }

    override suspend fun openConsole(): String? =
        runCatching { api.openConsole() }
            .getOrElse { it.message ?: "请求失败" }
            .takeIf { it.isNotBlank() }

    override suspend fun moduleAction(command: String): String? =
        runCatching { api.moduleAction(command) }
            .getOrElse { it.message ?: "请求失败" }
            .takeIf { it.isNotBlank() }
}
