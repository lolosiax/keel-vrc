package moe.lolosia.vrcft.plugin

import moe.lolosia.vrcpanel.api.VrcPanelOscMessage

/** 一条解析出的参数值及其对应的原始 OSC 数据包（高频转发时原样透传给 VRC Panel）。 */
internal class VrcftOscPacket(val message: VrcPanelOscMessage, val raw: ByteArray)
