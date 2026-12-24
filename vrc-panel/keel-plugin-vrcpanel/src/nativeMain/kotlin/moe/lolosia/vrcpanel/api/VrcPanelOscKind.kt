package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/** 跨插件 OSC 消息的参数值类型。 */
@PublicApi
@Serializable
enum class VrcPanelOscKind {
    BOOL,
    INT,
    FLOAT,
    STRING,
}
