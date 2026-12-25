package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/**
 * OSC 路由表项：把匹配地址前缀的消息额外转发到另一个外部进程。
 *
 * @property direction `outbound` 在发送时复制一份到目标；`inbound` 在接收时把原始 UDP 包转发到目标
 * @property addressPrefix 地址前缀过滤（如 `/chatbox/`）；空串表示全部地址
 */
@Serializable
data class VrcPanelOscRoute(
    val id: String,
    val name: String = "",
    val enabled: Boolean = true,
    val direction: String = "outbound",
    val addressPrefix: String = "",
    val host: String = "127.0.0.1",
    val port: Int = 9001,
)
