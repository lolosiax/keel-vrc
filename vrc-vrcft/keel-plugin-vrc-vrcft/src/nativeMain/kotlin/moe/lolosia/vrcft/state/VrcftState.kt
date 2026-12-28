package moe.lolosia.vrcft.state

import kotlin.concurrent.Volatile
import moe.lolosia.vrcft.model.VrcftSettings

/** 各服务共享的插件运行状态；单字段 volatile，避免在协程之间传递可变闭包。 */
internal class VrcftState {
    @Volatile var settings = VrcftSettings()
    @Volatile var status: String = ""
    @Volatile var avatarError: String = ""
    @Volatile var runtimeError: String = ""
    @Volatile var forwardError: String = ""
    @Volatile var avatarId: String = ""
    @Volatile var avatarName: String = ""
    @Volatile var panelAvailable: Boolean = false
    @Volatile var provisioning: Boolean = false
    @Volatile var provisioningMessage: String = ""
    @Volatile var provisioningProgress: Int = -1
    @Volatile var dotnetLabel: String = ""
    @Volatile var disabled: Boolean = false
    @Volatile private var logBuffer: List<String> = emptyList()

    fun appendLog(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        logBuffer = (logBuffer + line).takeLast(MAX_LOG_LINES)
    }

    fun logLines(): List<String> = logBuffer

    fun resetLog() {
        logBuffer = emptyList()
    }

    companion object {
        private const val MAX_LOG_LINES = 200
    }
}
