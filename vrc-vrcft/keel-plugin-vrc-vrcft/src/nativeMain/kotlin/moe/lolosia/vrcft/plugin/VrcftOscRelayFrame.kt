package moe.lolosia.vrcft.plugin

/**
 * vrc-vrcft → vrc-panel 的高频 OSC 原始包转发帧。
 *
 * 经 Keel `Message` 的原始字节段（`MessageWire` / `BinaryFrame`）传输，不走 CBOR；
 * 载荷格式为连续的 `[4 字节小端长度][原始 OSC 数据包]`，接收端见 vrc-panel 的 `VrcPanelOscRelay`。
 * 通道名与格式需与接收端保持一致。
 */
internal object VrcftOscRelayFrame {

    const val TARGET = "vrc-panel"
    const val CHANNEL = "vrc-panel/osc-relay-v1"

    fun encode(packets: List<ByteArray>): ByteArray {
        var total = 0
        for (packet in packets) total += 4 + packet.size
        val out = ByteArray(total)
        var offset = 0
        for (packet in packets) {
            val length = packet.size
            out[offset] = (length and 0xFF).toByte()
            out[offset + 1] = ((length ushr 8) and 0xFF).toByte()
            out[offset + 2] = ((length ushr 16) and 0xFF).toByte()
            out[offset + 3] = ((length ushr 24) and 0xFF).toByte()
            offset += 4
            packet.copyInto(out, offset)
            offset += length
        }
        return out
    }
}
