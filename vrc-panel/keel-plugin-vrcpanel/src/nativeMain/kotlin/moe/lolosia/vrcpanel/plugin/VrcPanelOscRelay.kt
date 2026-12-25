package moe.lolosia.vrcpanel.plugin

/**
 * 接收 vrc-vrcft 高频 OSC 原始包的协议解码（与 vrc-vrcft 的 `VrcftOscRelayFrame` 对应）。
 *
 * Keel `Message` 的载荷走 `BinaryFrame` 原始字节段，不经过 CBOR，适合每帧数十 KB 的参数流；
 * 载荷格式为连续的 `[4 字节小端长度][原始 OSC 数据包]`。
 */
internal object VrcPanelOscRelay {

    const val CHANNEL = "vrc-panel/osc-relay-v1"

    fun decode(frame: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var offset = 0
        while (offset + 4 <= frame.size) {
            val length = (frame[offset].toInt() and 0xFF) or
                ((frame[offset + 1].toInt() and 0xFF) shl 8) or
                ((frame[offset + 2].toInt() and 0xFF) shl 16) or
                ((frame[offset + 3].toInt() and 0xFF) shl 24)
            offset += 4
            if (length <= 0 || offset + length > frame.size) break
            out += frame.copyOfRange(offset, offset + length)
            offset += length
        }
        return out
    }
}
